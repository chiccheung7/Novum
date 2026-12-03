package com.novum.tv.core.player

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener

/** Owns only the selected decoder identity, never candidates or media metadata. */
internal class Media3DecoderSession {
    var decoderName: String? = null
        private set
    var decoderMode: VideoDecoderMode? = null
        private set

    fun initialized(name: String): String? {
        decoderName = safeDecoderIdentifier(name)
        decoderMode = if (decoderName?.startsWith("ffmpeg-") == true) VideoDecoderMode.Software else null
        return decoderName
    }

    fun classified(name: String, mode: VideoDecoderMode?) {
        if (decoderName == name) decoderMode = mode
    }

    fun released(name: String) { if (decoderName == safeDecoderIdentifier(name)) reset() }
    fun reset() { decoderName = null; decoderMode = null }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Media3RuntimeStats(private val player: ExoPlayer) {
    private val decoder = Media3DecoderSession()
    private val sampler = RuntimeStatsSampler()
    private val frames = Media3FrameStats()
    private var closed = false
    private val classification = VideoDecoderClassification { name, mode -> if (!closed) decoder.classified(name, mode) }
    private val analytics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (closed) return
            decoder.initialized(decoderName)?.let(classification::resolve)
            sampler.reset()
        }

        override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
            decoder.released(decoderName)
            sampler.reset()
        }

        override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
            frames.sample(decoderCounters)
            sampler.reset()
        }

        override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
            frames.sample(decoderCounters)
            sampler.reset()
        }
    }
    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // A reused decoder remains selected until its release callback. Its counters,
            // however, may span media items, so start this item's measured deltas here.
            frames.reset(player.videoDecoderCounters)
            sampler.reset()
        }
        override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_IDLE) reset() }
    }

    init { player.addAnalyticsListener(analytics); player.addListener(listener) }

    fun snapshot(): EngineRuntimeStats {
        if (closed || player.playbackState == Player.STATE_IDLE || player.currentMediaItem == null) return EngineRuntimeStats.EMPTY
        return sampler.sample(SystemClock.elapsedRealtime()) {
            val counts = if (decoder.decoderName != null) frames.sample(player.videoDecoderCounters) else null
            EngineRuntimeStats(
                decoderName = decoder.decoderName, decoderMode = decoder.decoderMode,
                videoCodec = if (decoder.decoderName != null) safeRuntimeIdentifier(player.videoFormat?.sampleMimeType?.substringAfter('/')) else null,
                droppedFrames = counts?.dropped, decoderDroppedFrames = counts?.decoderDropped, renderedFrames = counts?.rendered,
                cacheAheadMs = player.totalBufferedDuration.nonNegative(),
                bufferedPercentage = media3BufferedPercentage(player.bufferedPercentage, player.duration),
            )
        }
    }

    private fun reset() { decoder.reset(); frames.reset(); sampler.reset() }

    fun release() {
        closed = true
        reset()
        classification.close()
        player.removeAnalyticsListener(analytics)
        player.removeListener(listener)
    }
}

internal fun media3BufferedPercentage(percentage: Int, durationMs: Long): Int? =
    percentage.takeIf { durationMs > 0 && it in 0..100 }
