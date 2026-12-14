package com.novum.tv.ui.screen.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

internal enum class PlayerOsdMenuPage {
    Subtitles, Audio, Danmaku, Versions, More, Episodes, Speed, Scale, SeekBack, SeekForward,
}

internal data class PlayerOsdMenuState(
    val anchor: ControlItem,
    val page: PlayerOsdMenuPage,
    val parent: PlayerOsdMenuState? = null,
    val restoreIndex: Int? = null,
) {
    fun push(child: PlayerOsdMenuPage, index: Int) = copy(page = child, parent = copy(restoreIndex = index), restoreIndex = null)
}

internal data class PlayerOsdMenuOption(
    val label: String,
    val value: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val opensPage: Boolean = false,
    val onClick: () -> Unit,
)

internal data class PlayerOsdMenuContent(
    val page: PlayerOsdMenuPage,
    val title: String,
    val options: List<PlayerOsdMenuOption>,
    val restoreIndex: Int? = null,
)

/** 以工具按钮为锚点，子列表共用同一窗口。 */
@Composable
internal fun PlayerOsdAnchoredMenu(
    content: PlayerOsdMenuContent,
    anchorTop: Dp,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val rows = if (content.options.any { it.enabled }) content.options else {
        content.options + PlayerOsdMenuOption(stringResource(R.string.info_dialog_close), onClick = onBack)
    }
    val initial = content.restoreIndex?.takeIf { rows.getOrNull(it)?.enabled == true }
        ?: rows.indexOfFirst { it.enabled && it.selected }.takeIf { it >= 0 }
        ?: rows.indexOfFirst { it.enabled }
    Popup(
        popupPositionProvider = remember(density) { AboveAnchorPopupPositionProvider(density) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, dismissOnBackPress = false, dismissOnClickOutside = true),
    ) {
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val reveal = animateFloatAsState(if (entered) 1f else 0f, tween(150), label = "osdMenuReveal")
        Column(
            modifier = Modifier
                .widthIn(min = 280.dp, max = 340.dp)
                .heightIn(max = (anchorTop - 32.dp).coerceIn(110.dp, 360.dp))
                .graphicsLayer {
                    alpha = reveal.value
                    translationY = (1f - reveal.value) * 12.dp.toPx()
                }
                .novumGlassPanel()
                .padding(vertical = 8.dp)
                .onPreviewKeyEvent { event ->
                    when (event.key) {
                        Key.Back, Key.Escape, Key.DirectionLeft -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onBack()
                            true
                        }
                        else -> false
                    }
                },
        ) {
            Text(
                text = content.title,
                style = NovumType.Section,
                color = NovumPalette.Paper,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                maxLines = 1,
            )
            if (content.options.isEmpty()) {
                Text(
                    text = stringResource(R.string.player_osd_no_tracks),
                    style = NovumType.Body,
                    color = NovumPalette.PaperMuted,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                )
            }
            key(content.page, initial) {
                val initialFocus = remember { FocusRequester() }
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = initial)
                NovumInitialFocus(initialFocus)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(rows) { index, option ->
                        NovumOptionRow(
                            text = option.label,
                            selected = option.selected,
                            value = option.value ?: if (option.opensPage) "›" else null,
                            enabled = option.enabled,
                            focusRequester = initialFocus.takeIf { index == initial },
                            textMaxLines = 2,
                            onClick = option.onClick,
                            modifier = Modifier.padding(horizontal = 8.dp).onPreviewKeyEvent { event ->
                                if (event.key != Key.DirectionRight || !option.opensPage) return@onPreviewKeyEvent false
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) option.onClick()
                                true
                            },
                        )
                    }
                }
            }
        }
    }
}

internal class AboveAnchorPopupPositionProvider(
    private val density: androidx.compose.ui.unit.Density,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val edge = with(density) { 24.dp.roundToPx() }
        val gap = with(density) { 8.dp.roundToPx() }
        val centeredX = anchorBounds.center.x - popupContentSize.width / 2
        val maxX = (windowSize.width - popupContentSize.width - edge).coerceAtLeast(edge)
        val x = centeredX.coerceIn(edge, maxX)
        val y = (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(edge)
        return IntOffset(x, y)
    }
}
