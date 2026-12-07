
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
