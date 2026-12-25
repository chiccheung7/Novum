package com.novum.tv.ui.screen.player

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    @Test fun emptyBufferOrStaleOutputDoesNotTurnASlowReadIntoAPcmRetry() {
        val noProgress = stall(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS)
        recovery.onAudioTrackInitialized(time, encoded)
        recovery.onIsPlayingChanged(time, true)
        recovery.onPlaybackStateChanged(time, Player.STATE_BUFFERING)
        assertFalse(recovery.tryFallback(plan, noProgress))
        recovery.onPlaybackStateChanged(event(bufferMs = 10_000), Player.STATE_BUFFERING)
        recovery.onPlaybackStateChanged(time, Player.STATE_IDLE)
        assertTrue(recovery.tryFallback(plan, noProgress))
        recovery.reset()
        assertFalse(recovery.tryFallback(plan, noProgress))
        assertFalse(recovery.tryFallback(plan, stall(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS)))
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
