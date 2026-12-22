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
internal val SUBTITLE_EDGE_GAP = 6.dp

/** Screen coordinates of a complete dialogue block, including its measured line spacing. */
internal data class SubtitlePlacement(val top: Dp, val bottom: Dp, val inLetterbox: Boolean)

/** Keep the entire block on one side of the picture/letterbox boundary. */
internal fun subtitlePlacement(
    screenHeight: Dp,
    letterbox: Dp,
    groupHeight: Dp,
    offsetLevel: Int = 0,
    controlsShown: Boolean = false,
): SubtitlePlacement {
    val screen = screenHeight.value.takeIf { it.isFinite() && it > 0f } ?: 0f
    val edge = minOf(SUBTITLE_EDGE_GAP.value, screen / 2f)
    val height = (groupHeight.value.takeIf { it.isFinite() } ?: 0f)
        .coerceIn(0f, (screen - edge * 2f).coerceAtLeast(0f))
    val bar = (letterbox.value.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, screen / 2f)
    val pictureBottom = screen - bar
    val canUseBar = bar >= height + edge * 2f
    val margin = ((screen - bar * 2f) * .075f).coerceIn(12f, SUBTITLE_BOTTOM_IDLE.value)
    val defaultTop = if (bar > 0f && canUseBar) pictureBottom + edge
        else pictureBottom - margin - height
    val manual = subtitleManualLift(offsetLevel).value
    var top = (defaultTop - manual).coerceIn(edge, (screen - edge - height).coerceAtLeast(edge))
    if (controlsShown) {
        val controlsBottom = (screen - SUBTITLE_BOTTOM_WITH_CONTROLS.value - manual.coerceAtLeast(0f))
            .coerceIn(edge + height, (screen - edge).coerceAtLeast(edge + height))
        top = minOf(top, controlsBottom - height)
    }
    if (bar > 0f && top < pictureBottom + edge && top + height > pictureBottom - edge) {
        // A manual offset can land in the gap. Finish the move as a whole block.
        top = if (manual < 0f && canUseBar && !controlsShown) pictureBottom + edge
            else (pictureBottom - edge - height).coerceAtLeast(edge)
    }
    val bottom = top + height
    return SubtitlePlacement(top.dp, bottom.dp, bar > 0f && top >= pictureBottom + edge && bottom <= screen - edge)
}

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
