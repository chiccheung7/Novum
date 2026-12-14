package com.novum.tv.ui.screen.player

import com.novum.tv.model.VideoSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerDisplayInfoTest {
    @Test
    fun playbackInfoUsesConciseCodecResolutionRateAndBitrateWithoutSourceBadges() {
        val result = playbackInfoFields(
            spec = VideoSpec(
                width = 3840,
                height = 2160,
                codec = "h265",
                bitrate = 17_300_000L,
                frameRate = 23.976f,
                hdr = "DolbyVision",
            ),
            liveCodec = "video/dolby-vision",
            liveCodecs = "dvhe.05.06",
        )

        assertEquals(listOf("HEVC", "2160p", "23.976fps", "17.3Mbps"), result)
    }

    @Test
    fun liveVideoFormatOverridesPlanAndUnknownFieldsAreOmitted() {
        assertEquals(
            listOf("AVC", "1080p", "29.97fps", "8.2Mbps"),
            playbackInfoFields(
                spec = VideoSpec(width = 1920, height = 1080, codec = "HEVC", bitrate = 20_000_000L, hdr = "HDR10"),
                liveHeight = 1080,
                liveCodec = "video/avc",
                liveFrameRate = 29.97f,
                liveBitrate = 8_200_000L,
            ),
        )
        assertEquals(listOf("HEVC"), playbackInfoFields(VideoSpec(codec = "hevc")))
        assertEquals(emptyList<String>(), playbackInfoFields(null))
    }

    @Test
    fun dolbyTagsIdentifyTheCodecButNeverDisplayProfileOrLevel() {
        assertEquals(listOf("HEVC"), playbackInfoFields(VideoSpec(hdr = "Dolby Vision P5"), liveCodecs = "dvh1.08.05"))
        assertEquals(listOf("HEVC"), playbackInfoFields(VideoSpec(codec = "hevc", hdr = "Dolby Vision Profile 5")))
        assertEquals(listOf("HEVC"), playbackInfoFields(VideoSpec(codec = "h265"), liveCodec = "video/dolby-vision"))
        assertEquals(emptyList<String>(), playbackInfoFields(VideoSpec(hdr = "DOVI")))
        assertEquals(listOf("VP9"), playbackInfoFields(null, liveCodec = "video/x-vnd.on2.vp9", liveCodecs = "vp09.00.51.08"))
        assertEquals(listOf("VP9"), playbackInfoFields(null, liveCodecs = "vp9"))
        assertEquals(listOf("AV1"), playbackInfoFields(null, liveCodecs = "av01.0.04M.08"))
    }

    @Test
    fun invalidRuntimeFrameRatesFallBackToTheSourceRate() {
        val spec = VideoSpec(frameRate = 59.94f)
        assertEquals(listOf("59.94fps"), playbackInfoFields(spec, liveFrameRate = Float.NaN))
        assertEquals(listOf("59.94fps"), playbackInfoFields(spec, liveFrameRate = Float.POSITIVE_INFINITY))
    }

    @Test
    fun aDifferentRenditionDoesNotInheritMissingFieldsFromTheOriginalFile() {
        val original = VideoSpec(codec = "hevc", height = 2160, frameRate = 24f, bitrate = 17_300_000L)
        assertEquals(listOf("AVC", "1080p"), playbackInfoFields(original, 1080, "video/avc"))
        assertEquals(listOf("HEVC", "720p"), playbackInfoFields(original, 720, "video/hevc"))
        assertEquals(listOf("HEVC", "2160p", "24fps", "17.3Mbps"), playbackInfoFields(original, 2160, "video/hevc"))
        assertEquals(emptyList<String>(), playbackInfoFields(null, liveCodec = "video/dolby-vision"))
    }

    @Test
    fun networkRateIsShownAsDecimalMegabytesPerSecondWithTwoPlaces() {
        assertEquals("12.20MB/s", osdNetworkSpeed(97_600_000L))
        assertEquals("0.00MB/s", osdNetworkSpeed(0L))
        assertNull(osdNetworkSpeed(-1L))
    }
}
