package com.novum.tv.ui.screen.player

import kotlin.math.abs
import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmuPlaybackClockTest {
    @Test
    fun coarseMediaSamplesStillAdvanceOnEveryDisplayFrame() {
        for (refreshRate in listOf(24, 50, 60, 72, 90, 120, 144, 240)) {
            for (sampleIntervalMs in listOf(10L, 40L)) {
                val clock = DanmuPlaybackClock()
                var previous = clock.positionMs(0L, 10_000L, true, 1f)
                for (frame in 1..refreshRate * 5) {
                    val frameNanos = (frame * 1_000_000_000.0 / refreshRate).roundToLong()
                    val elapsedMs = frameNanos / 1_000_000L
                    val sampledPosition = 10_000L + elapsedMs / sampleIntervalMs * sampleIntervalMs
                    val position = clock.positionMs(frameNanos, sampledPosition, true, 1f)
                    assertTrue("$refreshRate Hz/$sampleIntervalMs ms: each frame advances", position > previous)
                    assertTrue(
                        "$refreshRate Hz/$sampleIntervalMs ms: no sample-sized jumps",
                        abs(position - (10_000L + elapsedMs)) <= 1L,
                    )
                    previous = position
                }
            }
        }
    }

    @Test
    fun pausedOrBufferingPlaybackUsesTheRealPositionWithoutExtrapolation() {
        val clock = DanmuPlaybackClock()
        assertEquals(1_000L, clock.positionMs(0L, 1_000L, true, 1f))
        assertEquals(1_016L, clock.positionMs(ms(16), 1_010L, true, 1f))
        assertEquals(1_010L, clock.positionMs(ms(32), 1_010L, false, 1f))
        assertEquals(1_010L, clock.positionMs(ms(10_000), 1_010L, false, 1f))
        assertEquals(975L, clock.positionMs(ms(10_016), 975L, false, 1f))
        assertEquals(975L, clock.positionMs(ms(10_032), 975L, true, 1f))
        assertEquals(991L, clock.positionMs(ms(10_048), 985L, true, 1f))
    }

    @Test
    fun explicitDiscontinuitiesImmediatelyApplySmallSeeksAndMediaTransitions() {
        val clock = DanmuPlaybackClock()
        clock.positionMs(0L, 1_000L, true, 1f)
        assertEquals(1_016L, clock.positionMs(ms(16), 1_010L, true, 1f))
        clock.reset()
        assertEquals("Even a sub-tolerance backward seek is exact", 995L, clock.positionMs(ms(32), 995L, true, 1f))
        assertEquals(1_011L, clock.positionMs(ms(48), 1_005L, true, 1f))
        clock.reset()
        assertEquals("A new item cannot inherit the previous animation position", 20L, clock.positionMs(ms(64), 20L, true, 1f))
        assertEquals(36L, clock.positionMs(ms(80), 30L, true, 1f))
    }

    @Test
    fun speedChangesAlterTheFollowingFrameSlopeWithoutPositionJumps() {
        val clock = DanmuPlaybackClock()
        assertEquals(1_000L, clock.positionMs(0L, 1_000L, true, 1f))
        assertEquals(1_100L, clock.positionMs(ms(100), 1_100L, true, 2f))
        assertEquals(1_132L, clock.positionMs(ms(116), 1_130L, true, 2f))
        assertEquals(1_164L, clock.positionMs(ms(132), 1_160L, true, 0.5f))
        assertEquals(1_172L, clock.positionMs(ms(148), 1_170L, true, 0.5f))
    }

    @Test
    fun longRunningClockCorrectionRemainsBoundedAndDoesNotReverseMotion() {
        val clock = DanmuPlaybackClock()
        var previous = clock.positionMs(0L, 0L, true, 1f)
        // An independently clocked engine running 0.3% slower, sampled every 40ms.
        // Uncorrected Vsync extrapolation would drift by five seconds in this interval.
        for (frame in 1..100_000) {
            val frameNanos = (frame * 1_000_000_000.0 / 60).roundToLong()
            val sampled = ((frameNanos / 1_000_000.0 * 0.997).toLong() / 40L) * 40L
            val position = clock.positionMs(frameNanos, sampled, true, 1f)
            assertTrue("Clock synchronization must remain smooth", position - previous in 14L..19L)
            assertTrue("Clock synchronization must not accumulate drift", abs(position - sampled) <= 70L)
            previous = position
        }
    }

    @Test
    fun backwardsOrLongFrameIntervalsRebaseToTheRealClock() {
        val clock = DanmuPlaybackClock()
        clock.positionMs(ms(100), 1_000L, true, 1f)
        assertEquals(1_016L, clock.positionMs(ms(116), 1_010L, true, 1f))
        assertEquals(1_005L, clock.positionMs(ms(110), 1_005L, true, 1f))
        assertEquals(3_000L, clock.positionMs(ms(1_000), 3_000L, true, 1f))
        assertEquals(3_000L, clock.positionMs(ms(1_000), 3_000L, true, 1f))
        assertEquals(3_016L, clock.positionMs(ms(1_016), 3_010L, true, 1f))
    }

    @Test
    fun malformedInputsCannotLeakNegativePositionsOrNonFiniteSpeed() {
        for (speed in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)) {
            val clock = DanmuPlaybackClock()
            assertEquals(0L, clock.positionMs(Long.MIN_VALUE, -500L, true, speed))
            assertEquals(5L, clock.positionMs(Long.MAX_VALUE, 5L, true, speed))
            assertEquals(5L, clock.positionMs(0L, 5L, true, 1f))
            assertEquals(21L, clock.positionMs(ms(16), 15L, true, 1f))
        }
    }

    @Test
    fun anUnsignalledLargePositionChangeStillRebasesInsteadOfDrifting() {
        val clock = DanmuPlaybackClock()
        clock.positionMs(0L, 10_000L, true, 1f)
        assertEquals(30_000L, clock.positionMs(ms(16), 30_000L, true, 1f))
        assertEquals(1_000L, clock.positionMs(ms(32), 1_000L, true, 1f))
    }

    private fun ms(value: Long): Long = value * 1_000_000L
}
