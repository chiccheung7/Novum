package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class MdkVideoCompatibilityTest {
    @Test fun measured32BitTclUsesCopiedHardwareFrames() {
        assertEquals("copied-mediacodec", MdkVideoCompatibility.profile(
            "tcl_mt5879_cn", "tcl_mt5879_cn", "tcl_mt5879_cn_db", 30, listOf("armeabi-v7a", "armeabi")))
    }

    @Test fun untestedDevicesAndAndroidVersionsKeepZeroCopyDefault() {
        for (sdk in listOf(29, 31, 35)) assertEquals("default", MdkVideoCompatibility.profile(
            "tcl_mt5879_cn", "tcl_mt5879_cn", "tcl_mt5879_cn_db", sdk, listOf("armeabi-v7a")))
        assertEquals("default", MdkVideoCompatibility.profile("other", "other", "other", 30, listOf("armeabi-v7a")))
        assertEquals("default", MdkVideoCompatibility.profile(
            "tcl_mt5879_cn", "tcl_mt5879_cn", "tcl_mt5879_cn_db", 30, listOf("arm64-v8a", "armeabi-v7a")))
    }
}
