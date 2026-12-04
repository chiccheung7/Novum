package com.novum.tv.ui.screen.player

import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only the active finite direct-play file can acquire the shared range-prefetch budget. */
internal fun canParallelBuffer(plan: PlaybackPlan?, requestUrl: String): Boolean {
    if (plan == null || plan.method != PlayMethod.DirectPlay ||
        (plan.durationMs ?: 0L) <= 0L || plan.streamStartPositionMs != 0L ||
        plan.serverSubtitleSelection || plan.burnedInSubtitleLabel != null
    ) return false
    val url = requestUrl.toHttpUrlOrNull() ?: return false
    if (url != plan.url.toHttpUrlOrNull()) return false
    val path = url.encodedPath.lowercase()
    if (path.endsWith(".m3u8") || path.endsWith(".mpd") ||
        path.split('/').any { it in setOf("hls", "dash", "livetv", "transcode", "subtitles") }
    ) return false
    return plan.videoSpec?.container?.lowercase() in FILE_CONTAINERS
}

private val FILE_CONTAINERS = setOf("mkv", "matroska", "mp4", "m4v", "mov", "webm", "avi", "mpeg", "mpg", "ts", "m2ts")
