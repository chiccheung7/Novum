package com.novum.tv.ui.screen.player

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.unit.dp
import androidx.media3.common.text.Cue
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Match Media3's two-pass SubtitlePainter layout, including horizontal cue constraints. */
@Suppress("DEPRECATION")
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun measureSubtitleCueHeight(cue: Cue, fontPx: Float, typeface: Typeface, parentWidthPx: Int): Float {
    val text = cue.text?.takeIf { it.isNotEmpty() } ?: return 0f
    if (cue.bitmap != null || parentWidthPx <= 0 || !fontPx.isFinite() || fontPx <= 0f) return 0f
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = fontPx
        this.typeface = typeface
    }
    val padding = (fontPx * .125f).roundToInt()
    var available = parentWidthPx - padding * 2
    if (cue.size != Cue.DIMEN_UNSET) available = (available * cue.size).toInt()
    if (available <= 0) return 0f
    val alignment = cue.textAlignment ?: Layout.Alignment.ALIGN_CENTER
    val initial = StaticLayout(text, paint, available, alignment, 1f, 0f, true)
    var width = (0 until initial.lineCount).maxOfOrNull { ceil(initial.getLineWidth(it).toDouble()).toInt() } ?: 0
    if (cue.size != Cue.DIMEN_UNSET) width = maxOf(width, available)
    width += padding * 2
    if (cue.position != Cue.DIMEN_UNSET) {
        val anchor = (parentWidthPx * cue.position).roundToInt()
        val left = when (cue.positionAnchor) {
            Cue.ANCHOR_TYPE_END -> anchor - width
            Cue.ANCHOR_TYPE_MIDDLE -> (anchor * 2 - width) / 2
            else -> anchor
        }.coerceAtLeast(0)
        width = minOf(left + width, parentWidthPx) - left
    }
    if (width <= 0) return 0f
    return maxOf(initial.height, StaticLayout(text, paint, width, alignment, 1f, 0f, true).height).toFloat()
}

/** Place ordinary text in screen coordinates after font controls, bilingual styling and wrapping. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun positionDefaultSubtitleCues(
    cues: List<Cue>,
    viewportWidthPx: Int,
    screenHeightPx: Int,
    fontPx: Float,
    typeface: Typeface,
    letterboxPx: Float,
    offsetLevel: Int = 0,
    controlsShown: Boolean = false,
    density: Float = 1f,
    primaryLanguage: String = "",
): List<Cue> {
    if (viewportWidthPx <= 0 || screenHeightPx <= 0 || !density.isFinite() || density <= 0f) return cues
    val styled = cues.map { cue ->
        if (usesDefaultSubtitlePosition(cue)) withUserSubtitleStyle(fitUnboundedSubtitle(cue), primaryLanguage) else cue
    }
    val height = styled.filter(::usesDefaultSubtitlePosition).maxOfOrNull {
        measureSubtitleCueHeight(it, fontPx, typeface, viewportWidthPx)
    } ?: return cues
    val placement = subtitlePlacement((screenHeightPx / density).dp, (letterboxPx / density).dp,
        (height / density).dp, offsetLevel, controlsShown)
    val line = placement.top.value * density / screenHeightPx
    return styled.map { cue ->
        if (usesDefaultSubtitlePosition(cue)) cue.buildUpon()
            .setLine(line, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build() else cue
    }
}

/** Keep distinct bottom-aligned authored rows together without moving signs or bitmap art. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun positionBottomSubtitleCues(
    cues: List<Cue>,
    viewportWidthPx: Int,
    screenHeightPx: Int,
    fontPx: Float,
    typeface: Typeface,
    viewportHeightPx: Float,
    letterboxPx: Float,
    offsetLevel: Int,
    controlsShown: Boolean,
    density: Float,
    primaryLanguage: String,
): List<Cue> {
    if (viewportWidthPx <= 0 || screenHeightPx <= 0 || viewportHeightPx <= 0f || density <= 0f) return cues
    val styled = cues.map { withUserSubtitleStyle(it, primaryLanguage) }
    val heights = styled.map { measureSubtitleCueHeight(it, fontPx, typeface, viewportWidthPx) }
    // The centered video-sized view extends above the screen when Crop enlarges
    // narrow video. Its origin can be negative even though no letterbox remains.
    val viewportTopPx = (screenHeightPx - viewportHeightPx) / 2f
    val top = styled.indices.minOfOrNull { viewportTopPx + styled[it].line * viewportHeightPx - heights[it] } ?: return cues
    val bottom = styled.maxOf { viewportTopPx + it.line * viewportHeightPx }
    val placement = subtitlePlacement((screenHeightPx / density).dp, (letterboxPx / density).dp,
        ((bottom - top) / density).dp, offsetLevel, controlsShown)
    return styled.mapIndexed { index, cue ->
        val originalTop = viewportTopPx + cue.line * viewportHeightPx - heights[index]
        cue.buildUpon().setLine((placement.top.value * density - viewportTopPx + originalTop - top) / viewportHeightPx, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START).build()
    }
}
