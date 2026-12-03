package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoDecoderClassificationTest {
    @Test fun ffmpegDecoderIsKnownSoftwareWithoutAPlatformQuery() {
        assertEquals(VideoDecoderMode.Software, knownVideoDecoderMode("ffmpeg-8.0-video/hevc"))
        assertEquals(VideoDecoderMode.Software, knownVideoDecoderMode("FFMPEG-8.0-video/avc"))
    }

    @Test fun platformLookingNamesDoNotImplyHardwareOrSoftware() {
        assertNull(knownVideoDecoderMode("c2.vendor.hevc.decoder"))
        assertNull(knownVideoDecoderMode("OMX.google.h264.decoder"))
        assertNull(knownVideoDecoderMode("ffmpeg"))
        assertNull(knownVideoDecoderMode(""))
    }

    @Test fun androidTenAndLaterRequireOnePositiveClassificationFlag() {
        assertEquals(VideoDecoderMode.Hardware, platformVideoDecoderMode(29, true, false))
        assertEquals(VideoDecoderMode.Software, platformVideoDecoderMode(35, false, true))
        assertNull(platformVideoDecoderMode(35, false, false))
        assertNull(platformVideoDecoderMode(35, true, true))
    }

    @Test fun olderAndroidClassificationFlagsRemainUnknown() {
        assertNull(platformVideoDecoderMode(28, true, false))
        assertNull(platformVideoDecoderMode(28, false, true))
        assertNull(platformVideoDecoderMode(24, true, true))
        assertNull(platformVideoDecoderMode(24, false, false))
    }
}
