package com.novum.tv.ui.screen.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.ui.component.NovumSwitchRow
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

internal enum class PlayerOsdMenuPage {
    Subtitles, Audio, Danmaku, Versions, More, Episodes, Speed, Scale, SeekBack, SeekForward,
    SubtitleSettings, AudioSettings, DanmakuSettings, Advanced, Playback, Overview, WatchParty,
    EpisodeVersions, VersionDetails,
}

internal data class PlayerOsdMenuState(
    val anchor: ControlItem,
    val page: PlayerOsdMenuPage,
    val parent: PlayerOsdMenuState? = null,
    val restoreIndex: Int? = null,
    val episodeChoice: EpisodeVersionChoice? = null,
    val versionId: String? = null,
    val restoreKey: String? = null,
    /** Incremented whenever Back returns to this page so its focus target is retried. */
    val focusEpoch: Int = 0,
) {
    fun push(child: PlayerOsdMenuPage, index: Int, key: String? = null) = copy(
        page = child, parent = copy(restoreIndex = index, restoreKey = key), restoreIndex = null, restoreKey = null,
    )
}

/** Return to the invoking page and force its saved focus target to be requested again. */
internal fun PlayerOsdMenuState.parentForBack(): PlayerOsdMenuState? =
    parent?.let { it.copy(focusEpoch = it.focusEpoch + 1) }

internal data class PlayerOsdMenuOption(
    val label: String,
    val value: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val opensPage: Boolean = false,
    val checked: Boolean? = null,
    val onDetails: (() -> Unit)? = null,
    val key: String = label,
    val onClick: () -> Unit,
)

internal data class PlayerOsdMenuContent(
    val page: PlayerOsdMenuPage,
    val title: String,
    val options: List<PlayerOsdMenuOption> = emptyList(),
    val restoreIndex: Int? = null,
    val restoreKey: String? = null,
    val focusEpoch: Int = 0,
    val settings: (@Composable (FocusRequester) -> Unit)? = null,
)

internal fun initialOsdOption(rows: List<PlayerOsdMenuOption>, restoreKey: String?, restoreIndex: Int?): Int =
    rows.indexOfFirst { it.enabled && it.key == restoreKey }.takeIf { it >= 0 }
        ?: restoreIndex?.takeIf { restoreKey == null && rows.getOrNull(it)?.enabled == true }
        ?: rows.indexOfFirst { it.enabled && it.selected }.takeIf { it >= 0 }
        ?: rows.indexOfFirst { it.enabled }.coerceAtLeast(0)

/** 轨道序号只用于向 Media3 提交选择。浏览时优先跟随格式，避免新轨道插入后焦点指向另一行。 */
internal fun osdTrackKeys(tracks: List<TrackOption>): List<String> {
    val occurrences = mutableMapOf<String, Int>()
    return tracks.map { track ->
        if (track.id == TEXT_OFF_ID) return@map TEXT_OFF_ID
        // 不同轨道可能复用同一个格式 ID。只有格式和描述完全相同的行才按组内出现顺序区分。
        val formatId = track.formatId.orEmpty().trim()
        val title = track.rawLabel.ifBlank { track.label }
        val identity = "${track.language}:${track.channels}:${track.sampleMimeType}:${formatId.length}:$formatId:$title"
        val ordinal = occurrences[identity] ?: 0
        occurrences[identity] = ordinal + 1
        "track:$ordinal:$identity"
    }
}

private data class OsdViewport(val firstKey: String, val offset: Int, val distanceToTarget: Int)

/** 以工具按钮为锚点，子列表共用同一窗口。 */
@Composable
internal fun PlayerOsdAnchoredMenu(
    content: PlayerOsdMenuContent,
    anchorTop: Dp,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val hasOptions = content.options.any { it.enabled }
    val rows = if (content.settings != null || hasOptions) content.options else {
        content.options + PlayerOsdMenuOption(stringResource(R.string.info_dialog_close), onClick = onBack)
    }
    val trackLayout = when (content.page) {
        PlayerOsdMenuPage.Audio, PlayerOsdMenuPage.Subtitles -> rows.map { it.key to it.enabled }
        else -> null
    }
    Popup(
        popupPositionProvider = remember(density) { AboveAnchorPopupPositionProvider(density) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        // 菜单换页会短暂移除聚焦行。由同一个弹窗接收系统返回和遥控器完整按键，
        // 不依赖下一行已获焦。点按窗外仍走 onDismiss，直接关闭整组菜单。
        BackHandler(onBack = onBack)
        val viewports = remember { mutableMapOf<PlayerOsdMenuPage, OsdViewport>() }
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val reveal = animateFloatAsState(if (entered) 1f else 0f, tween(150), label = "osdMenuReveal")
        Column(
            modifier = Modifier
                .widthIn(min = 280.dp, max = 340.dp)
                .heightIn(max = (anchorTop - 32.dp).coerceIn(180.dp, 400.dp))
                .graphicsLayer {
                    alpha = reveal.value
                    translationY = (1f - reveal.value) * 12.dp.toPx()
                }
                .novumGlassPanel()
                .padding(vertical = 8.dp)
                // 兼容直接发给 Compose 的按键。先让开关处理左右键，再处理普通选项的左键。
                .onKeyEvent { event ->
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
            if (content.settings == null && content.options.isEmpty()) {
                Text(
                    text = stringResource(R.string.player_osd_no_tracks),
                    style = NovumType.Body,
                    color = NovumPalette.PaperMuted,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                )
            }
            // 换线可能在两份非空轨道列表间直接切换。仅在行或可用性变化时重定位，
            // 勾选状态更新不打断浏览。列表短暂清空时让“关闭”独立持有焦点。
            var browsingKey by remember(content.page, content.focusEpoch, hasOptions) { mutableStateOf<String?>(null) }
            key(content.page, content.focusEpoch, hasOptions, trackLayout) {
                val entryKey = if (trackLayout != null) remember { browsingKey ?: content.restoreKey } else content.restoreKey
                val initial = initialOsdOption(rows, entryKey, content.restoreIndex)
                val initialFocus = remember { FocusRequester() }
                // 同时校验首行和入口。中间插入或删除了选项时优先保证入口可见。
                val saved = remember {
                    viewports[content.page]?.takeIf {
                        rows.getOrNull(initial)?.key == content.restoreKey &&
                            rows.getOrNull(initial - it.distanceToTarget)?.key == it.firstKey
                    }
                }
                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = initial - (saved?.distanceToTarget ?: 0),
                    initialFirstVisibleItemScrollOffset = saved?.offset ?: 0,
                )
                fun openChild(index: Int, open: () -> Unit) {
                    val first = listState.firstVisibleItemIndex
                    val firstKey = rows.getOrNull(first)?.key
                    if (firstKey != null && listState.layoutInfo.visibleItemsInfo.any { it.index == index }) {
                        viewports[content.page] = OsdViewport(firstKey, listState.firstVisibleItemScrollOffset, index - first)
                    } else {
                        viewports.remove(content.page)
                    }
                    open()
                }
                // A popup can survive the child-page transition while Android is
                // handing its window focus back. Retrying with an epoch makes the
                // restored parent row focusable before the next Back press arrives.
                NovumInitialFocus(initialFocus, key = content.focusEpoch)
                NovumFocusScrollScope(focusMargin = 6.dp, deadZone = 0.dp) {
                    val viewport = Modifier.weight(1f, fill = false).testTag("player-osd-list")
                    if (content.settings != null) {
                        Box(viewport) { content.settings.invoke(initialFocus) }
                        return@NovumFocusScrollScope
                    }
                    var focusedKey by remember { mutableStateOf(rows.getOrNull(initial)?.key) }
                    LazyColumn(
                        state = listState,
                        modifier = viewport,
                        contentPadding = PaddingValues(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(rows, key = { _, option -> option.key }) { index, option ->
                            val requester = initialFocus.takeIf { index == initial }
                            if (option.checked != null) {
                                NovumSwitchRow(
                                    text = option.label,
                                    checked = option.checked,
                                    onCheckedChange = { option.onClick() },
                                    enabled = option.enabled,
                                    focusRequester = requester,
                                    consumeAtBoundary = true,
                                )
                            } else {
                                NovumOptionRow(
                                    text = option.label,
                                    selected = option.selected,
                                    value = option.value ?: if (option.opensPage) "›" else null,
                                    enabled = option.enabled,
                                    focusRequester = requester,
                                    onFocused = { focused ->
                                        if (focused && trackLayout != null) browsingKey = option.key
                                        if (focused && option.onDetails != null) focusedKey = option.key
                                    },
                                    textMaxLines = 2,
                                    onClick = {
                                        if (option.opensPage) openChild(index, option.onClick) else option.onClick()
                                    },
                                    modifier = Modifier.onPreviewKeyEvent { event ->
                                        if (event.key != Key.DirectionRight) return@onPreviewKeyEvent false
                                        val open = option.onDetails ?: option.onClick.takeIf { option.opensPage }
                                            ?: return@onPreviewKeyEvent false
                                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                            openChild(index, open)
                                        }
                                        true
                                    },
                                )
                            }
                        }
                    }
                    val focusedIndex = rows.indexOfFirst { it.enabled && it.key == focusedKey }
                    rows.getOrNull(focusedIndex)?.onDetails?.let { showDetails ->
                        NovumOptionRow(
                            text = stringResource(R.string.version_details_action),
                            selected = false,
                            onClick = { openChild(focusedIndex, showDetails) },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 复用高级设置控件。只读页由整个正文接收方向键，调节页由各控件接收。 */
@Composable
internal fun PlayerOsdSettingsList(
    readingFocus: FocusRequester? = null,
    content: @Composable () -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val readKeys = if (readingFocus == null) Modifier else Modifier
        .focusRequester(readingFocus)
        .onPreviewKeyEvent { event ->
            val direction = when (event.key) {
                Key.DirectionDown -> 1
                Key.DirectionUp -> -1
                else -> return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) {
                scope.launch { scroll.animateScrollBy(direction * scroll.viewportSize * .8f, tween(160)) }
            }
            true
        }
        .focusable()
    Column(
        modifier = Modifier.fillMaxWidth().then(readKeys).verticalScroll(scroll).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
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
