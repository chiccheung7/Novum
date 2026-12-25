package com.novum.tv.ui.screen.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import com.novum.tv.model.PlaybackPlan

/** Remember a failed encoded output for this source only, without changing the saved TV preference. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PassthroughRecovery : AnalyticsListener {
    private var pcmSource by mutableStateOf<PlaybackSource?>(null)
    private var encodedOutput: Boolean? = null
    private var hasPlayed = false
    private var stalledWithBuffer = false

    // A plan refresh can temporarily remove the item. Do not rebuild the failing output in between.
    fun prefersPcm(plan: PlaybackPlan?): Boolean = pcmSource?.let {
        plan == null || it.matches(PlaybackSource(plan))
    } == true

    fun onPlanApplied(plan: PlaybackPlan) {
        if (pcmSource != null && !prefersPcm(plan)) reset()
    }

    fun reset() {
        pcmSource = null
        clearOutputSignals()
    }

    private fun clearOutputSignals() {
        hasPlayed = false
        encodedOutput = null
        stalledWithBuffer = false
    }

    override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
        clearOutputSignals()
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        // A stalled read can also end in BUFFERING_NO_PROGRESS. Only consider this ambiguous
        // signal if the player already had enough data to resume when it stopped advancing.
        when (state) {
            Player.STATE_BUFFERING -> stalledWithBuffer = eventTime.totalBufferedDurationMs >= 3_000L
            Player.STATE_READY -> stalledWithBuffer = false
        }
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        if (isPlaying) hasPlayed = true
    }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        if (eventTime.mediaPeriodId != null && eventTime.currentMediaPeriodId != null &&
            eventTime.mediaPeriodId != eventTime.currentMediaPeriodId) return
        // The source may contain DTS/AC-3 even when the TV is already decoding to PCM. Keep the
        // last actual output through teardown, since the failed AudioTrack may be released first.
        encodedOutput = audioTrackConfig.offload || !Util.isEncodingLinearPcm(audioTrackConfig.encoding)
    }

    /** Only called for terminal player errors. Ordinary buffering never spends a retry. */
    fun tryFallback(plan: PlaybackPlan, error: PlaybackException): Boolean {
        if (prefersPcm(plan) || playbackNetworkError(error) != null) return false
        val causes = generateSequence<Throwable>(error) { it.cause }.take(16)
        val retry = when (error.errorCode) {
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED -> true
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> {
                // Initialization may fail before an AudioTrack exists. The sink format is more
                // specific than the last successful output when the user just changed tracks.
                val mime = causes.firstNotNullOfOrNull {
                    when (it) {
                        is AudioSink.ConfigurationException -> it.format.sampleMimeType
                        is AudioSink.InitializationException -> it.format.sampleMimeType
                        is AudioSink.WriteException -> it.format.sampleMimeType
                        else -> null
                    }
                }
                if (mime != null) mime != MimeTypes.AUDIO_RAW else encodedOutput == true
            }
            else -> hasPlayed && encodedOutput == true && causes.any {
                it is StuckPlayerException && when (it.stuckType) {
                    StuckPlayerException.STUCK_BUFFERING_NOT_LOADING,
                    StuckPlayerException.STUCK_PLAYING_NO_PROGRESS -> true
                    StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS -> stalledWithBuffer
                    else -> false
                }
            }
        }
        if (retry) pcmSource = PlaybackSource(plan)
        return retry
    }
}
