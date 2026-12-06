import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.peerless2012.ass.media"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/license-assets").get().asFile)
}

kotlin { jvmToolchain(17) }

dependencies {
    // The MIT Media3 adapter is built from local source against Novum's exact Media3 version.
    // Only the version-independent Kotlin/JNI/native layer comes from Maven Central.
    api("io.github.peerless2012:ass-kt:0.5.1") {
        // FVP provides the sole audited NDK C++ runtime for the combined application.
        // Only this dependency requests the checksum-guarded C++ removal transform.
        attributes {
            attribute(Attribute.of("com.novum.ass-kt.external-cxx", Boolean::class.javaObjectType), true)
        }
    }
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    testImplementation(project(":core:testing"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

// Preserve every audited upstream license inside the installed application as well as in docs.
val copyLibassLicenses = tasks.register<Copy>("copyLibassLicenses") {
    from(rootProject.layout.projectDirectory.dir("docs/licenses"))
    into(layout.buildDirectory.dir("generated/license-assets/licenses/libass"))
}

abstract class VerifyAssKtArtifact : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val artifactFile: RegularFileProperty

    @get:Input
    abstract val expectedSha256: Property<String>

    @TaskAction
    fun verify() {
        val digest = MessageDigest.getInstance("SHA-256")
        artifactFile.get().asFile.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                digest.update(buffer, 0, length)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == expectedSha256.get()) { "Unreviewed ass-kt native artifact SHA-256: $actual" }
    }
}

val assKtProvenance = configurations.create("assKtProvenance") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies.add(assKtProvenance.name, "io.github.peerless2012:ass-kt:0.5.1@aar")

val verifyAssKtArtifact = tasks.register<VerifyAssKtArtifact>("verifyAssKtArtifact") {
    artifactFile.set(layout.file(assKtProvenance.elements.map { it.single().asFile }))
    expectedSha256.set("1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65")
}
tasks.named("preBuild") { dependsOn(copyLibassLicenses, verifyAssKtArtifact) }
