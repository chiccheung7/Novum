package com.novum.tv.ui.screen.player

/** 毫秒格式化为 `mm:ss` 或 `h:mm:ss`。 */
internal fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

/** 剩余时间：给进度条右侧用的 `-mm:ss`；未知时长显示 `--:--`。 */
internal fun formatRemaining(positionMs: Long, durationMs: Long): String {
    if (durationMs <= 0L) return "--:--"
    val remaining = (durationMs - positionMs).coerceAtLeast(0L)
    return "-${formatTime(remaining)}"
}

/** 倍速展示：1 → `1.0×`。 */
internal fun speedLabel(speed: Float): String = "%.2f×".format(speed).replace(".00×", ".0×")

/** 码率展示：12.4 Mbps / 820 kbps。 */
internal fun formatBitrate(bps: Long): String =
    if (bps >= 1_000_000) "%.1f Mbps".format(bps / 1_000_000f) else "${bps / 1000} kbps"

/** 将比特/秒换算为 MB/s 或 KB/s。 */
internal fun formatSpeed(bps: Long): String {
    val bytesPerSec = bps.coerceAtLeast(0L) / 8f
    return if (bytesPerSec >= 1_000_000f) {
        "%.1f MB/s".format(bytesPerSec / 1_000_000f)
    } else {
        "%.0f KB/s".format(bytesPerSec / 1000f)
    }
}
