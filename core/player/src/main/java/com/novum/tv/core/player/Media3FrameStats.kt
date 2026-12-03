package com.novum.tv.core.player

import androidx.media3.exoplayer.DecoderCounters

internal data class Media3FrameCounts(
    val dropped: Long?,
    val decoderDropped: Long?,
    val rendered: Long?,
)

/** Tracks this media item's measured deltas even when Media3 reuses a renderer or changes it. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Media3FrameStats {
    private var source: DecoderCounters? = null
    private val dropped = FrameCounter()
    private val decoderDropped = FrameCounter()
    private val rendered = FrameCounter()

    /** Existing counts become the new item's baseline; no source means the next run starts at zero. */
    fun reset(counters: DecoderCounters? = null) {
        counters?.ensureUpdated()
        source = counters
        dropped.reset(if (counters == null) 0 else counters.droppedBufferCount)
        decoderDropped.reset(if (counters == null) 0 else counters.droppedInputBufferCount)
        rendered.reset(if (counters == null) 0 else counters.renderedOutputBufferCount)
    }

    fun sample(counters: DecoderCounters?): Media3FrameCounts? {
        if (counters == null) return null
        counters.ensureUpdated()
        if (source !== counters) {
            if (source != null) {
                // The old object's last measured contribution is all we can attribute to this item.
                dropped.finishRun()
                decoderDropped.finishRun()
                rendered.finishRun()
            }
            source = counters
        }
        return Media3FrameCounts(
            dropped.sample(counters.droppedBufferCount),
            decoderDropped.sample(counters.droppedInputBufferCount),
            rendered.sample(counters.renderedOutputBufferCount),
        )
    }

    private class FrameCounter {
        private var baseline: Long? = 0
        private var last: Long? = 0
        private var carried: Long? = 0

        fun reset(value: Int) {
            baseline = value.toLong().takeIf { it >= 0 }
            last = baseline
            carried = if (baseline == null) null else 0
        }

        fun finishRun() {
            carried = total(last)
            baseline = 0
            last = 0
        }

        fun sample(value: Int): Long? {
            val measured = value.toLong().takeIf { it >= 0 }
            if (measured == null) {
                // A wrapped counter leaves an unmeasured interval. Do not later invent its total.
                carried = null
                return null
            }
            if (last?.let { measured < it } == true) finishRun()
            last = measured
            return total(measured)
        }

        private fun total(value: Long?): Long? {
            val start = baseline ?: return null
            val end = value ?: return null
            val previous = carried ?: return null
            if (end < start) return null
            val delta = end - start
            return if (delta <= Long.MAX_VALUE - previous) previous + delta else null
        }
    }
}
