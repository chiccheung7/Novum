package com.novum.tv.ui.screen.player

import android.os.SystemClock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.Collections
import java.util.IdentityHashMap

internal data class NetworkTransferSample(
    val receivedBitsPerSecond: Long = -1L,
    val activeBitsPerSecond: Long = -1L,
    val bytesReceived: Long = 0L,
    val transferring: Boolean = false,
)

/** Counts received network bytes instead of inferring download speed from the encoded video bitrate. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NetworkSpeedMeter(private val clockMs: () -> Long = SystemClock::elapsedRealtime) : TransferListener {
    private var sampleStartedMs: Long? = null
    private var pendingBytes = 0L
    private var receivedAnyBytes = false
    private val activeSources = Collections.newSetFromMap(IdentityHashMap<DataSource, Boolean>())
    private var activeUpdatedMs = clockMs()
    private var activeTimeMs = 0L
    private var totalBytes = 0L

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    @Synchronized
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        if (!isNetwork) return
        accountActiveTime()
        activeSources.add(source)
        if (sampleStartedMs == null) sampleStartedMs = clockMs()
    }

    @Synchronized
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (!isNetwork || bytesTransferred <= 0 || !activeSources.contains(source)) return
        if (sampleStartedMs == null) sampleStartedMs = clockMs()
        receivedAnyBytes = true
        pendingBytes += bytesTransferred
        totalBytes += bytesTransferred
    }

    @Synchronized
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        if (!isNetwork) return
        accountActiveTime()
        activeSources.remove(source)
    }

    /** -1 means no sample yet; zero means the current sampling interval downloaded no data. */
    @Synchronized
    fun sampleBitsPerSecond(): Long = sample().receivedBitsPerSecond

    /** Active average excludes intervals when Media3 has stopped reading with a full buffer. */
    @Synchronized
    fun sample(): NetworkTransferSample {
        val now = clockMs()
        accountActiveTime()
        val started = sampleStartedMs
        sampleStartedMs = now
        val elapsed = (now - (started ?: now)).coerceAtLeast(1L)
        val speed = if (!receivedAnyBytes || started == null) -1L else rate(pendingBytes, elapsed)
        pendingBytes = 0L
        return NetworkTransferSample(
            receivedBitsPerSecond = speed,
            activeBitsPerSecond = if (totalBytes > 0 && activeTimeMs > 0) rate(totalBytes, activeTimeMs) else -1L,
            bytesReceived = totalBytes,
            transferring = activeSources.isNotEmpty(),
        )
    }

    @Synchronized
    fun reset() {
        sampleStartedMs = null
        pendingBytes = 0L
        receivedAnyBytes = false
        activeTimeMs = 0L
        totalBytes = 0L
        activeSources.clear()
        activeUpdatedMs = clockMs()
    }

    private fun accountActiveTime() {
        val now = clockMs()
        if (activeSources.isNotEmpty()) activeTimeMs += (now - activeUpdatedMs).coerceAtLeast(0L)
        activeUpdatedMs = now
    }

    private fun rate(bytes: Long, ms: Long): Long = (bytes.toDouble() * 8_000.0 / ms.coerceAtLeast(1L)).toLong()
}
