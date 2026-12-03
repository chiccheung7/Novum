package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackBufferBudgetTest {
    private val mb = 1024 * 1024

    @Test fun smallHeapLimitsLargeAvailableMemory() {
        assertEquals(16 * mb, playbackBufferBytes(128, 4_000L * mb, false))
    }

    @Test fun memoryPressureLimitsLargeHeap() {
        assertEquals(8 * mb, playbackBufferBytes(1024, 128L * mb, false))
    }

    @Test fun lowRamAndLargeHeapHaveDifferentCeilings() {
        assertEquals(24 * mb, playbackBufferBytes(2048, 8_000L * mb, true))
        assertEquals(96 * mb, playbackBufferBytes(2048, 8_000L * mb, false))
    }
}
