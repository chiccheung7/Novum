package com.novum.tv.ui.screen.player

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PassthroughRecoveryTest {
    private val plan = PlaybackPlan("https://media.example/movie", PlayMethod.DirectPlay,
        emptyList(), emptyList(), emptyList(), 900_000L, 0L, mediaSourceId = "movie", accountNamespace = "first")
    private val current = MediaSource.MediaPeriodId("current")
    private fun event(bufferMs: Long = 0, period: MediaSource.MediaPeriodId = current) =
        AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, period, 0, Timeline.EMPTY, 0, current, 180_000, bufferMs)
    private val time = event()
    private val encoded = AudioSink.AudioTrackConfig(C.ENCODING_E_AC3, 48_000, 12, false, false, 4096)
    private val dtsHd = AudioSink.AudioTrackConfig(
        AudioFormat.ENCODING_DTS_HD, 48_000, AudioFormat.CHANNEL_OUT_5POINT1, false, false, 32_768,
    )
    private val pcm = AudioSink.AudioTrackConfig(C.ENCODING_PCM_16BIT, 48_000, 12, false, false, 4096)
    private val recovery = PassthroughRecovery()

    private fun stall(type: Int) = PlaybackException("stuck", IllegalStateException(StuckPlayerException(
        type, 4_000)), PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)

    @Test fun onlyAnEstablishedEncodedOutputRetriesAfterAReportedStall() {
        val stalled = stall(StuckPlayerException.STUCK_BUFFERING_NOT_LOADING)
        recovery.onAudioTrackInitialized(time, encoded)
        assertFalse(recovery.tryFallback(plan, stalled))
        recovery.onIsPlayingChanged(time, true)
        recovery.onIsPlayingChanged(time, false)
        for (code in listOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DRM_UNSPECIFIED)) {
            assertFalse(recovery.tryFallback(plan, PlaybackException("unrelated", null, code)))
        }
        recovery.onAudioTrackInitialized(time, pcm)
        recovery.onAudioTrackInitialized(event(period = MediaSource.MediaPeriodId("old")), encoded)
        assertFalse(recovery.tryFallback(plan, stalled))
        recovery.onAudioTrackInitialized(time, encoded)
        assertTrue(recovery.tryFallback(plan, stalled))
        assertTrue(recovery.prefersPcm(null))
        val refreshed = plan.copy(url = "https://other.example/movie", startPositionMs = 180_000L)
        recovery.onPlanApplied(refreshed)
        assertTrue(recovery.prefersPcm(refreshed))
        assertFalse(recovery.tryFallback(refreshed, stalled))
        assertFalse(recovery.prefersPcm(plan.copy(accountNamespace = "other")))
        recovery.onPlanApplied(plan.copy(mediaSourceId = "other-version"))
        assertFalse(recovery.prefersPcm(plan))
        recovery.onMediaItemTransition(time, null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertFalse(recovery.tryFallback(plan, stalled))
    }

    @Test fun playingTimeoutRetriesOnceAndConfirmsOnlyTheNewPcmClock() {
        val timeout = PlaybackException("stuck", StuckPlayerException(
            StuckPlayerException.STUCK_PLAYING_NO_PROGRESS, 10_000), PlaybackException.ERROR_CODE_TIMEOUT)
        recovery.onAudioTrackInitialized(time, dtsHd)
        recovery.onIsPlayingChanged(time, true)
        recovery.onAudioUnderrun(event(bufferMs = 7_500), 4096, 100, 500)
        recovery.onAudioUnderrun(event(900, MediaSource.MediaPeriodId("old")), 4096, 100, 500)
        recovery.samplePlayingBuffer(8_000)
        assertTrue(recovery.tryFallback(plan, timeout))
        val message = ShadowLog.getLogsForTag("NovumPlayer").last().msg
        assertTrue(message.contains("underrunBufferMs=7500"))
        assertTrue(message.contains("underrunPositionMs=180000"))
        assertTrue(message.contains("underrunAudioBufferMs=100"))
        assertTrue(message.contains("underrunFeedGapMs=500"))
        assertTrue(message.contains("playingBufferMs=8000"))
        assertTrue(message.contains("rebufferMs=0"))
        fun advances() = ShadowLog.getLogsForTag("NovumPlayer").count { it.msg == "pcmAudioAdvancing=true positionMs=180000" }
        recovery.onAudioPositionAdvancing(time, 1L)
        recovery.onMediaItemTransition(time, null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        recovery.onAudioTrackInitialized(time, pcm)
        recovery.onAudioPositionAdvancing(event(period = MediaSource.MediaPeriodId("old")), 2L)
        assertEquals(0, advances())
        recovery.onAudioPositionAdvancing(time, 3L)
        recovery.onAudioPositionAdvancing(time, 4L)
        assertEquals(1, advances())
        assertFalse(recovery.tryFallback(plan, timeout))
    }

    @Test fun changingToDtsHdWhileBufferingRequiresFreshEvidenceBeforePcmRetry() {
        val stalled = stall(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS)
        recovery.onAudioTrackInitialized(time, encoded)
        recovery.onIsPlayingChanged(time, true)
        recovery.samplePlayingBuffer(8_000)
        recovery.onAudioUnderrun(event(7_000), 4096, 200, 250)
        recovery.onPlaybackStateChanged(event(6_000), Player.STATE_BUFFERING)

        recovery.onAudioTrackInitialized(time, dtsHd)
        assertFalse(recovery.tryFallback(plan, stalled))
        val message = ShadowLog.getLogsForTag("NovumPlayer").last().msg
        assertTrue(message.contains("rebufferMs=0"))
        assertTrue(message.contains("playingBufferMs=null"))
        assertTrue(message.contains("underrunPositionMs=null"))
        assertTrue(message.contains("underrunFeedGapMs=null"))

        recovery.onAudioUnderrun(event(1_000), 32_768, C.TIME_UNSET, 450)
        recovery.sampleBuffer(2_999)
        assertFalse(recovery.tryFallback(plan, stalled))
        recovery.sampleBuffer(3_000)
        recovery.onPlaybackStateChanged(time, Player.STATE_IDLE)
        assertTrue(recovery.tryFallback(plan, stalled))
        val retried = ShadowLog.getLogsForTag("NovumPlayer").last().msg
        assertTrue(retried.contains("underrunAudioBufferMs=null"))
        assertTrue(retried.contains("underrunFeedGapMs=450"))
        assertFalse(recovery.tryFallback(plan, stalled))
    }

    @Test fun detachedAudioEventsCannotReplaceTheOutputOrConfirmARecovery() {
        val detached = AnalyticsListener.EventTime(
            0, Timeline.EMPTY, 0, MediaSource.MediaPeriodId("previous"), 0,
            Timeline.EMPTY, 0, null, 120_000, 9_000,
        )
        recovery.onAudioTrackInitialized(time, pcm)
        recovery.onIsPlayingChanged(time, true)
        recovery.onAudioTrackInitialized(detached, dtsHd)
        val stalled = stall(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS)
        assertFalse(recovery.tryFallback(plan, stalled))
        recovery.onAudioTrackInitialized(time, dtsHd)
        recovery.onAudioUnderrun(detached, 32_768, 250, 950)
        assertTrue(recovery.tryFallback(plan, stalled))
        assertTrue(ShadowLog.getLogsForTag("NovumPlayer").last().msg.contains("underrunPositionMs=null"))
        recovery.onAudioTrackInitialized(time, pcm)
        recovery.onAudioPositionAdvancing(detached, 1L)
        recovery.onAudioPositionAdvancing(time, 2L)
        assertEquals("pcmAudioAdvancing=true positionMs=180000", ShadowLog.getLogsForTag("NovumPlayer").last().msg)
    }

    @Test fun emptyBufferOrStaleOutputDoesNotTurnASlowReadIntoAPcmRetry() {
        val noProgress = stall(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS)
        recovery.onAudioTrackInitialized(time, encoded)
        recovery.onIsPlayingChanged(time, true)
        recovery.samplePlayingBuffer(8_000)
        recovery.onPlaybackStateChanged(time, Player.STATE_BUFFERING)
        assertFalse(recovery.tryFallback(plan, noProgress))
        recovery.onPlaybackStateChanged(event(bufferMs = 10_000), Player.STATE_BUFFERING)
        recovery.onPlaybackStateChanged(time, Player.STATE_IDLE)
        assertTrue(recovery.tryFallback(plan, noProgress))
        recovery.reset()
        assertFalse(recovery.tryFallback(plan, noProgress))
        assertFalse(recovery.tryFallback(plan, stall(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS)))
    }

    @Test fun refilledBufferQualifiesOnlyForTheCurrentStallAfterActualPlayback() {
        val noProgress = stall(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS)
        recovery.onAudioTrackInitialized(time, encoded)
        recovery.onPlaybackStateChanged(time, Player.STATE_BUFFERING)
        recovery.sampleBuffer(8_000)
        assertFalse(recovery.tryFallback(plan, noProgress))
        recovery.onPlaybackStateChanged(time, Player.STATE_READY)
        recovery.onIsPlayingChanged(time, true)
        recovery.onPlaybackStateChanged(time, Player.STATE_BUFFERING)
        recovery.sampleBuffer(2_999)
        assertFalse(recovery.tryFallback(plan, noProgress))
        recovery.sampleBuffer(6_000)
        recovery.onAudioUnderrun(event(bufferMs = 5_500), 4096, 100, 500)
        val position = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET)
        recovery.onPositionDiscontinuity(time, position, position, Player.DISCONTINUITY_REASON_SEEK)
        assertFalse(recovery.tryFallback(plan, noProgress))
        recovery.sampleBuffer(3_000)
        recovery.onPlaybackStateChanged(time, Player.STATE_IDLE)
        val timeout = PlaybackException("network", noProgress, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        assertFalse(recovery.tryFallback(plan, timeout))
        assertTrue(recovery.tryFallback(plan, noProgress))
        assertTrue(ShadowLog.getLogsForTag("NovumPlayer").last().msg.contains("underrunPositionMs=null"))
        assertFalse(recovery.tryFallback(plan, noProgress))
    }

    @Test fun sinkFailuresUseTheFailingFormatAndManualReenableAllowsAnotherAttempt() {
        fun configuration(mime: String) = PlaybackException("configure", AudioSink.ConfigurationException(
            "unsupported", Format.Builder().setSampleMimeType(mime).build()), PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        assertFalse(recovery.tryFallback(plan, configuration(MimeTypes.AUDIO_RAW)))
        assertTrue(recovery.tryFallback(plan, configuration(MimeTypes.AUDIO_AC3)))
        recovery.reset()
        fun failure(mime: String) = PlaybackException("write", AudioSink.WriteException(-6,
            Format.Builder().setSampleMimeType(mime).build(), false), PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
        recovery.onAudioTrackInitialized(time, encoded)
        assertFalse(recovery.tryFallback(plan, failure(MimeTypes.AUDIO_RAW)))
        recovery.onAudioTrackInitialized(time, pcm)
        assertTrue(recovery.tryFallback(plan, failure(MimeTypes.AUDIO_DTS)))
        val offload = PlaybackException("offload", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED)
        assertFalse(recovery.tryFallback(plan, offload))
        recovery.reset()
        assertTrue(recovery.tryFallback(plan, offload))
    }
}
