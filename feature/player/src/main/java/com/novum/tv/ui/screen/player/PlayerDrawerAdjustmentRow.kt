package com.novum.tv.ui.screen.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.ui.component.NovumButton
import kotlin.math.max
import kotlin.math.min

/** Narrow playback panel: the label keeps its own width; the value sits above its adjustment bar. */
@Composable
internal fun PlayerDrawerAdjustmentRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onStep: ((Int) -> Unit)? = null,
    fraction: Float? = null,
    stepCount: Int = 0,
    centerFraction: Float? = null,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true,
) {
    val normalized = fraction?.let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    ) {
        // A 600dp viewport (maximum UI scale) has only 252dp for the panel.
        // Reserve enough width for a readable label before putting its control beside it.
        val stacked = maxWidth < 132.dp + 108.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val labelContent: @Composable (Modifier) -> Unit = { labelModifier ->
            Text(
                label,
                style = NovumType.Body,
                color = if (enabled) NovumPalette.Paper else NovumPalette.PaperFaint,
                modifier = labelModifier,
                maxLines = Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val controlContent: @Composable () -> Unit = {
            NovumButton(
                onClick = onClick,
                enabled = enabled,
                modifier = Modifier
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .focusProperties { canFocus = enabled }
                    .onFocusChanged { onFocused?.invoke(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        if (!enabled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft -> { onStep?.invoke(-1); true }
                            Key.DirectionRight -> { onStep?.invoke(1); true }
                            else -> false
                        }
                    }
                    .semantics(mergeDescendants = true) {
                        contentDescription = label
                        stateDescription = value
                        normalized?.let {
                            progressBarRangeInfo = ProgressBarRangeInfo(it, 0f..1f, (stepCount - 2).coerceAtLeast(0))
                        }
                    },
                idle = NovumPalette.GlassVideo,
                outlined = false,
                shape = NovumShapes.Card,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            ) {
                Column(
                    modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                ) {
                    Text(value, style = NovumType.Caption, maxLines = 1)
                    if (normalized != null) {
                        val foreground = LocalContentColor.current
                        val activeTick = if (foreground.luminance() < .5f) NovumPalette.Paper else NovumPalette.Ink
                        Canvas(Modifier.size(width = 96.dp, height = 12.dp)) {
                            val start = 4.dp.toPx()
                            val end = max(start, size.width - start)
                            val anchor = centerFraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                            fun xAt(value: Float) = start + (end - start) * value
                            val y = size.height / 2f
                            drawLine(foreground.copy(alpha = .24f), Offset(start, y), Offset(end, y), 4.dp.toPx(), StrokeCap.Round)
                            drawLine(foreground, Offset(xAt(anchor), y), Offset(xAt(normalized), y), 4.dp.toPx(), StrokeCap.Round)
                            if (stepCount in 2..10) repeat(stepCount) { index ->
                                val tick = index.toFloat() / (stepCount - 1)
                                val active = tick in min(anchor, normalized)..max(anchor, normalized)
                                drawCircle(if (active) activeTick else foreground.copy(alpha = .4f), 1.dp.toPx(), Offset(xAt(tick), y))
                            }
                            centerFraction?.let {
                                drawLine(foreground.copy(alpha = .6f), Offset(xAt(anchor), 0f), Offset(xAt(anchor), size.height), 1.dp.toPx())
                            }
                            drawCircle(foreground, 4.dp.toPx(), Offset(xAt(normalized), y))
                        }
                    }
                }
            }
        }
        if (stacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                labelContent(Modifier.fillMaxWidth())
                Column(Modifier.align(Alignment.End)) { controlContent() }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                labelContent(Modifier.weight(1f))
                controlContent()
            }
        }
    }
}
