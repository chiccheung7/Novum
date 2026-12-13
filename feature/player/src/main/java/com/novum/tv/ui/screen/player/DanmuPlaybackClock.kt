package com.novum.tv.ui.screen.player

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * A display-frame clock for animation, synchronized to a periodically sampled media clock.
 *
 * Player positions can remain unchanged between engine updates. Advancing from Vsync avoids
 * displaying those steps, while bounded corrections keep animation close to the real timeline.
 * Use on the player/UI thread, and call [reset] for every seek or media-item discontinuity.
 */
internal class DanmuPlaybackClock {
    private var initialized = false
    private var lastFrameTimeNanos = 0L
    private var estimatedPositionMs = 0.0
    private var previousSpeed = 1.0
    private var wasPlaying = false

    /** Discontinuities must take effect on the next frame even when the seek is very small. */
    fun reset() {
        initialized = false
    }

    /** [isPlaying] must describe actual advancement, including buffering and suppression. */
    fun positionMs(
        frameTimeNanos: Long,
        mediaPositionMs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float,
    ): Long {
        val position = mediaPositionMs.coerceAtLeast(0L).toDouble()
        val speed = playbackSpeed.toDouble()
        val playing = isPlaying && speed.isFinite() && speed > 0.0
        // Subtract as doubles so malformed/extreme timestamps cannot overflow a Long delta.
        val elapsedMs = (frameTimeNanos.toDouble() - lastFrameTimeNanos.toDouble()) / NANOS_PER_MS
        if (!initialized || !playing || !wasPlaying || elapsedMs < 0.0 || elapsedMs > MAX_FRAME_GAP_MS) {
            estimatedPositionMs = position
        } else {
            // A newly observed speed applies after this sample. The preceding frame interval
            // belonged to the previous speed, so changing speed never repositions the overlay.
            val advance = elapsedMs * previousSpeed
            val predicted = estimatedPositionMs + advance
            val error = position - predicted
            val speedScale = max(1.0, max(previousSpeed, speed))
            estimatedPositionMs = if (abs(error) > DISCONTINUITY_FALLBACK_MS * speedScale) {
                // A missing engine event or a stalled clock must not produce lasting drift.
                position
            } else {
                // Ignore normal position-sampling quantization. Beyond that dead zone, slew
                // by at most 10% of a frame advance, never reversing animation to catch up.
                val excess = (abs(error) - SAMPLE_TOLERANCE_MS * speedScale).coerceAtLeast(0.0)
                val correction = minOf(excess, advance * MAX_CORRECTION_FRACTION) * sign(error)
                (predicted + correction).coerceAtLeast(0.0)
            }
        }
        initialized = true
        lastFrameTimeNanos = frameTimeNanos
        previousSpeed = if (playing) speed else 1.0
        wasPlaying = playing
        return estimatedPositionMs.toLong()
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000.0
        const val MAX_FRAME_GAP_MS = 250.0
        const val SAMPLE_TOLERANCE_MS = 50.0
        const val DISCONTINUITY_FALLBACK_MS = 250.0
        const val MAX_CORRECTION_FRACTION = 0.1
    }
}
