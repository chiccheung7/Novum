package com.novum.tv.core.capability

import android.media.MediaCodecInfo.CodecProfileLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HevcMain10SupportTest {
    @Test
    fun main10AndHdrProfilesConfirmTenBitHardwareSupport() {
        listOf(
            CodecProfileLevel.HEVCProfileMain10,
            CodecProfileLevel.HEVCProfileMain10HDR10,
            CodecProfileLevel.HEVCProfileMain10HDR10Plus,
        ).forEach { profile ->
            assertEquals(true, hevcMain10Support(listOf(setOf(profile))))
        }
    }

    @Test
    fun noHevcHardwareOrOnlyMainProfileIsNotTenBitSupport() {
        assertEquals(false, hevcMain10Support(emptyList()))
        assertEquals(false, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain))))
    }

    @Test
    fun unavailableOrEmptyVendorProfilesRemainUnknown() {
        assertNull(hevcMain10Support(listOf(null)))
        assertNull(hevcMain10Support(listOf(emptySet())))
        assertNull(hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain), null)))
        assertNull(DeviceCapabilities().supportsHevcMain10)
    }

    @Test
    fun oneConfirmedHardwareDecoderWinsEvenWhenAnotherCannotBeInspected() {
        assertEquals(true, hevcMain10Support(listOf(null, emptySet(), setOf(CodecProfileLevel.HEVCProfileMain10))))
    }
}
