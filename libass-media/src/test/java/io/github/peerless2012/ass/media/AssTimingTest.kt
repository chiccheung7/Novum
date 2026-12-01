package io.github.peerless2012.ass.media

import org.junit.Assert.assertEquals
import org.junit.Test

class AssTimingTest {
    @Test fun clockUsesActualOffsetForInitialAndSubsequentMedia() {
        assertEquals(2_000_000L, assMediaTimeUs(1_000_002_000_000L, 1_000_000_000_000L))
        assertEquals(7_500_000L, assMediaTimeUs(42_500_000L, 35_000_000L))
        assertEquals(0L, assMediaTimeUs(8_000_000L, 8_000_000L))
    }

    @Test fun positiveDelayMovesSubtitlesLaterWithoutClampingToZero() {
        assertEquals(-500_000L, subtractSaturated(100_000, 600_000))
        assertEquals(800_000L, subtractSaturated(1_000_000, 200_000))
    }

    @Test fun overflowNeverWrapsToAnUnrelatedMediaTime() {
        assertEquals(Long.MIN_VALUE, subtractSaturated(Long.MIN_VALUE, 1))
        assertEquals(Long.MAX_VALUE, subtractSaturated(Long.MAX_VALUE, -1))
    }
}
