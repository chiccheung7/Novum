package com.novum.tv.core.capability

import android.media.MediaCodecInfo.CodecProfileLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HevcMain10SupportTest {
    @Test
    @Config(sdk = [24])
    fun android7RecognizesItsMain10ProfilesWithoutUsingNewerHdr10PlusMetadata() {
        assertEquals(true, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain10))))
        assertEquals(true, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain10HDR10))))
        // Newer profile values supplied by an unusual vendor are not a public API24 capability.
        assertEquals(false, hevcMain10Support(listOf(setOf(CodecProfileLevel.HEVCProfileMain10HDR10Plus))))
    }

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
