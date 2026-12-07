package com.novum.tv.update

import java.io.File

/**
 * Resolves the ABI used by this installed package, rather than the device's broad ABI list.
 * A 32-bit APK can run on an arm64 TV; using only Build.SUPPORTED_ABIS would then offer a
 * different split on update. Android exposes the installed native library directory with the
 * selected ABI in its final path component (legacy names are normalized below).
 */
internal fun installedAppAbis(nativeLibraryDir: String?, deviceSupportedAbis: List<String>): List<String> {
    val directory = nativeLibraryDir?.let(::File)?.name?.lowercase()
    val installedAbi = when (directory) {
        "arm64" -> "arm64-v8a"
        "arm" -> "armeabi-v7a"
        else -> deviceSupportedAbis.firstOrNull { it.equals(directory, ignoreCase = true) }
    }
    return if (installedAbi != null && installedAbi in deviceSupportedAbis) {
        listOf(installedAbi)
    } else {
        deviceSupportedAbis.distinct()
    }
}

internal fun installedAppArchitecture(nativeLibraryDir: String?, deviceSupportedAbis: List<String>): String =
    installedAppAbis(nativeLibraryDir, deviceSupportedAbis).firstOrNull() ?: "unknown"
