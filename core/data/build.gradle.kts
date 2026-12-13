plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.novum.tv.core.data"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Team validation uses java.time on the app's minSdk 24 runtime.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        buildConfig = true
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
    coreLibraryDesugaring(libs.tools.desugar.jdk.libs)
    testImplementation(project(":core:testing"))
    // DefaultAuthRepositoryTest 造 HttpException/Response
    testImplementation(libs.okhttp)
    testImplementation(libs.retrofit)
    implementation(project(":core:common"))
    implementation(project(":core:network"))
    implementation(libs.okio)
    implementation(libs.okhttp)
    implementation(libs.retrofit)
    implementation(libs.androidx.datastore.preferences)
    // 线路探测直接消费服务器返回的 JSON（结构未知，用 JsonElement 容错解析）
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.media3.exoplayer)
}
