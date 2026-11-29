package com.novum.tv.ui.screen.player

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkSpeedMeterTest {
    private val source = Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, _, _ -> null } as DataSource
    private val spec = DataSpec(Uri.parse("https://example.test/video"))

    @Test fun receivedBytesAreMeasuredAndIdleIntervalsReturnZero() {
        var now = 0L
        val meter = NetworkSpeedMeter { now }
        assertEquals(-1L, meter.sampleBitsPerSecond())
        meter.onTransferStart(source, spec, true)
        meter.onBytesTransferred(source, spec, true, 100_000)
        now = 500
        assertEquals(1_600_000L, meter.sampleBitsPerSecond())
        now = 1000
        assertEquals(0L, meter.sampleBitsPerSecond())
        meter.onBytesTransferred(source, spec, true, 400_000)
        now = 1500
        assertEquals(6_400_000L, meter.sampleBitsPerSecond())
    }

    @Test fun localReadsDoNotFabricateNetworkSpeed() {
        var now = 0L
        val meter = NetworkSpeedMeter { now }
        meter.onTransferStart(source, spec, false)
        meter.onBytesTransferred(source, spec, false, 999_999)
        now = 500
        assertEquals(-1L, meter.sampleBitsPerSecond())
    }

    @Test fun activeAverageExcludesTheBufferedIdlePeriod() {
        var now = 0L
        val meter = NetworkSpeedMeter { now }
        meter.onTransferStart(source, spec, true)
        meter.onBytesTransferred(source, spec, true, 1_000_000)
        now = 1_000
        meter.onTransferEnd(source, spec, true)
        now = 10_000
        val first = meter.sample()
        assertEquals(800_000L, first.receivedBitsPerSecond)
        assertEquals(8_000_000L, first.activeBitsPerSecond)
        assertFalse(first.transferring)
        now = 20_000
        val idle = meter.sample()
        assertEquals(0L, idle.receivedBitsPerSecond)
        assertEquals(8_000_000L, idle.activeBitsPerSecond)
    }

    @Test fun resetRejectsLateBytesAndDoesNotLeakPreviousPlanTotals() {
        var now = 0L
        val meter = NetworkSpeedMeter { now }
        meter.onTransferStart(source, spec, true)
        meter.onBytesTransferred(source, spec, true, 500_000)
        now = 500
        meter.reset()
        meter.onBytesTransferred(source, spec, true, 500_000)
        meter.onTransferEnd(source, spec, true)
        val reset = meter.sample()
        assertEquals(0L, reset.bytesReceived)
        assertEquals(-1L, reset.activeBitsPerSecond)
        assertFalse(reset.transferring)
    }

    @Test fun concurrentSourcesCountWallTimeOnce() {
        var now = 0L
        val other = Proxy.newProxyInstance(DataSource::class.java.classLoader,
            arrayOf(DataSource::class.java)) { _, _, _ -> null } as DataSource
        val meter = NetworkSpeedMeter { now }
        meter.onTransferStart(source, spec, true)
        now = 250
        meter.onTransferStart(other, spec, true)
        meter.onBytesTransferred(source, spec, true, 500_000)
        meter.onBytesTransferred(other, spec, true, 500_000)
        now = 500
        meter.onTransferEnd(source, spec, true)
        now = 1_000
        meter.onTransferEnd(other, spec, true)
        assertEquals(8_000_000L, meter.sample().activeBitsPerSecond)
    }
}
