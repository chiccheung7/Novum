package com.novum.tv.ui.screen.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import android.text.SpannableStringBuilder
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.core.designsystem.R
import kotlin.math.abs

/** 字幕层、缓冲指示、兜底提示条及其专属常量。 */

/**
 * 字幕层：控制条可见时上移，避免被进度条压住。
 *
 * 普通字幕的底边固定在可见画面内，字号增大或增加双语行时向上扩展。
 * 作者定位的字幕和位图仍使用原视频坐标。
 *
 * @param cues Media3 完整字幕 cue（保留位图、定位和样式）。
 * @param sizeLevel 字号档位（1 小 – 4 超大）。
 * @param weightLevel 粗细档位（0 细、1 标准、2 粗）。
 * @param offsetLevel 高度档位：0 居中，1/2 上移，3/4 下移。
 * @param controlsShown 控制条是否可见。
 * @param modifier 播放器显示区域。
 */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun SubtitleLayer(
    cues: List<Cue>,
    sizeLevel: Int,
    offsetLevel: Int,
    controlsShown: Boolean,
    videoAspectRatio: Float?,
    scaleMode: VideoScaleMode,
    modifier: Modifier = Modifier,
    weightLevel: Int = 1,
    primaryLanguage: String = "",
) {
    if (cues.isEmpty()) return
    // 字幕五档入字阶表：档位值唯一来源 NovumType.SubtitleSizes
    val fontSize = NovumType.subtitleSize(sizeLevel)
    val density = LocalDensity.current
    val fontPx = with(density) { fontSize.toPx() }
    val typeface = remember(weightLevel) {
        android.graphics.Typeface.create(
            if (weightLevel == 0) "sans-serif-light" else "sans-serif",
            if (weightLevel == 2) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL,
        )
    }
    val captionStyle = remember(typeface) {
        CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK, typeface)
    }
    // Normalize every text cue before splitting the rendering paths. ASS/WebVTT cues often carry
    // an explicit position even when they are two language rows, so normalizing only default
    // positioned cues still lets those rows share one baseline and draw over each other.
    // Bitmap cues and text cues at different positions remain independent (signs and PGS/DVB art
    // must keep their authored geometry).
    val normalizedCues = remember(cues) { normalizeSubtitleCues(cues) }
    val defaultCues = remember(normalizedCues) { normalizedCues.filter(::usesDefaultSubtitlePosition) }
    val positionedCues = remember(normalizedCues) { normalizedCues.filterNot(::usesDefaultSubtitlePosition) }
    BoxWithConstraints(modifier = modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val viewport = videoViewport(maxWidth.value, maxHeight.value, videoAspectRatio, scaleMode)
        val letterbox = viewport.bottomLetterboxHeight(maxHeight.value).dp
        val defaultLayerWidthPx = with(density) { minOf(maxWidth, viewport.width.dp).roundToPx() }
        val viewportWidthPx = with(density) { viewport.width.dp.roundToPx() }
        val screenHeightPx = with(density) { maxHeight.roundToPx() }
        val positionedDefaults = remember(defaultCues, defaultLayerWidthPx, screenHeightPx, letterbox,
            offsetLevel, controlsShown, fontPx, typeface, primaryLanguage) {
            positionDefaultSubtitleCues(
                cues = defaultCues,
                viewportWidthPx = defaultLayerWidthPx,
                screenHeightPx = screenHeightPx,
                fontPx = fontPx,
                typeface = typeface,
                letterboxPx = with(density) { letterbox.toPx() },
                offsetLevel = offsetLevel,
                controlsShown = controlsShown,
                density = density.density,
                primaryLanguage = primaryLanguage,
            )
        }
        if (defaultCues.isNotEmpty()) {
            NativeSubtitleView(positionedDefaults, captionStyle, fontPx, 0f,
                Modifier.requiredSize(minOf(maxWidth, viewport.width.dp), maxHeight), primaryLanguage)
        }
        if (positionedCues.isNotEmpty()) {
            // SSA gives ordinary dialogue an explicit line too. Translate those lines together
            // instead of clearing coordinates: distinct authored rows must not collapse again.
            val bottomDialogue = remember(positionedCues) { positionedCues.filter(::isBottomSubtitleDialogue) }
            val authored = remember(positionedCues) { positionedCues.filterNot(::isBottomSubtitleDialogue) }
            if (bottomDialogue.isNotEmpty()) {
                val dialogue = remember(bottomDialogue, viewportWidthPx, screenHeightPx, viewport.height,
                    letterbox, offsetLevel, controlsShown, fontPx, typeface, primaryLanguage, density.density) {
                    positionBottomSubtitleCues(
                        cues = bottomDialogue,
                        viewportWidthPx = viewportWidthPx,
                        screenHeightPx = screenHeightPx,
                        fontPx = fontPx,
                        typeface = typeface,
                        viewportHeightPx = with(density) { viewport.height.dp.toPx() },
                        letterboxPx = with(density) { letterbox.toPx() },
                        offsetLevel = offsetLevel,
                        controlsShown = controlsShown,
                        density = density.density,
                        primaryLanguage = primaryLanguage,
                    )
                }
                NativeSubtitleView(dialogue, captionStyle, fontPx, 0f,
                    Modifier.requiredSize(viewport.width.dp, viewport.height.dp), primaryLanguage)
            }
            if (authored.isNotEmpty()) {
                // Keep author-positioned signs, vertical captions and bitmap subtitles at their source coordinates.
                val idleBottom = subtitleIdleBottom(maxHeight, letterbox)
                val lift = animateDpAsState(
                    targetValue = subtitleLift(idleBottom, offsetLevel, controlsShown),
                    animationSpec = tween(SUBTITLE_SHIFT_MS),
                    label = "subtitleLift",
                )
                val shiftedCues = shiftPositionedSubtitleCues(authored,
                    lift.value.value / viewport.height.coerceAtLeast(1f),
                    lineHeightFraction = fontPx * 1.5f / (viewport.height * density.density).coerceAtLeast(1f))
                NativeSubtitleView(shiftedCues, captionStyle, fontPx, 0f,
                    Modifier.requiredSize(viewport.width.dp, viewport.height.dp), primaryLanguage)
            }
        }
    }
}

internal fun usesDefaultSubtitlePosition(cue: Cue): Boolean = cue.bitmap == null &&
    cue.line == Cue.DIMEN_UNSET && cue.verticalType != Cue.VERTICAL_TYPE_LR && cue.verticalType != Cue.VERTICAL_TYPE_RL

/**
 * When only X is given, Media3 measures at full width then wraps again at the right edge,
 * retaining the old Y coordinate. Give the first pass the available width so extra lines grow up.
 * Leave authored widths, vertical positions, and bitmaps alone.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun fitUnboundedSubtitle(cue: Cue): Cue {
    if (cue.position !in 0f..1f || cue.size != Cue.DIMEN_UNSET || !usesDefaultSubtitlePosition(cue)) return cue
    val available = when (cue.positionAnchor) {
        Cue.ANCHOR_TYPE_END -> return cue
        Cue.ANCHOR_TYPE_MIDDLE -> (1f - cue.position) * 2f
        else -> 1f - cue.position
    }
    return if (available > 0f && available < 1f) cue.buildUpon().setSize(available).build() else cue
}

/**
 * Media3 keeps independently emitted cues at the same baseline when their authored placement is
 * equal. Bilingual files commonly emit one cue for each language, including ASS/SRT/WebVTT
 * external tracks with explicit placement, so two cues can draw both lines on top of each other.
 * Merge only text cues that share the same placement; differently positioned dialogue, signs,
 * bitmap subtitles, and other authored geometry are kept intact.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun normalizeDefaultSubtitleCues(cues: List<Cue>): List<Cue> {
    return normalizeSubtitleCues(cues)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun normalizeSubtitleCues(cues: List<Cue>): List<Cue> {
    if (cues.size <= 1) return cues
    val normalized = ArrayList<Cue>(cues.size)
    val consumed = BooleanArray(cues.size)
    for (index in cues.indices) {
        if (consumed[index]) continue
        val cue = cues[index]
        if (!isMergeableTextCue(cue)) {
            normalized += cue
            consumed[index] = true
            continue
        }
        val group = cues.indices
            .filter { candidate ->
                !consumed[candidate] && isMergeableTextCue(cues[candidate]) &&
                    sameSubtitlePlacement(cue, cues[candidate])
            }
            .map { candidate ->
                consumed[candidate] = true
                cues[candidate]
            }
        if (group.size == 1) {
            normalized += group.single()
        } else {
            normalized += mergeSubtitleCueGroup(group)
        }
    }
    return normalized
}

private fun isMergeableTextCue(cue: Cue): Boolean = cue.bitmap == null && !cue.text.isNullOrBlank()

private fun sameSubtitlePlacement(first: Cue, second: Cue): Boolean =
    first.lineType == second.lineType &&
        first.lineAnchor == second.lineAnchor &&
        first.positionAnchor == second.positionAnchor &&
        first.verticalType == second.verticalType &&
        sameCueDimension(first.line, second.line) &&
        sameCueDimension(first.position, second.position)

private fun sameCueDimension(first: Float, second: Float): Boolean =
    (first == Cue.DIMEN_UNSET && second == Cue.DIMEN_UNSET) ||
        (first != Cue.DIMEN_UNSET && second != Cue.DIMEN_UNSET && abs(first - second) <= 0.01f)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun mergeSubtitleCueGroup(textCues: List<Cue>): Cue {
    val merged = SpannableStringBuilder()
    textCues.forEachIndexed { index, cue ->
        if (index > 0) merged.append('\n')
        merged.append(cue.text)
    }
    return textCues.first().buildUpon().setText(merged).build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun NativeSubtitleView(cues: List<Cue>, style: CaptionStyleCompat, fontPx: Float, bottomFraction: Float, modifier: Modifier, primaryLanguage: String) {
    AndroidView(
        factory = { context -> SubtitleView(context).apply {
            isFocusable = false
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(true)
        } },
        update = { view -> configureSubtitleView(view, cues, style, fontPx, bottomFraction, primaryLanguage) },
        modifier = modifier,
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun configureSubtitleView(view: SubtitleView, cues: List<Cue>, style: CaptionStyleCompat, fontPx: Float, bottomFraction: Float, primaryLanguage: String = "") {
    view.setStyle(style)
    view.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fontPx)
    view.setBottomPaddingFraction(bottomFraction)
    // Keep embedded spans enabled: our secondary-language size is itself a RelativeSizeSpan.
    view.setCues(cues.map { withUserSubtitleStyle(fitUnboundedSubtitle(it), primaryLanguage) })
}

/**
 * 缓冲指示：36dp 圆弧，低透明度，200ms 淡入淡出。
 *
 * 刻意做得小且暗：电视上大号转圈会把注意力从画面上拽走。
 *
 * @param visible 是否显示。
 */
@Composable
internal fun BufferingIndicator(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BUFFERING_FADE_MS)),
        exit = fadeOut(tween(BUFFERING_FADE_MS)),
        modifier = modifier,
    ) {
        Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        ) {
            val transition = rememberInfiniteTransition(label = "buffering")
            val angle = transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = BUFFERING_SPIN_MS, easing = LinearEasing),
                ),
                label = "bufferingAngle",
            )
            val description = stringResource(R.string.player_buffering)
            Canvas(
                modifier = Modifier
                    .size(36.dp)
                    .graphicsLayer { rotationZ = angle.value }
                    .semantics { contentDescription = description },
            ) {
                val stroke = 3.dp.toPx()
                val inset = stroke / 2f + 1.dp.toPx()
                drawArc(
                    color = NovumPalette.Paper.copy(alpha = BUFFERING_ALPHA),
                    startAngle = 0f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2, size.height - inset * 2),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/**
 * 播放提示条：展示线路重试和本地解码恢复等状态。
 *
 * @param notice 提示文本，null 时不显示。
 */
@Composable
internal fun NoticeBanner(notice: String?, modifier: Modifier = Modifier) {
    // 淡出过程中 notice 已经是 null，保留最后一次文案，否则会闪一个空壳
    var display by remember { mutableStateOf("") }
    LaunchedEffect(notice) {
        if (notice != null) display = notice
    }
    AnimatedVisibility(
        visible = notice != null,
        enter = fadeIn(tween(NOTICE_FADE_MS)),
        exit = fadeOut(tween(NOTICE_FADE_MS)),
        modifier = modifier,
    ) {
        Text(
            text = display,
            style = NovumType.Caption,
            color = NovumPalette.Paper,
            modifier = Modifier
                .padding(top = 96.dp)
                .background(
                    color = NovumPalette.PanelOverlay,
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

/** 字幕跟随控制条上移的时长。 */
private const val SUBTITLE_SHIFT_MS = 200

/** 缓冲动画淡入淡出时长。 */
private const val BUFFERING_FADE_MS = 200

/** 缓冲圆弧转速（一圈）。 */
private const val BUFFERING_SPIN_MS = 900

/** 缓冲圆弧透明度。 */
private const val BUFFERING_ALPHA = 0.55f

/** 兜底提示淡入淡出时长。 */
private const val NOTICE_FADE_MS = 180

/** 兜底提示停留时间。 */
internal const val NOTICE_DURATION_MS = 6_000L
