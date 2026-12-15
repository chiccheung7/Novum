package com.novum.tv.ui.screen.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Actual displayed video rectangle, shared by subtitle positioning and letterbox calculations. */
internal data class VideoViewport(val width: Float, val height: Float)

internal fun videoViewport(width: Float, height: Float, aspect: Float?, mode: VideoScaleMode): VideoViewport {
    if (width <= 0f || height <= 0f || aspect == null || !aspect.isFinite() || aspect <= 0f || mode == VideoScaleMode.Stretch) {
        return VideoViewport(width.coerceAtLeast(0f), height.coerceAtLeast(0f))
    }
    val fitWidth = minOf(width, height * aspect)
    val fitHeight = fitWidth / aspect
    val zoom = if (mode == VideoScaleMode.Crop) maxOf(width / fitWidth, height / fitHeight) else 1f
    return VideoViewport(fitWidth * zoom, fitHeight * zoom)
}

internal fun bottomLetterboxHeight(width: Float, height: Float, aspect: Float?, mode: VideoScaleMode): Float =
    videoViewport(width, height, aspect, mode).bottomLetterboxHeight(height)

internal fun VideoViewport.bottomLetterboxHeight(screenHeight: Float): Float =
    ((screenHeight - height) / 2f).coerceAtLeast(0f)

internal val SUBTITLE_BOTTOM_WITH_CONTROLS = 196.dp
internal val SUBTITLE_BOTTOM_IDLE = 40.dp

/** Media3 grows a multiline cue upward from its bottom edge, regardless of text size. */
internal fun subtitleIdleBottom(screenHeight: Dp, letterbox: Dp): Dp {
    val visibleHeight = (screenHeight - letterbox * 2).coerceAtLeast(0.dp)
    val margin = (visibleHeight * 0.075f).coerceIn(12.dp, SUBTITLE_BOTTOM_IDLE)
    return letterbox + margin.coerceAtMost(visibleHeight / 2)
}

internal fun subtitleManualLift(level: Int): Dp = when (level.coerceIn(0, 4)) {
    1 -> 40.dp
    2 -> 80.dp
    3 -> (-40).dp
    4 -> (-80).dp
    else -> 0.dp
}

internal fun subtitleLift(idleBottom: Dp, level: Int, controlsShown: Boolean): Dp {
    val manual = subtitleManualLift(level)
    return if (controlsShown) {
        (SUBTITLE_BOTTOM_WITH_CONTROLS - idleBottom).coerceAtLeast(0.dp) + manual.coerceAtLeast(0.dp)
    } else manual.coerceAtLeast(12.dp - idleBottom)
}
