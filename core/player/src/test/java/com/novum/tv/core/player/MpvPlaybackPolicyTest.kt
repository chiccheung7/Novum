package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MpvPlaybackPolicyTest {
    @Test fun defaultPlaybackUsesAutomaticDecodeWithLightweightScaling() {
        val options = PlayerEngineOptions()
        assertEquals(MpvDecodeMode.Auto, options.mpvDecodeMode)
        assertFalse(options.highQuality)
    }

    @Test fun autoOnlyUsesDirectGpuInteropOnAndroidEightAndLater() {
        for (sdk in listOf(24, 25)) {
            assertEquals("API $sdk", "mediacodec-copy", MpvPlaybackPolicy.hwdec(MpvDecodeMode.Auto, sdk))
        }
        for (sdk in listOf(26, 27, 30, 35, 37)) {
            assertEquals("API $sdk", "mediacodec,mediacodec-copy", MpvPlaybackPolicy.hwdec(MpvDecodeMode.Auto, sdk))
        }
    }

    @Test fun compatibilityAndSoftwareChoicesRemainExplicitOnEverySupportedApi() {
        for (sdk in listOf(24, 25, 26, 30, 35, 37)) {
            assertEquals("API $sdk", "mediacodec-copy", MpvPlaybackPolicy.hwdec(MpvDecodeMode.Copy, sdk))
            assertEquals("API $sdk", "no", MpvPlaybackPolicy.hwdec(MpvDecodeMode.Software, sdk))
        }
    }

    @Test fun standardScalingRetainsTheLightweightBilinearPath() {
        assertEquals(MpvPlaybackPolicy.Scaling("bilinear", "bilinear"),
            MpvPlaybackPolicy.scaling(highQuality = false))
    }

    @Test fun enhancedScalingUsesSeparableLanczosAndMitchell() {
        assertEquals(MpvPlaybackPolicy.Scaling("lanczos", "mitchell"),
            MpvPlaybackPolicy.scaling(highQuality = true))
    }

    @Test fun runtimeToggleSequenceRestoresTheSameScalingAsInitialOptions() {
        val initialStandard = MpvPlaybackPolicy.scaling(PlayerEngineOptions().highQuality)
        val initialEnhanced = MpvPlaybackPolicy.scaling(PlayerEngineOptions(highQuality = true).highQuality)
        val updates = listOf(true, false, true, false).map(MpvPlaybackPolicy::scaling)
        assertEquals(listOf(initialEnhanced, initialStandard, initialEnhanced, initialStandard), updates)
        assertEquals("lanczos", initialEnhanced.upscale)
        assertEquals("mitchell", initialEnhanced.downscale)
        assertEquals("bilinear", initialStandard.upscale)
        assertEquals("bilinear", initialStandard.downscale)
    }
}
