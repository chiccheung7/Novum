import java.security.MessageDigest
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
            // Only the SDK's precompiled libraries are pinned here. FVP and its C++
            // runtime are built from pinned source/NDK and checked against this build at APK audit.
            val inventory = entries.filter { it.name.substringAfterLast("/") in setOf("libmdk.so", "libffmpeg.so") }
                .sortedBy { it.name }.joinToString("") { entry ->
                    val hash = MessageDigest.getInstance("SHA-256").digest(source.getInputStream(entry).use { it.readBytes() })
                        .joinToString("") { "%02x".format(it) }
                    "${entry.name}=$hash\n"
                }
            val hash = MessageDigest.getInstance("SHA-256").digest(inventory.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            check(hash == "d0e0bdb912f8da5bb3826c4d3c20554e685ff47e82cd2d93a99a84517513f014") {
                "Unreviewed MDK 0.40.1 native binaries: $hash"
            }
        }
    }
}

val verifyFvpNativeArtifact = tasks.register<VerifyFvpNativeArtifact>("verifyFvpNativeArtifact") {
    artifactFile.set(layout.projectDirectory.file(
        "mdk-flutter/build/host/outputs/repo/com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar",
    ))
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
