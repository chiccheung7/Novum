plugins {
    id("com.android.library")
}

val media3Version = rootProject.extra["media3Version"] as String
val ffmpegAbis = providers.gradleProperty("novumFfmpegAbis")
    .orElse("armeabi-v7a,arm64-v8a").get().split(',').map(String::trim).filter(String::isNotEmpty)

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    ndkVersion = providers.gradleProperty("novumNdkVersion").orElse("26.3.11579264").get()
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("proguard-rules.txt")
        externalNativeBuild {
            cmake {
                abiFilters.addAll(ffmpegAbis)
                arguments("-DANDROID_STL=c++_static")
                arguments("-DNOVUM_FFMPEG_NATIVE_TESTS=" +
                    providers.gradleProperty("novumFfmpegNativeTests").orElse("OFF").get())
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        abortOnError = false
    }

    packaging {
        jniLibs {
            keepDebugSymbols += "**/libffmpegJNI.so"
        }
    }
}

dependencies {
    // 编译期符号解析用；AAR 不打包这些依赖，运行时由 novum 自身的
    // media3 1.11.1 依赖提供，避免宿主重复类与版本冲突。
    compileOnly("androidx.media3:media3-common:$media3Version")
    compileOnly("androidx.media3:media3-decoder:$media3Version")
    compileOnly("androidx.media3:media3-exoplayer:$media3Version")
    compileOnly("androidx.annotation:annotation:1.9.1")
    compileOnly("com.google.guava:guava:33.4.8-android")
    // Java 源码里的 @MonotonicNonNull 注解需要它（官方 ExoPlayer 用 checker-qual）
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.media3:media3-common:$media3Version")
    testImplementation("androidx.media3:media3-decoder:$media3Version")
    testImplementation("androidx.media3:media3-exoplayer:$media3Version")
    testImplementation("com.google.guava:guava:33.4.8-android")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.media3:media3-common:$media3Version")
    androidTestImplementation("androidx.media3:media3-decoder:$media3Version")
    androidTestImplementation("androidx.media3:media3-exoplayer:$media3Version")
    androidTestImplementation("com.google.guava:guava:33.4.8-android")
}
