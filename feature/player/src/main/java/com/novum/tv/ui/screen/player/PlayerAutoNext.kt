package com.novum.tv.ui.screen.player

/**
 * 自动连播切换点：结尾前 5 秒，倒计时从结尾前 15 秒开始。
 *
 * 时长未知或短于预留片尾时长时，不启用自动连播窗口。
 */
internal fun computeAutoNextSwitchAt(
    durationMs: Long,
    outroStartMs: Long? = null,
    autoSkipMarkers: Boolean = true,
    introEndMs: Long? = null,
): Long? {
    if (durationMs <= 0L) return null
    if (autoSkipMarkers) validatedOutroStartMs(durationMs, introEndMs, outroStartMs)?.let { return it }
    return (durationMs - AUTO_NEXT_FALLBACK_TAIL_MS).takeIf { it > 0L }
}

/** Both ending-seek and next-episode paths must reject an outro inside the intro. */
internal fun validatedOutroStartMs(durationMs: Long, introEndMs: Long?, outroStartMs: Long?): Long? {
    val intro = introEndMs?.takeIf { it > 0L && it < durationMs }
    return outroStartMs?.takeIf { it > 0L && it < durationMs && (intro == null || it > intro) }
}

/** 自动连播倒计时长度（10 秒）。 */
internal const val AUTO_NEXT_COUNTDOWN_MS = 10_000L

/** 自动切集窗口秒数上限，用于内部剩余时长计算。 */
internal const val AUTO_NEXT_COUNTDOWN_S = 10

/** 自动连播切换点距结尾的留量。 */
internal const val AUTO_NEXT_FALLBACK_TAIL_MS = 5_000L
