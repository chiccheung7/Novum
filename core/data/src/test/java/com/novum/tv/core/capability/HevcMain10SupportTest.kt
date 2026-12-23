package com.novum.tv.core.capability

import android.media.MediaCodecInfo.CodecProfileLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HevcMain10SupportTest {
    @Test
    fun main10AndHdr10ProfilesConfirmTenBitHardwareSupportFromAndroid7() {
        for (sdkInt in listOf(24, 29)) {
            assertEquals(true, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain10)), sdkInt))
            assertEquals(true, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain10HDR10)), sdkInt))
        }
    }

    @Test
    fun hdr10PlusProfileOnlyCountsFromApi29EvenIfOlderVendorsReportIt() {
        val profiles = listOf(setOf(CodecProfileLevel.HEVCProfileMain10HDR10Plus))
        assertEquals(false, hevcMain10Support(profiles, sdkInt = 24))
        assertEquals(false, hevcMain10Support(profiles, sdkInt = 28))
        assertEquals(true, hevcMain10Support(profiles, sdkInt = 29))
    }

    @Test
    fun noHevcHardwareOrOnlyMainProfileIsNotTenBitSupport() {
        assertEquals(false, hevcMain10Support(emptyList(), sdkInt = 29))
        assertEquals(false, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain)), sdkInt = 29))
    }

    @Test
    fun unavailableOrEmptyVendorProfilesRemainUnknown() {
        assertNull(hevcMain10Support(listOf(null), sdkInt = 29))
        assertNull(hevcMain10Support(listOf(emptySet()), sdkInt = 29))
        assertNull(hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain), null), sdkInt = 29))
        assertNull(DeviceCapabilities().supportsHevcMain10)
    }

    @Test
    fun oneConfirmedHardwareDecoderWinsEvenWhenAnotherCannotBeInspected() {
        val profiles = listOf(null, emptySet<Int>(), setOf(CodecProfileLevel.HEVCProfileMain10))
        assertEquals(true, hevcMain10Support(profiles, sdkInt = 29))
    }
}
