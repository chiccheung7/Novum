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
    // FongMi owns the sole shared C++ runtime. The ass-kt dependency is filtered
    // at its source; fail duplicate native packaging instead of choosing a runtime.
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
    api(libs.kotlinx.coroutines.android)
}






/** Extract one audited FongMi AAR cohort; managed bridge sources use its exact producer. */
abstract class PrepareMpvNative : DefaultTask() {
    @get:Input
    abstract val artifactName: Property<String>

    @get:Input
    abstract val expectedSha256: Property<String>

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Input
    abstract val offline: Property<Boolean>

    @get:OutputDirectory
    abstract val nativeDirectory: DirectoryProperty

    @get:LocalState
    abstract val downloadDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val target = nativeDirectory.get().asFile
        val cache = downloadDirectory.get().asFile.apply { mkdirs() }
        val name = artifactName.get()
        val artifact = cache.resolve(name)
        fun checksum(file: File): String = MessageDigest.getInstance("SHA-256").let { digest ->
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (!artifact.exists() || checksum(artifact) != expectedSha256.get()) {
            check(!offline.get()) { "Offline MPV artifact missing or unverified: $name" }
            val pending = cache.resolve("$name.part")
            val url = "https://github.com/Riteshp2001/mpvlibAndroid/releases/download/v1.1.9/$name"
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "Novum-native-build")
            try {
                connection.inputStream.use { input -> pending.outputStream().use(input::copyTo) }
                check(checksum(pending) == expectedSha256.get()) { "Unreviewed MPV artifact SHA-256: $name" }
                pending.copyTo(artifact, overwrite = true)
            } finally { connection.disconnect(); pending.delete() }
        }
        ZipFile(artifact).use { zip ->
            val entriesByAbi = abis.get().associateWith { abi ->
                val entries = zip.entries().asSequence().filter { entry ->
                    entry.name.startsWith("jni/$abi/") && entry.name.endsWith(".so") &&
                        entry.name.removePrefix("jni/$abi/").matches(Regex("[A-Za-z0-9_+.-]+\\.so"))
                }.toList()
                check(entries.map { it.name.substringAfterLast('/') }.toSet() ==
                    setOf("libmpv.so", "libplayer.so", "libffmpeg.so", "libc++_shared.so")) {
                    "MPV artifact does not contain the complete audited FongMi cohort for $abi"
                }
                entries
            }
            // This task owns its versioned generated directory. Remove stale ABIs/libraries
            // before extraction so changing emulator inclusion cannot retain an old cohort.
            check(!target.exists() || target.deleteRecursively()) { "Cannot clean generated MPV runtime" }
            check(target.mkdirs() || target.isDirectory) { "Cannot create generated MPV runtime" }
            entriesByAbi.forEach { (abi, entries) ->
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
    artifactName.set("mpvlib-fongmi-1.1.9.aar")
    expectedSha256.set("53d7a08481576b9796f9b99bbd98da157eed2b8d31aedce80b14ac24113302f2")
    abis.set(mutableListOf("arm64-v8a", "armeabi-v7a").apply {
        if (providers.gradleProperty("novumMpvIncludeEmulator").orNull == "true") {
            add("x86_64")
        }
    })
    nativeDirectory.set(layout.buildDirectory.dir("generated/mpv-fongmi-1.1.9-jni"))
    downloadDirectory.set(rootProject.layout.projectDirectory.dir(".gradle/novum-native/mpvlib-fongmi-1.1.9"))
}
androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(prepareMpvNative) { it.nativeDirectory }
}
tasks.named("preBuild") { dependsOn(prepareMpvNative) }
