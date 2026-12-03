package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Playback speed labels use byte units. */
class PlayerFormatTest {

    @Test
    fun unknownDurationDoesNotLookLikeAnEndedVideo() {
        assertEquals("--:--", formatRemaining(positionMs = 12_000L, durationMs = 0L))
        assertEquals("--:--", formatRemaining(positionMs = 12_000L, durationMs = -1L))
        assertEquals("-01:48", formatRemaining(positionMs = 12_000L, durationMs = 120_000L))
    }

    @Test
    fun convertsBitsToMegabytes() {
        // 8 Mbps = 1 MB/s
        assertEquals("1.0 MB/s", formatSpeed(8_000_000L))
        // 27.4 Mbps ≈ 3.4 MB/s（宽带典型值）
        assertEquals("3.4 MB/s", formatSpeed(27_450_000L))
        assertEquals("3.4 MB/s", formatSpeed(27_450_000L))
    }

    @Test
    fun fallsBackToKilobytesBelowOneMegabyte() {
        // 6.8 Mbps = 850 KB/s
        assertEquals("850 KB/s", formatSpeed(6_800_000L))
        assertEquals("850 KB/s", formatSpeed(6_800_000L))
    }

    @Test
    fun zeroBandwidthFallsBackToKilobytesNotNegative() {
        // 起播首轮无估计值：调用方不显示文案，但函数本身对 0 不能产出异常值
        assertEquals("0 KB/s", formatSpeed(0L))
        assertEquals("0 KB/s", formatSpeed(-1L))
    }
}
