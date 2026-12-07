package com.novum.tv.update

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceArchitectureTest {
    @Test
    fun identifiesTheAbiUsedByAnInstalledArm64Package() {
        val deviceAbis = listOf("arm64-v8a", "armeabi-v7a")

        assertEquals(
            listOf("arm64-v8a"),
            installedAppAbis("/data/app/com.novum.tv/lib/arm64", deviceAbis),
        )
    }

    @Test
    fun keepsAnInstalledArm32PackageOnArm64CapableHardware() {
        val deviceAbis = listOf("arm64-v8a", "armeabi-v7a")

        assertEquals(
            listOf("armeabi-v7a"),
            installedAppAbis("/data/app/com.novum.tv/lib/arm", deviceAbis),
        )
        assertEquals("armeabi-v7a", installedAppArchitecture("/data/app/com.novum.tv/lib/arm", deviceAbis))
    }

    @Test
    fun usesTheDevicePreferenceWhenAndroidDoesNotExposeAnInstalledAbi() {
        val deviceAbis = listOf("arm64-v8a", "armeabi-v7a")

        assertEquals(deviceAbis, installedAppAbis("/data/app/com.novum.tv/lib/unknown", deviceAbis))
        assertEquals("arm64-v8a", installedAppArchitecture(null, deviceAbis))
        assertEquals("unknown", installedAppArchitecture(null, emptyList()))
    }
}
