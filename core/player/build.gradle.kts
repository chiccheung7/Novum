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
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // A real Dart/FVP module owns the experimental MDK core. Build its local Maven
    // repository with tools/build-fvp.ps1 before building the Android host.
    implementation("com.novum.tv.novum_mdk_flutter:flutter_release:1.0")
    api(libs.kotlinx.coroutines.android)
}
