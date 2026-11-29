package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Player keeps byte units; diagnostics also show the equivalent bitrate. */
class PlayerFormatTest {

    @Test
    fun convertsBitsToMegabytes() {
        // 8 Mbps = 1 MB/s
        assertEquals("1.0 MB/s", formatByteSpeed(8_000_000L))
        // 27.4 Mbps ≈ 3.4 MB/s（宽带典型值）
        assertEquals("3.4 MB/s", formatByteSpeed(27_450_000L))
        assertEquals("3.4 MB/s", formatSpeed(27_450_000L))
    }

    @Test
    fun fallsBackToKilobytesBelowOneMegabyte() {
        // 6.8 Mbps = 850 KB/s
        assertEquals("850 KB/s", formatByteSpeed(6_800_000L))
        assertEquals("850 KB/s", formatSpeed(6_800_000L))
    }

    @Test
    fun zeroBandwidthFallsBackToKilobytesNotNegative() {
        // 起播首轮无估计值：调用方不显示文案，但函数本身对 0 不能产出异常值
        assertEquals("0 KB/s", formatSpeed(0L))
        assertEquals("0 KB/s", formatByteSpeed(-1L))
    }

    @Test fun diagnosticShowsEquivalentUnits() {
        assertEquals("12.5 MB/s · 100.0 Mbps", dualRate(100_000_000L))
    }
}
