plugins {
    alias(libs.plugins.android.library)
}

apply(from = rootProject.file("gradle/android-library.gradle"))

android {
    namespace = "com.novum.tv.core.common"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    testImplementation(project(":core:testing"))
    implementation(libs.kotlinx.coroutines.android)
}
