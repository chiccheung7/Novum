package com.novum.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class Media3DecoderSessionTest {
    @Test fun initializedDecoderIsTheOnlyIdentityAndCandidatesAreNeverAssumed() {
        val session = Media3DecoderSession()
        assertNull(session.decoderName)
        session.initialized("c2.vendor.hevc.decoder")
        assertEquals("c2.vendor.hevc.decoder", session.decoderName)
        assertNull(session.decoderMode)
        session.classified("c2.other.hevc.decoder", VideoDecoderMode.Hardware)
        assertNull(session.decoderMode)
        session.classified("c2.vendor.hevc.decoder", VideoDecoderMode.Hardware)
        assertEquals(VideoDecoderMode.Hardware, session.decoderMode)
    }

    @Test fun fallbackReplacesThePreviousModeAndOldReleaseDoesNotClearIt() {
        val session = Media3DecoderSession()
        session.initialized("c2.vendor.hevc.decoder")
        session.classified("c2.vendor.hevc.decoder", VideoDecoderMode.Hardware)
        session.initialized("ffmpeg-8.0-video/hevc")
        assertEquals("ffmpeg-8.0-video.hevc", session.decoderName)
        assertEquals(VideoDecoderMode.Software, session.decoderMode)
        session.released("c2.vendor.hevc.decoder")
        assertEquals(VideoDecoderMode.Software, session.decoderMode)
        session.released("ffmpeg-8.0-video/hevc")
        assertNull(session.decoderName)
        assertNull(session.decoderMode)
    }

    @Test fun lifecycleResetAndUnsafeNamesCannotRetainOldDecoderData() {
        val session = Media3DecoderSession()
        session.initialized("ffmpeg-8.0-video/hevc")
        session.reset()
        session.classified("ffmpeg-8.0-video.hevc", VideoDecoderMode.Software)
        assertNull(session.decoderName)
        assertNull(session.decoderMode)
        assertNull(session.initialized("https://private.invalid/movie?api_key=secret"))
        assertNull(session.decoderMode)
    }

    @Test fun unknownDurationDoesNotBecomeAReportedZeroPercent() {
        assertNull(media3BufferedPercentage(0, androidx.media3.common.C.TIME_UNSET))
        assertNull(media3BufferedPercentage(0, 0))
        assertNull(media3BufferedPercentage(-1, 100_000))
        assertNull(media3BufferedPercentage(101, 100_000))
        assertEquals(0, media3BufferedPercentage(0, 100_000))
        assertEquals(100, media3BufferedPercentage(100, 100_000))
    }
}
