package com.novum.tv.ui.component

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * 快扫进行中信号：按导航 KeyDown 间隔判断是否快速移动焦点。
 * 首次交互和慢速按键也为焦点与页面切换保留短暂的图片加载空档。
 * 快扫时进一步延后未命中内存缓存的图片请求，以及续播卡缺失标志的补查。
 * 状态记录到期时间；读取方按当前 uptime 判断或等待窗口结束。
 * 相邻按键间隔不超过 [FAST_KEY_INTERVAL_MS] 即判为快扫，窗口时长见 [CLEAR_DELAY_MS]。
 */
object NovumFastNav {

    /** 快扫窗口到期时刻（uptime ms）；0 = 从未快扫。快照状态，见类 KDoc。 */
    private var activeUntilMs by mutableLongStateOf(0L)

    // Image fetchers can wait on worker threads. This deadline does not invalidate composition.
    @Volatile private var interactionUntilMs = 0L

    /** 包括长按重复事件，松手后立即反向仍属于同一段连续导航。 */
    private var lastNavKeyMs: Long? = null

    /** 快扫窗口：最后一次触发后多久内仍视为「快扫中」。 */
    private const val CLEAR_DELAY_MS = 450L

    /** 相邻导航键间隔 ≤ 此值（ms）判定为快扫键流。 */
    private const val FAST_KEY_INTERVAL_MS = 300L

    private const val INTERACTION_DELAY_MS = 150L

    /** Give input handling a brief head start without classifying an isolated key as fast navigation. */
    fun onUserInteraction(nowMs: Long = SystemClock.uptimeMillis()) {
        interactionUntilMs = maxOf(interactionUntilMs, nowMs + INTERACTION_DELAY_MS)
    }

    /**
     * 每次导航 KeyDown（非 repeat）调用一次：间隔够近即判快扫并延长窗口。
     *
     * @return true = 本次键入被判定为快扫键流的一部分。
     */
    fun onNavKeyDown(nowMs: Long = SystemClock.uptimeMillis()): Boolean {
        val previous = lastNavKeyMs
        val isFastScan = previous != null && nowMs - previous in 0..FAST_KEY_INTERVAL_MS
        if (isFastScan) poke(nowMs) else {
            lastNavKeyMs = nowMs
            onUserInteraction(nowMs)
        }
        return isFastScan
    }

    /** repeat 键序内每次按键调用：延长快扫窗口。 */
    fun poke(nowMs: Long = SystemClock.uptimeMillis()) {
        onUserInteraction(nowMs)
        lastNavKeyMs = nowMs
        activeUntilMs = maxOf(activeUntilMs, nowMs + CLEAR_DELAY_MS)
    }

    // Robolectric resets uptime between tests but can reuse the same process-wide gate.
    internal fun resetForTests() {
        lastNavKeyMs = null
        activeUntilMs = 0L
        interactionUntilMs = 0L
    }

    /** 当前是否处于快扫窗口。 */
    fun isActive(nowMs: Long = SystemClock.uptimeMillis()): Boolean = nowMs < activeUntilMs

    /** 连续按键会延长等待。卡片离开组合时，等待中的请求可直接取消。 */
    suspend fun awaitIdle(nowMs: () -> Long = SystemClock::uptimeMillis) {
        while (true) {
            val remaining = maxOf(activeUntilMs, interactionUntilMs) - nowMs()
            if (remaining <= 0) return
            delay(remaining)
        }
    }
}
