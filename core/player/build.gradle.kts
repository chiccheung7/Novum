import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.novum.tv.core.player"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    // Native-engine instrumentation packages the same runtimes together as :app.
    // Match :app's C++ runtime duplicate resolution for its standalone test APK.
    packaging.jniLibs.pickFirsts += "**/libc++_shared.so"
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    api(project(":libass-media"))
    testImplementation(project(":core:testing"))
    testImplementation("com.squareup.okhttp3:mockwebserver3:${libs.versions.okhttp.get()}")
    testImplementation("com.squareup.okhttp3:okhttp-tls:${libs.versions.okhttp.get()}")
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation("org.videolan.android:libvlc-all:3.7.8")
    api(libs.kotlinx.coroutines.android)
}






/** The upstream project distributes JNI together with its APK, not as a Maven AAR. */
abstract class PrepareMpvNative : DefaultTask() {
    @get:Input
    abstract val artifacts: MapProperty<String, String>

    @get:Input
    abstract val offline: Property<Boolean>

    @get:OutputDirectory
    abstract val nativeDirectory: DirectoryProperty

    @get:LocalState
    abstract val downloadDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val target = nativeDirectory.get().asFile.apply { mkdirs() }
        val cache = downloadDirectory.get().asFile.apply { mkdirs() }
        artifacts.get().forEach { (abi, expected) ->
            val name = "app-default-$abi-release.apk"
            val apk = cache.resolve(name)
            fun checksum(file: File): String = MessageDigest.getInstance("SHA-256").let { digest ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
            if (!apk.exists() || checksum(apk) != expected) {
                check(!offline.get()) { "Offline MPV artifact missing or unverified: $name" }
                val pending = cache.resolve("$name.part")
                val assetId = mapOf("arm64-v8a" to 570479097L, "armeabi-v7a" to 570479343L, "x86_64" to 570480980L).getValue(abi)
                val url = "https://api.github.com/repos/mpv-android/mpv-android/releases/assets/$assetId?download=1"
                val connection = URI(url).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("User-Agent", "Novum-native-build")
                connection.setRequestProperty("Accept", "application/octet-stream")
                try {
                    connection.inputStream.use { input -> pending.outputStream().use(input::copyTo) }
                    check(checksum(pending) == expected) { "Unreviewed MPV artifact SHA-256: $name" }
                    pending.copyTo(apk, overwrite = true)
                } finally { connection.disconnect(); pending.delete() }
            }
            ZipFile(apk).use { zip ->
                val entries = zip.entries().asSequence().filter { entry ->
                    entry.name.startsWith("lib/$abi/") && entry.name.endsWith(".so") &&
                        entry.name.removePrefix("lib/$abi/").matches(Regex("[A-Za-z0-9_+.-]+\\.so"))
                }.toList()
                check(entries.any { it.name.endsWith("/libmpv.so") } && entries.any { it.name.endsWith("/libplayer.so") }) {
                    "MPV artifact does not contain the expected JNI pair for $abi"
                }
                entries.forEach { entry ->
                    val output = target.resolve("$abi/${entry.name.substringAfterLast('/')}")
                    output.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input -> output.outputStream().use(input::copyTo) }
                }
            }
        }
    }
}

val prepareMpvNative = tasks.register<PrepareMpvNative>("prepareMpvNative") {
    offline.set(gradle.startParameter.isOffline)
    artifacts.set(linkedMapOf(
        "arm64-v8a" to "0b0e0a534dd6b8d2b117f06952e0600064ad97702e48bff02543e3e32107803d",
        "armeabi-v7a" to "30c63f5528530f56cdece5d6466c749976f01bdcd8c8e67ae76e70a54b7243aa",
    ).apply {
        if (providers.gradleProperty("novumMpvIncludeEmulator").orNull == "true") {
            put("x86_64", "347cef5d0c2fe76ec95e19685597ad5d208e5309cc0642d51ae656b125ce1d07")
        }
    })
    nativeDirectory.set(layout.buildDirectory.dir("generated/mpv-jni"))
    downloadDirectory.set(rootProject.layout.projectDirectory.dir(".gradle/novum-native/mpv-2026-09-17"))
}
androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(prepareMpvNative) { it.nativeDirectory }
}
tasks.named("preBuild") { dependsOn(prepareMpvNative) }
