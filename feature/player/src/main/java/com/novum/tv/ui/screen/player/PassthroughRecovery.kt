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
import com.novum.tv.core.player.REBUFFER_PLAYBACK_MS
import com.novum.tv.model.PlaybackPlan

/** Remember a failed encoded output for this source only, without changing the saved TV preference. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PassthroughRecovery : AnalyticsListener {
    private var pcmSource by mutableStateOf<PlaybackSource?>(null)
    var encodedOutput: Boolean? = null
        private set
    private var hasPlayed = false
    private var rebufferMs = 0L
    private var playingBufferMs: Long? = null
    // Retain only numeric samples, never the timeline or its media URLs.
    private data class Underrun(
        val positionMs: Long,
        val bufferMs: Long,
        val audioBufferMs: Long?,
        val feedGapMs: Long?,
    )
    private var underrun: Underrun? = null
    private var offloaded: Boolean? = null
    private var outputEncoding: Int? = null
    private var pcmAdvanced = false

    // A plan refresh can temporarily remove the item. Do not rebuild the failing output in between.
    fun prefersPcm(plan: PlaybackPlan?): Boolean = pcmSource?.let {
        plan == null || it.matches(PlaybackSource(plan))
    } == true

    fun onPlanApplied(plan: PlaybackPlan) {
        if (pcmSource != null && !prefersPcm(plan)) reset()
    }

    fun reset() {
        pcmSource = null
        pcmAdvanced = false
        clearOutputSignals()
    }

    private fun clearOutputSignals() {
        hasPlayed = false
        encodedOutput = null
        outputEncoding = null
        offloaded = null
        clearBufferSamples()
    }

    private fun clearBufferSamples() {
        playingBufferMs = null
        underrun = null
        rebufferMs = 0L
    }

    override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
        clearOutputSignals()
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        // Media3 clears totalBufferedDuration before dispatching the terminal error. Retain
        // the last live sample through IDLE, including data loaded after rebuffering began.
        when (state) {
            Player.STATE_BUFFERING -> sampleBuffer(eventTime.totalBufferedDurationMs)
            Player.STATE_READY, Player.STATE_ENDED -> rebufferMs = 0L
        }
    }

    fun sampleBuffer(durationMs: Long) {
        rebufferMs = durationMs.coerceAtLeast(0L)
    }

    // Independent of rebufferMs. A stuck playing clock can remain READY until the error.
    fun samplePlayingBuffer(durationMs: Long) {
        playingBufferMs = durationMs.coerceAtLeast(0L)
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        clearBufferSamples()
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        if (isPlaying) hasPlayed = true
    }

    // A callback tagged with a removed period can arrive while the next item has no period yet.
    private fun AnalyticsListener.EventTime.isCurrentPeriod() =
        mediaPeriodId == null || mediaPeriodId == currentMediaPeriodId

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
        if (encodedOutput == true && eventTime.isCurrentPeriod()) {
            underrun = Underrun(
                eventTime.currentPlaybackPositionMs,
                eventTime.totalBufferedDurationMs,
                bufferSizeMs.takeIf { it >= 0L },
                elapsedSinceLastFeedMs.takeIf { it >= 0L },
            )
        }
    }

    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
        if (pcmSource == null || pcmAdvanced || encodedOutput != false || !eventTime.isCurrentPeriod()) return
        pcmAdvanced = true
        android.util.Log.i("NovumPlayer", "pcmAudioAdvancing=true positionMs=${eventTime.currentPlaybackPositionMs}")
    }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        if (!eventTime.isCurrentPeriod()) return
        outputEncoding = audioTrackConfig.encoding
        offloaded = audioTrackConfig.offload
        // A route/track change can happen while buffering. Do not qualify the new sink for
        // a retry using the previous sink's last rebuffer sample.
        clearBufferSamples()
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
                    StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS -> rebufferMs >= REBUFFER_PLAYBACK_MS
                    else -> false
                }
            }
        }
        // Error messages can include signed URLs. Record only the output and recovery decision.
        val stall = causes.filterIsInstance<StuckPlayerException>().firstOrNull()
        if (stall != null || retry) {
            android.util.Log.w("NovumPlayer", "encoded=$encodedOutput played=$hasPlayed " +
                "stall=${stall?.stuckType} rebufferMs=$rebufferMs retryPcm=$retry " +
                "encoding=$outputEncoding offload=$offloaded playingBufferMs=$playingBufferMs " +
                "underrunBufferMs=${underrun?.bufferMs} underrunPositionMs=${underrun?.positionMs} " +
                "underrunAudioBufferMs=${underrun?.audioBufferMs} underrunFeedGapMs=${underrun?.feedGapMs}")
        }
        if (retry) {
            pcmAdvanced = false
            pcmSource = PlaybackSource(plan)
        }
        return retry
    }
}
