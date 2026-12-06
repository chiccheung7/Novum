package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class EngineRuntimeStatsTest {
    @Test fun absentMeasurementsRemainUnavailable() {
        assertNull(safeRuntimeIdentifier(null))
        assertNull(safeDecoderIdentifier(null))
        assertNull((null as Long?).nonNegative())
        assertNull((null as Int?).nonNegativeLong())
    }

    @Test fun safeIdentifiersAcceptOnlyBoundedAsciiCodecNames() {
        listOf("h264", "hevc", "av1", "c2.qti.hevc.decoder", "OMX.google.h264.decoder", "AMediaCodec", "ffmpeg-8.0+build").forEach {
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

}
