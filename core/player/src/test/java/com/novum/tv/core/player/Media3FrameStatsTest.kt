package com.novum.tv.core.player

import androidx.media3.exoplayer.DecoderCounters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Media3FrameStatsTest {
    @Test fun aReusedRendererStartsTheNewItemAtMeasuredZero() {
        val frames = Media3FrameStats()
        val counters = counters(dropped = 30, inputDropped = 4, rendered = 100)
        frames.reset(counters)
        assertEquals(Media3FrameCounts(0, 0, 0), frames.sample(counters))
        counters.droppedBufferCount = 35
        counters.droppedInputBufferCount = 5
        counters.renderedOutputBufferCount = 120
        assertEquals(Media3FrameCounts(5, 1, 20), frames.sample(counters))
    }

    @Test fun theFirstSourceCountsFromZeroWithoutAddingInputDropsToTotalDrops() {
        val frames = Media3FrameStats()
        val counters = counters(dropped = 10, inputDropped = 3, rendered = 50)
        assertEquals(Media3FrameCounts(10, 3, 50), frames.sample(counters))
        assertEquals(Media3FrameCounts(10, 3, 50), frames.sample(counters))
    }

    @Test fun changingSourceCarriesOnlyTheLastMeasuredOldContribution() {
        val frames = Media3FrameStats()
        val first = counters(dropped = 3, inputDropped = 1, rendered = 10)
        assertEquals(Media3FrameCounts(3, 1, 10), frames.sample(first))
        first.droppedBufferCount = 99
        first.droppedInputBufferCount = 50
        first.renderedOutputBufferCount = 999
        val second = counters(dropped = 2, inputDropped = 1, rendered = 6)
        assertEquals(Media3FrameCounts(5, 2, 16), frames.sample(second))
        second.droppedBufferCount = 4
        second.droppedInputBufferCount = 2
        second.renderedOutputBufferCount = 11
        assertEquals(Media3FrameCounts(7, 3, 21), frames.sample(second))
    }

    @Test fun aSourceChangeAfterBaselineCarriesOnlyThisItemsDelta() {
        val frames = Media3FrameStats()
        val first = counters(dropped = 100, inputDropped = 20, rendered = 1_000)
        frames.reset(first)
        first.droppedBufferCount = 103
        first.droppedInputBufferCount = 21
        first.renderedOutputBufferCount = 1_020
        assertEquals(Media3FrameCounts(3, 1, 20), frames.sample(first))
        assertEquals(Media3FrameCounts(5, 2, 30), frames.sample(counters(2, 1, 10)))
    }

    @Test fun rollbackOnTheSameObjectStartsANewRunAndKeepsSampledTotals() {
        val frames = Media3FrameStats()
        val counters = counters(dropped = 6, inputDropped = 2, rendered = 10)
        assertEquals(Media3FrameCounts(6, 2, 10), frames.sample(counters))
        counters.droppedBufferCount = 1
        counters.droppedInputBufferCount = 0
        counters.renderedOutputBufferCount = 3
        assertEquals(Media3FrameCounts(7, 2, 13), frames.sample(counters))
        counters.droppedBufferCount = 3
        counters.droppedInputBufferCount = 1
        counters.renderedOutputBufferCount = 7
        assertEquals(Media3FrameCounts(9, 3, 17), frames.sample(counters))
    }

    @Test fun aSingleCounterRollbackDoesNotRestartTheOtherMeasurements() {
        val frames = Media3FrameStats()
        val counters = counters(dropped = 10, inputDropped = 2, rendered = 100)
        frames.sample(counters)
        counters.droppedBufferCount = 3
        counters.droppedInputBufferCount = 3
        counters.renderedOutputBufferCount = 110
        assertEquals(Media3FrameCounts(13, 3, 110), frames.sample(counters))
    }

    @Test fun resetClearsCarriedTotalsAndUsesTheCurrentValuesAsBaseline() {
        val frames = Media3FrameStats()
        frames.sample(counters(10, 3, 100))
        val current = counters(2, 1, 20)
        assertEquals(Media3FrameCounts(12, 4, 120), frames.sample(current))
        frames.reset(current)
        assertEquals(Media3FrameCounts(0, 0, 0), frames.sample(current))
        current.droppedBufferCount = 5
        current.droppedInputBufferCount = 2
        current.renderedOutputBufferCount = 25
        assertEquals(Media3FrameCounts(3, 1, 5), frames.sample(current))
    }

    @Test fun anUnavailableSourceDoesNotEraseTheLastMeasuredRun() {
        val frames = Media3FrameStats()
        assertNull(frames.sample(null))
        val counters = counters(2, 1, 20)
        frames.sample(counters)
        assertNull(frames.sample(null))
        counters.droppedBufferCount = 3
        counters.renderedOutputBufferCount = 23
        assertEquals(Media3FrameCounts(3, 1, 23), frames.sample(counters))
    }

    @Test fun negativeCounterOverflowStaysUnknownWithoutPoisoningOtherCounters() {
        val frames = Media3FrameStats()
        val counters = counters(-1, 2, 100)
        assertEquals(Media3FrameCounts(null, 2, 100), frames.sample(counters))
        counters.droppedBufferCount = 3
        counters.droppedInputBufferCount = 3
        counters.renderedOutputBufferCount = 110
        assertEquals(Media3FrameCounts(null, 3, 110), frames.sample(counters))
        assertEquals(Media3FrameCounts(null, 4, 120), frames.sample(counters(1, 1, 10)))
        frames.reset()
        assertEquals(Media3FrameCounts(1, 1, 10), frames.sample(counters(1, 1, 10)))
    }

    @Test fun anUnknownBaselineCannotInventAResetDelta() {
        val frames = Media3FrameStats()
        val counters = counters(Int.MIN_VALUE, -1, 10)
        frames.reset(counters)
        counters.droppedBufferCount = 1
        counters.droppedInputBufferCount = 2
        counters.renderedOutputBufferCount = 15
        assertEquals(Media3FrameCounts(null, null, 5), frames.sample(counters))
    }

    @Test fun accumulatedTotalsUseLongsRatherThanOverflowingAnInt() {
        val frames = Media3FrameStats()
        val counters = counters(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        val maximum = Int.MAX_VALUE.toLong()
        assertEquals(Media3FrameCounts(maximum, maximum, maximum), frames.sample(counters))
        counters.droppedBufferCount = 0
        counters.droppedInputBufferCount = 0
        counters.renderedOutputBufferCount = 0
        assertEquals(Media3FrameCounts(maximum, maximum, maximum), frames.sample(counters))
        counters.droppedBufferCount = Int.MAX_VALUE
        counters.droppedInputBufferCount = Int.MAX_VALUE
        counters.renderedOutputBufferCount = Int.MAX_VALUE
        assertEquals(Media3FrameCounts(maximum * 2, maximum * 2, maximum * 2), frames.sample(counters))
    }

    private fun counters(dropped: Int, inputDropped: Int, rendered: Int) = DecoderCounters().apply {
        droppedBufferCount = dropped
        droppedInputBufferCount = inputDropped
        renderedOutputBufferCount = rendered
    }
}
