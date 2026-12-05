package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class EngineRuntimeStatsTest {
    @Test fun absentMeasurementsRemainUnavailable() {
        assertEquals(EngineRuntimeStats.EMPTY, mpv())
        assertNull(safeRuntimeIdentifier(null))
        assertNull(safeDecoderIdentifier(null))
        assertNull((null as Long?).nonNegative())
        assertNull((null as Int?).nonNegativeLong())
        assertNull(secondsToRuntimeMs(null))
    }

    @Test fun measuredZeroIsPreserved() {
        val mpv = mpv(outputDrops = 0, decoderDrops = 0, cacheSeconds = 0.0)
        assertEquals(0L, mpv.droppedFrames)
        assertEquals(0L, mpv.decoderDroppedFrames)
        assertEquals(0L, mpv.cacheAheadMs)
        assertEquals(0L, 0L.nonNegative())
        assertEquals(0L, 0.nonNegativeLong())
    }

    @Test fun invalidCountersAndCacheValuesBecomeUnavailable() {
        val mpv = mpv(outputDrops = -1, decoderDrops = Int.MIN_VALUE, cacheSeconds = -1.0)
        assertNull(mpv.droppedFrames)
        assertNull(mpv.decoderDroppedFrames)
        assertNull(mpv.cacheAheadMs)
        assertNull((-1L).nonNegative())
        assertNull(Int.MIN_VALUE.nonNegativeLong())
        listOf(
            -Double.MIN_VALUE, Double.NaN, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.MAX_VALUE, Long.MAX_VALUE.toDouble(),
        ).forEach { assertNull("Unexpected cache value: $it", secondsToRuntimeMs(it)) }
        assertEquals(1_250L, secondsToRuntimeMs(1.25))
    }

    @Test fun safeIdentifiersAcceptOnlyBoundedAsciiCodecNames() {
        listOf("h264", "hevc", "av1", "c2.qti.hevc.decoder", "OMX.google.h264.decoder", "mediacodec-copy", "ffmpeg-8.0+build").forEach {
            assertEquals(it, safeRuntimeIdentifier(it))
        }
        assertEquals("a".repeat(128), safeRuntimeIdentifier("a".repeat(128)))
        listOf(
            "", "a".repeat(129), "https://example.invalid/video.mkv?api_key=secret",
            "http://localhost:8080/stream", "file:///storage/video.mkv", "//example.invalid/video",
            "h264?api_key=secret", "token=secret", "access_token=secret", "api_key=secret",
            "Authorization: Bearer secret", "X-Emby-Token: secret", "h264&token=secret",
            "h264#secret", "h264\\secret", "video/hevc", " h264", "h264 ", "h 264",
            "h264\nsecret", "h264\rsecret", "h264\tsecret", "h264\u0000secret", "h264\u007fsecret",
            "解码器", "h264é", "h264\u200b", ".h264", "-h264",
        ).forEach {
            assertNull("Unsafe identifier accepted: $it", safeRuntimeIdentifier(it))
            assertNull("Unsafe decoder identifier accepted: $it", safeDecoderIdentifier(it))
        }
    }

    @Test fun onlyTheKnownFfmpegMimeSuffixIsNormalized() {
        assertEquals("ffmpeg-8.0-video.hevc", safeDecoderIdentifier("ffmpeg-8.0-video/hevc"))
        assertEquals("ffmpeg-8.0-video.av01", safeDecoderIdentifier("ffmpeg-8.0-video/av01"))
        assertNull(safeDecoderIdentifier("other-video/hevc"))
        assertNull(safeDecoderIdentifier("ffmpeg-8.0-video/hevc?token=secret"))
        assertNull(safeDecoderIdentifier("ffmpeg-8.0-video/hevc/secret"))
        assertNull(safeDecoderIdentifier("ffmpeg-8.0-video/解码器"))
    }

    @Test fun mpvOutputAndDecoderDropsRemainIndependentMeasurements() {
        val stats = mpv(codec = "hevc", decoder = "hevc", outputDrops = 3, decoderDrops = 7, cacheSeconds = 2.5)
        assertEquals("hevc", stats.videoCodec)
        assertEquals("hevc", stats.decoderName)
        assertEquals(3L, stats.droppedFrames)
        assertEquals(7L, stats.decoderDroppedFrames)
        assertEquals(2_500L, stats.cacheAheadMs)
        assertNull(stats.decodedFrames)
        assertNull(stats.renderedFrames)
        assertNull(stats.bufferedPercentage)
    }

    @Test fun mpvReportsOnlyKnownActiveHardwarePaths() {
        listOf("mediacodec", "mediacodec-copy").forEach { hardware ->
            val stats = mpv(hwdec = hardware)
            assertEquals(VideoDecoderMode.Hardware, stats.decoderMode)
            assertEquals(hardware, stats.hardwareDecoder)
        }
        val software = mpv(hwdec = "no")
        assertEquals(VideoDecoderMode.Software, software.decoderMode)
        assertNull(software.hardwareDecoder)
        listOf(null, "", "unknown", "auto", "vaapi", "mediacodec-unknown", "https://example.invalid/decoder").forEach { hardware ->
            val stats = mpv(hwdec = hardware)
            assertNull("Unexpected mode for $hardware", stats.decoderMode)
            assertNull("Unexpected hardware decoder for $hardware", stats.hardwareDecoder)
        }
    }

    @Test fun mpvKeepsTheObservedDecoderIdentifierSeparateFromCodecAndHardwarePath() {
        val stats = mpv(codec = "hevc", decoder = "hevc_mediacodec", hwdec = "mediacodec-copy")
        assertEquals("hevc", stats.videoCodec)
        assertEquals("hevc_mediacodec", stats.decoderName)
        assertEquals("mediacodec-copy", stats.hardwareDecoder)
        assertEquals(VideoDecoderMode.Hardware, stats.decoderMode)
        // The same short decoder identifier alone cannot establish hardware decoding.
        assertNull(mpv(decoder = "hevc_mediacodec").decoderMode)
    }

    @Test fun mpvDoesNotInventADecoderFromCodecDescriptionsOrTheHardwarePath() {
        for (decoder in listOf(null, "", "H.265 / HEVC (High Efficiency Video Coding)")) {
            val stats = mpv(codec = "hevc", decoder = decoder, hwdec = "mediacodec-copy")
            assertNull(stats.decoderName)
            assertEquals("hevc", stats.videoCodec)
            assertEquals(VideoDecoderMode.Hardware, stats.decoderMode)
        }
    }

    @Test fun mpvReportsCacheWaitAndContainerRateWithoutInventingRenderFps() {
        val stats = mpvRuntimeStats(null, null, null, null, null, null,
            videoOutput = "gpu", sourceFrameRate = 23.976, pausedForCache = true, cacheFillPercentage = 38)
        assertEquals("gpu", stats.videoOutput)
        assertEquals(23.976, stats.sourceFrameRate!!, 0.001)
        assertEquals(true, stats.pausedForCache)
        assertEquals(38, stats.cacheFillPercentage)
        assertNull(stats.bufferedPercentage)
        assertNull(stats.renderedFrames)
        assertEquals(false, mpvRuntimeStats(null, null, null, null, null, null, pausedForCache = false).pausedForCache)
    }

    @Test fun mpvRejectsInvalidOutputRatesAndCachePercentages() {
        listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 1_000.01).forEach {
            assertNull(mpvRuntimeStats(null, null, null, null, null, null, sourceFrameRate = it).sourceFrameRate)
        }
        listOf(-1, 101, Int.MAX_VALUE).forEach {
            assertNull(mpvRuntimeStats(null, null, null, null, null, null, cacheFillPercentage = it).cacheFillPercentage)
        }
        listOf(0, 100).forEach {
            assertEquals(it, mpvRuntimeStats(null, null, null, null, null, null, cacheFillPercentage = it).cacheFillPercentage)
        }
        assertNull(mpvRuntimeStats(null, null, null, null, null, null,
            videoOutput = "https://example.invalid/video?token=secret").videoOutput)
    }

    @Test fun samplerReadsAtMostTwicePerSecondAndReusesTheSameSnapshot() {
        val sampler = RuntimeStatsSampler()
        val first = EngineRuntimeStats(droppedFrames = 1)
        val second = EngineRuntimeStats(droppedFrames = 2)
        var reads = 0
        assertSame(first, sampler.sample(1_000) { reads++; first })
        assertSame(first, sampler.sample(1_000) { reads++; second })
        assertSame(first, sampler.sample(1_499) { reads++; second })
        assertEquals(1, reads)
        assertSame(second, sampler.sample(1_500) { reads++; second })
        assertSame(second, sampler.sample(1_999) { reads++; first })
        assertEquals(2, reads)
    }

    @Test fun unavailableSnapshotIsCachedUntilTheNextSamplingInterval() {
        val sampler = RuntimeStatsSampler()
        var reads = 0
        assertSame(EngineRuntimeStats.EMPTY, sampler.sample(0) { reads++; EngineRuntimeStats.EMPTY })
        assertSame(EngineRuntimeStats.EMPTY, sampler.sample(499) { reads++; EngineRuntimeStats(droppedFrames = 0) })
        assertEquals(1, reads)
    }

    @Test fun resetForcesAFreshReadEvenWhenTheClockHasNotAdvanced() {
        val sampler = RuntimeStatsSampler()
        val first = EngineRuntimeStats(droppedFrames = 9)
        val second = EngineRuntimeStats(droppedFrames = 0)
        var reads = 0
        assertSame(first, sampler.sample(1_000) { reads++; first })
        sampler.reset()
        assertSame(second, sampler.sample(1_000) { reads++; second })
        assertEquals(2, reads)
    }

    @Test fun aBackwardClockSamplesAgainAndStartsANewInterval() {
        val sampler = RuntimeStatsSampler()
        val first = EngineRuntimeStats(droppedFrames = 1)
        val second = EngineRuntimeStats(droppedFrames = 2)
        val third = EngineRuntimeStats(droppedFrames = 3)
        var reads = 0
        assertSame(first, sampler.sample(1_000) { reads++; first })
        assertSame(second, sampler.sample(500) { reads++; second })
        assertSame(second, sampler.sample(999) { reads++; third })
        assertSame(third, sampler.sample(1_000) { reads++; third })
        assertEquals(3, reads)
    }

    private fun mpv(
        codec: String? = null,
        decoder: String? = null,
        hwdec: String? = null,
        outputDrops: Int? = null,
        decoderDrops: Int? = null,
        cacheSeconds: Double? = null,
    ): EngineRuntimeStats = mpvRuntimeStats(codec, decoder, hwdec, outputDrops, decoderDrops, cacheSeconds)
}
