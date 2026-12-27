package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Player
import com.novum.tv.model.PlaybackPlan
import kotlin.math.abs
import kotlinx.coroutines.delay

/** Keep adding key presses to the pending target until the local player catches up. */
internal fun playbackSeekTarget(currentPositionMs: Long, pendingTargetMs: Long?, deltaMs: Long, durationMs: Long): Long {
    val start = pendingTargetMs ?: currentPositionMs
    val bounded = if (durationMs > 0) start.coerceAtMost(durationMs) else start
    val target = (bounded + deltaMs).coerceAtLeast(0L)
    return if (durationMs > 0) target.coerceAtMost(durationMs) else target
}

/** Confirm the player's absolute timeline is close enough to the requested seek target. */
internal fun playbackSeekReached(
    currentPositionMs: Long,
    targetPositionMs: Long,
    toleranceMs: Long = MAX_SEEK_TOLERANCE_MS,
): Boolean = abs(currentPositionMs - targetPositionMs) <= toleranceMs

internal fun Player.activePlaybackPlan(): PlaybackPlan? =
    currentMediaItem?.localConfiguration?.tag as? PlaybackPlan

/** Direct streams use Media3 time. Frame-rate samplers need no media item lookup. */
internal fun Player.mediaPositionMs(): Long = currentPosition.coerceAtLeast(0L)

internal fun Player.mediaBufferedPositionMs(): Long = bufferedPosition.coerceAtLeast(0L)

internal fun Player.mediaDurationMs(): Long {
    val plan = activePlaybackPlan()
    return plan?.durationMs?.takeIf { it > 0 }
        ?: duration.takeIf { it != C.TIME_UNSET && it > 0 }
        ?: 0L
}

/** Seek locally when the current media source advertises random access. */
internal fun Player.seekToMediaPosition(positionMs: Long) {
    val target = positionMs.coerceAtLeast(0L)
    if (isCurrentMediaItemSeekable) seekTo(target)
}

/**
 * A buffering player may temporarily lose its seek map. Only count stable playback toward
 * rejection, and give a dropped seek one retry. Never reissue a seek while it is loading.
 * null means a newer target, a lock, or playback recovery superseded this operation.
 */
internal suspend fun Player.confirmLocalSeek(targetMs: Long, stillCurrent: () -> Boolean): Boolean? {
    var sent = false
    var retried = false
    var toleranceMs = MAX_SEEK_TOLERANCE_MS
    var readyMs = 0L
    var idleMs = 0L
    while (stillCurrent()) {
        val state = playbackState
        if (state == Player.STATE_IDLE) {
            // An error is handled by playback recovery. A stopped player may still expose
            // the old timeline, so never dispatch to it or keep the preview frozen forever.
            if (playerError != null) return null
            if (idleMs >= SEEK_REJECT_MS) return false
            idleMs += SEEK_POLL_MS
            readyMs = 0L
            delay(SEEK_POLL_MS)
            continue
        }
        idleMs = 0L
        val stable = state == Player.STATE_READY || state == Player.STATE_ENDED
        if (sent && stable && playbackSeekReached(mediaPositionMs(), targetMs, toleranceMs)) return true
        if (isCurrentMediaItemSeekable && (!sent || stable && !retried && readyMs >= SEEK_RETRY_MS)) {
            // 连按后反向可能只移动一两秒。旧时钟仍停在原处时不能判为跳转成功。
            if (!sent) toleranceMs = (abs(mediaPositionMs() - targetMs) / 2).coerceIn(250L, MAX_SEEK_TOLERANCE_MS)
            retried = sent
            sent = true
            readyMs = 0L
            seekTo(targetMs)
        } else if (stable) {
            if (readyMs >= SEEK_REJECT_MS) return false
            readyMs += SEEK_POLL_MS
        } else {
            readyMs = 0L
        }
        delay(SEEK_POLL_MS)
    }
    return null
}

private const val MAX_SEEK_TOLERANCE_MS = 3_000L
private const val SEEK_POLL_MS = 50L
private const val SEEK_RETRY_MS = 350L
private const val SEEK_REJECT_MS = 750L
