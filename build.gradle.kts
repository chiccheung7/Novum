import java.security.MessageDigest
import groovy.json.JsonSlurper
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.artifacts.transform.CacheableTransform
import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Attribute

// Novum 顶层构建脚本。
// AGP 9 起 Kotlin 编译能力内置于 Android Gradle Plugin，不再应用 org.jetbrains.kotlin.android。
buildscript {
    dependencies {
        // AGP 9.5.0 默认携带 KGP 2.2.10；此处显式升级到 libs.versions.toml 中声明的 Kotlin 稳定版，
        // 与 Compose 编译器插件版本严格保持一致（官方升级方式，见 Migrate to built-in Kotlin）。
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    // :benchmark 帧时序测量模块（baselineprofile 生成插件与 AGP 9.5 不兼容，
    // 未接入——见 app/build.gradle.kts plugins 注记）
    alias(libs.plugins.android.test) apply false
}

/** Keep ass-kt's code/JNI/libass intact; FVP's audited NDK runtime has sole C++ ownership. */
@CacheableTransform
abstract class AssKtWithoutBundledCxx : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val input = inputArtifact.get().asFile
        val digest = MessageDigest.getInstance("SHA-256")
        input.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val size = stream.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == "1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65") {
            "C++ ownership transform only accepts the audited ass-kt 0.5.1 AAR: $actual"
        }
        val removed = mutableSetOf<String>()
        ZipFile(input).use { source ->
            ZipOutputStream(outputs.file("ass-kt-0.5.1-external-cxx.aar").outputStream()).use { target ->
                source.entries().asSequence().forEach { entry ->
                    if (entry.name.matches(Regex("jni/[^/]+/libc\\+\\+_shared\\.so"))) {
                        removed += entry.name
                    } else {
                        target.putNextEntry(ZipEntry(entry.name).apply { time = 0L })
                        if (!entry.isDirectory) source.getInputStream(entry).use { it.copyTo(target) }
                        target.closeEntry()
                    }
                }
            }
        }
        check(removed == setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            .mapTo(mutableSetOf()) { "jni/$it/libc++_shared.so" }) {
            "Unexpected ass-kt C++ runtime inventory: $removed"
        }
    }
}

// The dependency attribute travels with ass-kt into the app and native tests.
val assKtExternalCxx = Attribute.of("com.novum.ass-kt.external-cxx", Boolean::class.javaObjectType)
subprojects {
    dependencies {
        attributesSchema { attribute(assKtExternalCxx) }
        artifactTypes.maybeCreate("aar").attributes.attribute(assKtExternalCxx, false)
        registerTransform(AssKtWithoutBundledCxx::class) {
            from.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
                .attribute(assKtExternalCxx, false)
            to.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
                .attribute(assKtExternalCxx, true)
        }
    }
}

/** FVP is rebuilt without duplicate libass; reject stale or unreviewed native inputs early. */
abstract class VerifyFvpNativeArtifact : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val artifactFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val recipeFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val moduleBuildReceiptFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val moduleArtifactFile: RegularFileProperty

    @get:Input
    abstract val moduleCoordinate: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val moduleInputFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val surfaceRecipeFiles: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        ZipFile(artifactFile.get().asFile).use { source ->
            val entries = source.entries().asSequence().filter { it.name.endsWith(".so") }.toList()
            val expected = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64").flatMap { abi ->
                setOf("libc++_shared.so", "libffmpeg.so", "libfvp.so", "libmdk.so").map { "jni/$abi/$it" }
            }.toSet()
            check(entries.size == expected.size && entries.map { it.name }.toSet() == expected) {
                "Unexpected FVP native inventory; rebuild tools/build-fvp.ps1 or tools/build-fvp.sh. " +
                    "The plugin AAR must exclude its duplicate libass."
            }
            check(source.entries().asSequence().map { it.name }.toList().let { it.size == it.toSet().size }) {
                "Duplicate FVP archive entry"
            }
            val armAbis = setOf("armeabi-v7a", "arm64-v8a")
            val replaced = armAbis.map { "jni/$it/libffmpeg.so" }.toSet()
            // The SDK MDK libraries and non-production x86 FFmpeg stay immutable.
            // ARM FFmpeg is built independently from source and carries its own receipt.
            val inventory = entries.filter { it.name.substringAfterLast("/") in setOf("libmdk.so", "libffmpeg.so") && it.name !in replaced }
                .sortedBy { it.name }.joinToString("") { entry ->
                    val hash = MessageDigest.getInstance("SHA-256").digest(source.getInputStream(entry).use { it.readBytes() })
                        .joinToString("") { "%02x".format(it) }
                    "${entry.name}=$hash\n"
                }
            val hash = MessageDigest.getInstance("SHA-256").digest(inventory.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            check(hash == "b69d1ab9b681f3c83b552e253dc569cc29bb5e8e568f2db3bfee8a6e1dd34f2c") {
                "Unreviewed unchanged MDK 0.40.1 native binaries: $hash"
            }
            fun content(path: String): ByteArray = source.getEntry(path)?.let { entry ->
                source.getInputStream(entry).use { it.readBytes() }
            } ?: error("FVP is missing $path; prepare the LGPL runtime and rebuild tools/build-fvp")
            fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data)
                .joinToString("") { "%02x".format(it) }
            val moduleReceipt = JsonSlurper().parse(moduleBuildReceiptFile.get().asFile) as Map<*, *>
            val moduleInputNames = listOf("pubspec.lock", "lib/main.dart", "lib/mdk_bridge.dart",
                "test/mdk_bridge_test.dart", "test/fvp_surface_retirement_test.dart")
            val currentModuleInputs = moduleInputNames.associateWith { name ->
                sha256(moduleInputFiles.files.single { it.name == name.substringAfterLast("/") }.readBytes())
            }
            val inputRecords = (moduleReceipt["inputs"] as? List<*>)?.map { it as Map<*, *> }
                ?: error("Flutter module input receipt is missing; rebuild tools/build-fvp")
            check(inputRecords.size == moduleInputNames.size &&
                inputRecords.associate { it["path"] to it["sha256"] } == currentModuleInputs) {
                "Flutter Dart/lock inputs changed; rebuild tools/build-fvp before building the Android host"
            }
            check(moduleReceipt["moduleCoordinate"] == moduleCoordinate.get()) {
                "Unexpected Flutter module coordinate; rebuild tools/build-fvp"
            }
            val (moduleGroup, moduleName, moduleVersion) = moduleCoordinate.get().split(':')
            val moduleArtifactPath = "build/host/outputs/repo/${moduleGroup.replace('.', '/')}/" +
                "$moduleName/$moduleVersion/$moduleName-$moduleVersion.aar"
            val moduleArtifactRecord = (moduleReceipt["artifacts"] as? List<*>)?.map { it as Map<*, *> }
                ?.singleOrNull { it["path"] == moduleArtifactPath }
                ?: error("Flutter module AAR receipt is missing; rebuild tools/build-fvp")
            val moduleArtifact = moduleArtifactFile.get().asFile
            check(moduleArtifactRecord["sha256"] == sha256(moduleArtifact.readBytes()) &&
                (moduleArtifactRecord["bytes"] as? Number)?.toLong() == moduleArtifact.length()) {
                "Flutter module AAR does not match its Dart-source build receipt; rebuild tools/build-fvp"
            }
            val surfacePatch = moduleReceipt["fvpSurfacePatch"] as? Map<*, *>
                ?: error("FVP is missing its SurfaceView lifetime patch; rebuild tools/build-fvp")
            val surfaceRecipeNames = listOf("tools/prepare-fvp-surface.py", "tools/patches/fvp-surface-lifecycle.patch",
                "tools/patches/fvp-surface-lifecycle.json", "tools/patches/fvp-surface-ready-upgrade.patch")
            val localSurfaceRecipes = surfaceRecipeNames.associateWith { name ->
                sha256(surfaceRecipeFiles.files.single { it.name == name.substringAfterLast("/") }.readBytes())
            }
            check(surfacePatch["recipe_sources"] == localSurfaceRecipes) {
                "FVP SurfaceView lifetime source patch changed; rebuild the Flutter module"
            }
            val artifactRecord = (moduleReceipt["artifacts"] as List<*>).map { it as Map<*, *> }.single {
                (it["path"] as String).endsWith("/com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar")
            }
            check(artifactRecord["sha256"] == sha256(artifactFile.get().asFile.readBytes())) {
                "FVP AAR does not match its patched-source build receipt"
            }
            val classes = mutableMapOf<String, ByteArray>()
            java.util.zip.ZipInputStream(content("classes.jar").inputStream()).use { jar ->
                while (true) {
                    val entry = jar.nextEntry ?: break
                    classes[entry.name] = jar.readBytes()
                }
            }
            check(classes.containsKey("com/mediadevkit/fvp/FvpSurfaceRegistry.class") &&
                String(classes["com/mediadevkit/fvp/FvpPlugin.class"] ?: byteArrayOf(), Charsets.ISO_8859_1)
                    .contains("ReleasePlatformPlayer")) {
                "FVP AAR is missing the acknowledged native Surface lifetime fence"
            }
            val receipt = JsonSlurper().parse(content("META-INF/novum/mdk-runtime.json")) as Map<*, *>
            check(receipt["schema"] == 1 && receipt["ffmpeg_commit"] == "464fc8c2ed53648b9ede81555921e3995d32bbe5" &&
                receipt["source_archive_sha256"] == "a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb" &&
                receipt["ndk"] == "28.2.13676358" && receipt["api"] == 24 &&
                receipt["license"] == "LGPL-2.1-or-later" && receipt["external_tls"] == false) {
                "Unreviewed FFmpeg source, toolchain or license policy"
            }
            val recipeNames = listOf("build.sh", "prepare_merge.py", "smoke.c", "vendor/mklibffmpeg.sh",
                "vendor/libffmpegres.rc.in", "vendor/LICENSE.avbuild")
            val localRecipes = recipeNames.associateWith { name ->
                sha256(recipeFiles.files.single { it.name == name.substringAfterLast("/") }.readBytes())
            }
            check(receipt["recipe_sources"] == localRecipes) {
                "FFmpeg build recipe changed; rebuild both ARM runtimes and the Flutter module"
            }
            val records = receipt["abis"] as Map<*, *>
            check(records.keys == armAbis) { "Unexpected production runtime ABIs" }
            val original = mapOf(
                "armeabi-v7a" to "06aed29cf38a73e0223c9f5f096360c31b581245583378e0b36cfb0a8f7eaf94",
                "arm64-v8a" to "c8ecbe630dee514e54b515c9e68c6431b92a5998e0070778c4c9e051d5c267f6",
            )
            for (abi in armAbis) {
                val record = records[abi] as Map<*, *>
                val library = content("jni/$abi/libffmpeg.so")
                val actual = sha256(library)
                check(actual == record["sha256"] && actual != original[abi] &&
                    library.size.toLong() == (record["bytes"] as Number).toLong()) {
                    "Unverified ARM FFmpeg runtime: $abi"
                }
                check(!Regex("wolfSSL|wolfssl/|--enable-wolfssl|--enable-gpl|--enable-nonfree")
                    .containsMatchIn(String(library, Charsets.ISO_8859_1))) {
                    "Unexpected FFmpeg dependency: $abi"
                }
                val files = record["files"] as Map<*, *>
                for (name in listOf("config.h", "config_components.h", "config.mak", "COPYING.LGPLv2.1", "LICENSE.md", "exports.txt")) {
                    check(sha256(content("META-INF/novum/mdk-runtime/$abi/$name")) == files[name]) {
                        "FFmpeg configuration receipt mismatch: $abi/$name"
                    }
                }
                val config = String(content("META-INF/novum/mdk-runtime/$abi/config.h"), Charsets.UTF_8) + "\n" +
                    String(content("META-INF/novum/mdk-runtime/$abi/config_components.h"), Charsets.UTF_8)
                val flags = Regex("(?m)^#define (CONFIG_\\w+) (\\d+)$").findAll(config)
                    .associate { it.groupValues[1] to it.groupValues[2] }
                for (name in listOf("GPL", "VERSION3", "NONFREE", "OPENSSL", "GNUTLS", "MBEDTLS", "LIBTLS", "TLS_PROTOCOL", "HTTPS_PROTOCOL")) {
                    check(flags["CONFIG_$name"] == "0") { "Unexpected FFmpeg policy $name: $abi" }
                }
                for (name in listOf("NETWORK", "HTTP_PROTOCOL", "TCP_PROTOCOL", "FILE_PROTOCOL", "CRYPTO_PROTOCOL", "HLS_DEMUXER", "H264_DECODER", "HEVC_DECODER", "AAC_DECODER", "DCA_DECODER", "TRUEHD_DECODER", "MEDIACODEC", "ZLIB", "PNG_DECODER", "PNG_ENCODER")) {
                    check(flags["CONFIG_$name"] == "1") { "Missing FFmpeg feature $name: $abi" }
                }
            }
        }
    }
}

val verifyFvpNativeArtifact = tasks.register<VerifyFvpNativeArtifact>("verifyFvpNativeArtifact") {
    artifactFile.set(layout.projectDirectory.file(
        "mdk-flutter/build/host/outputs/repo/com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar",
    ))
    recipeFiles.from(listOf("build.sh", "prepare_merge.py", "smoke.c", "vendor/mklibffmpeg.sh",
        "vendor/libffmpegres.rc.in", "vendor/LICENSE.avbuild").map {
        layout.projectDirectory.file("tools/mdk-runtime/$it")
    })
    moduleBuildReceiptFile.set(layout.projectDirectory.file(".gradle/fvp-validation/module-build-receipt.json"))
    moduleCoordinate.set("com.novum.tv.novum_mdk_flutter:flutter_release:1.0")
    moduleArtifactFile.set(layout.projectDirectory.file(
        "mdk-flutter/build/host/outputs/repo/com/novum/tv/novum_mdk_flutter/flutter_release/1.0/flutter_release-1.0.aar",
    ))
    moduleInputFiles.from(listOf("pubspec.lock", "lib/main.dart", "lib/mdk_bridge.dart",
        "test/mdk_bridge_test.dart", "test/fvp_surface_retirement_test.dart")
        .map { layout.projectDirectory.file("mdk-flutter/$it") })
    surfaceRecipeFiles.from(listOf("tools/prepare-fvp-surface.py", "tools/patches/fvp-surface-lifecycle.patch",
        "tools/patches/fvp-surface-lifecycle.json", "tools/patches/fvp-surface-ready-upgrade.patch").map { layout.projectDirectory.file(it) })
}
project(":core:player") {
    plugins.withId("com.android.library") {
        tasks.named("preBuild") { dependsOn(verifyFvpNativeArtifact) }
    }
}

// Media3 的 UnstableApi 不保证跨版本二进制兼容，尤其是字幕/音频原生扩展。
// 拒绝不匹配的请求与候选，而不是 force/useVersion 后掩盖扩展的实际编译版本。
val media3Version = libs.versions.media3.get()
subprojects {
    val requiredMedia3Version = media3Version
    configurations.configureEach {
        val expectedVersion = requiredMedia3Version
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.media3" && requested.version != expectedVersion) {
                throw GradleException(
                    "Media3 version mismatch: $requested; Novum requires every androidx.media3 " +
                        "module and renderer extension to use $expectedVersion. " +
                        "Rebuild the extension against this version instead of forcing a dependency upgrade/downgrade.",
                )
            }
        }
        resolutionStrategy.componentSelection {
            all {
                if (candidate.group == "androidx.media3" && candidate.version != expectedVersion) {
                    reject("Novum requires Media3 $expectedVersion for every module and renderer extension.")
                }
            }
        }
    }
}
