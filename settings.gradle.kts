pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            url = uri("mdk-flutter/build/host/outputs/repo")
            content {
                includeGroup("com.novum.tv.novum_mdk_flutter")
                includeGroup("com.mediadevkit.fvp")
                includeGroup("com.github.dart_lang.jni")
                includeGroup("com.github.dart_lang.jni_flutter")
                includeGroup("io.flutter.plugins.videoplayer")
            }
        }
        maven {
            url = uri("https://storage.googleapis.com/download.flutter.io")
            content { includeGroup("io.flutter") }
        }
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "Novum"

include(":app")
include(":core:common")
include(":core:network")
include(":core:data")
include(":core:designsystem")
include(":core:player")
include(":libass-media")
include(":core:testing")
include(":feature:home")
include(":feature:detail")
include(":feature:player")
include(":benchmark")
