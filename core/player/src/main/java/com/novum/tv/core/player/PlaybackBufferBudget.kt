package com.novum.tv.core.player

import android.app.ActivityManager
import android.content.Context
import androidx.media3.exoplayer.DefaultLoadControl

/** Shared with the encoded audio stall check so an ordinary rebuffer never qualifies early. */
const val REBUFFER_PLAYBACK_MS = 3_000

/** A time window never overrides the byte ceiling on small television heaps. */
internal fun playbackBufferBytes(memoryClassMb: Int, availableBytes: Long, lowRam: Boolean): Int {
    val heapBudget = memoryClassMb.toLong().coerceAtLeast(16) * 1024 * 1024 / 8
    val availableBudget = availableBytes.coerceAtLeast(0) / 16
    val ceiling = (if (lowRam) 24 else 96) * 1024 * 1024L
    return minOf(heapBudget, availableBudget, ceiling).coerceIn(4 * 1024 * 1024L, ceiling).toInt()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun memoryAwareLoadControl(context: Context): DefaultLoadControl {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    return DefaultLoadControl.Builder()
        .setBufferDurationsMs(30_000, 90_000, 1_500, REBUFFER_PLAYBACK_MS)
        .setTargetBufferBytes(playbackBufferBytes(manager.memoryClass, memory.availMem, manager.isLowRamDevice))
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(0, false)
        .build()
}
