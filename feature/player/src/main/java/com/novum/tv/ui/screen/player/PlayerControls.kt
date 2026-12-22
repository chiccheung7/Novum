package com.novum.tv.ui.screen.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.feature.player.R as PlayerR
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumIconButton
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * 控制层（三层结构中的最上层）。
 *
 * 关键约定：**这个组合永远存在，只改 alpha，不销毁节点**。
 * 用 `if (visible)` 条件组合的话，每次显隐都会重建整棵子树
 * 遥控器上表现为「刚呼出控制条时第一下按键丢失」——因为焦点节点还没挂上。
 *
 * 背景渐变遮罩单独一层（见 [PlayerStage]），这里只管内容。
 *
 * 标题位优先显示 ClearLogo，没有时回落到文本标题。
 *
 * @param title 作品标题（无 ClearLogo 时的文本回落）。
 * @param logoUrl 左上角 ClearLogo；null 时渲染 [title] 文本。
 * @param isPlaying 是否正在播放。
 * @param interactive 是否可聚焦普通控制项（控制条隐藏或弹层打开时为 false）；播放与快退/快进保留操作入口。
 * @param focusedItem 当前焦点项。
 * @param seekForwardStepSeconds 快进单次步长。
 * @param seekBackStepSeconds 快退单次步长。
 * @param alpha 控制层透明度，绘制期读取。
 * @param position 播放位置（State，避免外层重组）。
 * @param duration 总时长。
 * @param buffered 已缓冲位置。
 * @param scrubTarget 未落地的 seek 目标。
 * @param requesters 各控件的焦点索取器。
 * @param progressRequester 进度条的焦点索取器。
 * @param onFocusedItemChange 焦点项变化回调。
 * @param onActivate 激活某个控件。
 */
@Composable
internal fun PlayerControlOverlay(
    title: String,
    /** 左上角 ClearLogo（标题位换透明底标题图）；null 回落文本标题。 */
    logoUrl: String?,
    episodeTitle: String? = null,
    isPlaying: Boolean,
    interactive: Boolean,
    focusedItem: ControlItem,
    seekForwardStepSeconds: Int,
    seekBackStepSeconds: Int,
    alpha: State<Float>,
    position: State<Long>,
    duration: State<Long>,
    buffered: State<Long>,
    scrubTarget: Long?,
    requesters: Map<ControlItem, FocusRequester>,
    progressRequester: FocusRequester,
    onFocusedItemChange: (ControlItem) -> Unit,
    onActivate: (ControlItem) -> Unit,
    playbackInfo: List<String> = emptyList(),
    videoBadge: VideoBadge? = null,
    atmosTrack: Boolean = false,
    networkSpeedText: () -> String? = { null },
    canSkipPrevious: Boolean = false,
    canSkipNext: Boolean = false,
    menuAnchor: ControlItem? = null,
    menuContent: PlayerOsdMenuContent? = null,
    onMenuBack: () -> Unit = {},
    onMenuDismiss: () -> Unit = {},
    allowHiddenTransport: Boolean = true,
) {
    // A configured ClearLogo owns the title slot while it is loading. Drawing a
    // text fallback underneath the image makes the two titles overlap during
    // NovumImage's fade-in. Only fall back after a failed request (or when no
    // logo URL was provided).
    var logoFailed by remember(logoUrl) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 绘制期读动画值：显隐逐帧只重绘，不重组整棵控制条
            .graphicsLayer { this.alpha = alpha.value },
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(horizontal = NovumDimens.SafeHorizontal, vertical = NovumDimens.SafeVertical),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            PlayerMediaTitle(
                title = title,
                logoUrl = logoUrl,
                episodeTitle = episodeTitle,
                logoFailed = logoFailed,
                modifier = Modifier.weight(1f, fill = false).widthIn(max = 500.dp),
            ) { logoFailed = true }
            NetworkSpeedLabel(networkSpeedText)
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(
                    start = NovumDimens.SafeHorizontal,
                    end = NovumDimens.SafeHorizontal,
                    bottom = NovumDimens.SafeVertical,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PlaybackFormatRow(playbackInfo, videoBadge, atmosTrack, Modifier.weight(1f).padding(end = 16.dp))
                ToolRow(
                    interactive = interactive,
                    menuAnchor = menuAnchor,
                    menuContent = menuContent,
                    requesters = requesters,
                    onFocusedItemChange = onFocusedItemChange,
                    onActivate = onActivate,
                    onMenuBack = onMenuBack,
                    onMenuDismiss = onMenuDismiss,
                    progressRequester = progressRequester,
                )
            }
            Spacer(Modifier.height(4.dp))
            PlayerProgressBar(
                position = position,
                duration = duration,
                buffered = buffered,
                scrubTarget = scrubTarget,
                interactive = interactive,
                focused = focusedItem == ControlItem.Progress,
                requester = progressRequester,
                onFocusChanged = { focused ->
                    if (focused) onFocusedItemChange(ControlItem.Progress)
                },
                upRequester = requesters.getValue(ControlItem.More),
                downRequester = requesters.getValue(ControlItem.PlayPause),
            )
            Spacer(Modifier.height(4.dp))
            TransportRow(
                allowHiddenTransport = allowHiddenTransport,
                isPlaying = isPlaying,
                interactive = interactive,
                canSkipPrevious = canSkipPrevious,
                canSkipNext = canSkipNext,
                requesters = requesters,
                progressRequester = progressRequester,
                onFocusedItemChange = onFocusedItemChange,
                onActivate = onActivate,
                seekForwardStepSeconds = seekForwardStepSeconds,
                seekBackStepSeconds = seekBackStepSeconds,
            )
        }
    }
}

@Composable
internal fun PlaybackFormatRow(info: List<String>, badge: VideoBadge?, atmos: Boolean, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        info.forEach { field ->
            Text(field, style = NovumType.Caption, color = NovumPalette.PaperMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (badge != null || atmos) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (badge) {
                    VideoBadge.DolbyVision -> FormatLogo(PlayerR.drawable.dolby_vision, "Dolby Vision")
                    VideoBadge.Hdr10Plus -> FormatLogo(PlayerR.drawable.hdr10_plus, "HDR10+")
                    VideoBadge.Hdr10 -> FormatLogo(PlayerR.drawable.hdr10, "HDR10")
                    VideoBadge.Hlg -> Text("HLG",
                        style = NovumType.Label, color = NovumPalette.Paper, maxLines = 1)
                    null -> Unit
                }
                if (atmos) FormatLogo(PlayerR.drawable.dolby_atmos, "Dolby Atmos")
            }
        }
    }
}

@Composable
private fun FormatLogo(@androidx.annotation.DrawableRes asset: Int, description: String) {
    Image(
        painter = painterResource(asset), contentDescription = description,
        modifier = Modifier.height(14.dp), contentScale = ContentScale.Fit,
        colorFilter = ColorFilter.tint(NovumPalette.Paper),
    )
}

@Composable
private fun PlayerMediaTitle(
    title: String,
    logoUrl: String?,
    episodeTitle: String?,
    logoFailed: Boolean,
    modifier: Modifier = Modifier,
    onLogoFailed: () -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!logoUrl.isNullOrBlank() && !logoFailed) {
            Box(modifier = Modifier.height(PLAYER_LOGO_HEIGHT).fillMaxWidth()) {
                NovumImage(
                    url = logoUrl,
                    contentDescription = title.ifBlank { null },
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier.fillMaxSize(),
                    onLoadState = { if (!it) onLogoFailed() },
                )
            }
        } else {
            PlayerTextTitle(title)
        }
        episodeTitle?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                style = NovumType.Caption,
                color = NovumPalette.PaperMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlayerTextTitle(title: String) {
    Text(text = title.ifBlank { stringResource(R.string.player_unknown_title) },
        style = NovumType.Section.copy(fontFamily = FontFamily.Default), color = NovumPalette.Paper,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** 网速采样仅刷新右上角的读数。 */
@Composable
private fun NetworkSpeedLabel(readSpeed: () -> String?) {
    val speed = readSpeed() ?: return
    Text(
        text = speed,
        style = NovumType.Caption,
        // Keep the passive readout on the same neutral control surface as the
        // idle playback buttons. The old deep glass fill made this pill look
        // like a separate diagnostic panel in the upper corner.
        color = NovumPalette.controlContent(focused = false, pressed = false),
        maxLines = 1,
        modifier = Modifier.padding(start = 16.dp)
            .background(
                NovumPalette.controlBackground(focused = false, pressed = false, selected = false),
                NovumShapes.Pill,
            )
            .padding(horizontal = 12.dp, vertical = 5.dp),
    )
}

private data class OsdTool(val item: ControlItem, val icon: ImageVector, val labelRes: Int)

private val osdTools = listOf(
    OsdTool(ControlItem.Subtitle, NovumIcons.Subtitle, R.string.player_drawer_subtitle),
    OsdTool(ControlItem.Audio, NovumIcons.Audio, R.string.player_drawer_audio),
    OsdTool(ControlItem.Danmaku, NovumIcons.Comments, R.string.player_drawer_danmaku),
    OsdTool(ControlItem.Version, NovumIcons.Versions, R.string.player_drawer_versions),
    OsdTool(ControlItem.More, NovumIcons.More, R.string.player_control_more),
)

/** 进度条右上方的快速入口，列表从各自图标向上展开。 */
@Composable
private fun ToolRow(
    interactive: Boolean,
    menuAnchor: ControlItem?,
    menuContent: PlayerOsdMenuContent?,
    requesters: Map<ControlItem, FocusRequester>,
    onFocusedItemChange: (ControlItem) -> Unit,
    onActivate: (ControlItem) -> Unit,
    onMenuBack: () -> Unit,
    onMenuDismiss: () -> Unit,
    progressRequester: FocusRequester,
) {
    val density = LocalDensity.current
    var anchorTop by remember { mutableStateOf(0.dp) }
    Row(
        modifier = Modifier.onGloballyPositioned { coordinates ->
            anchorTop = with(density) { coordinates.positionInWindow().y.toDp() }
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        osdTools.forEachIndexed { index, tool ->
            Box(Modifier.onPreviewKeyEvent { event ->
                if (!interactive || event.key != Key.DirectionUp) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onActivate(tool.item)
                true
            }) {
                PlayerControlIconButton(
                    icon = tool.icon,
                    selected = menuAnchor == tool.item && menuContent != null,
                    label = stringResource(tool.labelRes),
                    interactive = interactive,
                    allowWhenHidden = false,
                    requester = requesters.getValue(tool.item),
                    onFocused = { onFocusedItemChange(tool.item) },
                    onActivate = { onActivate(tool.item) },
                    focusLeft = osdTools.getOrNull(index - 1)?.let { requesters.getValue(it.item) } ?: FocusRequester.Cancel,
                    focusRight = osdTools.getOrNull(index + 1)?.let { requesters.getValue(it.item) } ?: FocusRequester.Cancel,
                    focusDown = progressRequester,
                )
                if (menuAnchor == tool.item && menuContent != null) {
                    PlayerOsdAnchoredMenu(
                        content = menuContent,
                        anchorTop = anchorTop,
                        onBack = onMenuBack,
                        onDismiss = onMenuDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransportRow(
    allowHiddenTransport: Boolean,
    isPlaying: Boolean,
    interactive: Boolean,
    canSkipPrevious: Boolean,
    canSkipNext: Boolean,
    requesters: Map<ControlItem, FocusRequester>,
    progressRequester: FocusRequester,
    onFocusedItemChange: (ControlItem) -> Unit,
    onActivate: (ControlItem) -> Unit,
    seekForwardStepSeconds: Int,
    seekBackStepSeconds: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerControlIconButton(
            icon = NovumIcons.SkipPrev,
            label = stringResource(R.string.player_control_previous),
            interactive = interactive && canSkipPrevious,
            allowWhenHidden = false,
            requester = requesters.getValue(ControlItem.PreviousEpisode),
            onFocused = { onFocusedItemChange(ControlItem.PreviousEpisode) },
            onActivate = { onActivate(ControlItem.PreviousEpisode) },
            focusRight = requesters.getValue(ControlItem.SeekBack),
            focusUp = progressRequester,
        )
        SeekButton(
            allowWhenHidden = allowHiddenTransport,
            icon = NovumIcons.Rewind,
            label = stringResource(R.string.player_control_rewind, seekBackStepSeconds),
            seconds = seekBackStepSeconds,
            interactive = interactive,
            requester = requesters.getValue(ControlItem.SeekBack),
            onFocused = { onFocusedItemChange(ControlItem.SeekBack) },
            onActivate = { onActivate(ControlItem.SeekBack) },
            focusLeft = if (canSkipPrevious) requesters.getValue(ControlItem.PreviousEpisode) else FocusRequester.Cancel,
            focusRight = requesters.getValue(ControlItem.PlayPause),
            focusUp = progressRequester,
        )
        PlayPauseButton(
            isPlaying = isPlaying,
            interactive = interactive,
            allowWhenHidden = allowHiddenTransport,
            requester = requesters.getValue(ControlItem.PlayPause),
            onFocused = { onFocusedItemChange(ControlItem.PlayPause) },
            onActivate = { onActivate(ControlItem.PlayPause) },
            focusLeft = requesters.getValue(ControlItem.SeekBack),
            focusRight = requesters.getValue(ControlItem.SeekFwd),
            focusUp = progressRequester,
        )
        SeekButton(
            allowWhenHidden = allowHiddenTransport,
            icon = NovumIcons.FastForward,
            label = stringResource(R.string.player_control_forward, seekForwardStepSeconds),
            seconds = seekForwardStepSeconds,
            interactive = interactive,
            requester = requesters.getValue(ControlItem.SeekFwd),
            onFocused = { onFocusedItemChange(ControlItem.SeekFwd) },
            onActivate = { onActivate(ControlItem.SeekFwd) },
            focusLeft = requesters.getValue(ControlItem.PlayPause),
            focusRight = if (canSkipNext) requesters.getValue(ControlItem.NextEpisode) else FocusRequester.Cancel,
            focusUp = progressRequester,
        )
        PlayerControlIconButton(
            icon = NovumIcons.SkipNext,
            label = stringResource(R.string.player_control_next),
            interactive = interactive && canSkipNext,
            allowWhenHidden = false,
            requester = requesters.getValue(ControlItem.NextEpisode),
            onFocused = { onFocusedItemChange(ControlItem.NextEpisode) },
            onActivate = { onActivate(ControlItem.NextEpisode) },
            focusLeft = requesters.getValue(ControlItem.SeekFwd),
            focusUp = progressRequester,
        )
    }
}

/** 主播放操作沿用共享图标按钮；常驻节点保留隐藏/呼出时的焦点交接。 */
@Composable
private fun PlayPauseButton(
    isPlaying: Boolean,
    interactive: Boolean,
    allowWhenHidden: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
    focusLeft: FocusRequester? = null,
    focusRight: FocusRequester? = null,
    focusUp: FocusRequester? = null,
) {
    PlayerControlIconButton(
        icon = if (isPlaying) NovumIcons.Pause else NovumIcons.Play,
        label = stringResource(if (isPlaying) R.string.player_control_pause else R.string.player_control_play),
        interactive = interactive,
        allowWhenHidden = allowWhenHidden,
        requester = requester,
        onFocused = onFocused,
        onActivate = onActivate,
        buttonSize = 56.dp,
        iconSize = 26.dp,
        focusLeft = focusLeft,
        focusRight = focusRight,
        focusUp = focusUp,
    )
}

@Composable
private fun PlayerControlIconButton(
    icon: ImageVector,
    label: String,
    interactive: Boolean,
    allowWhenHidden: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
    selected: Boolean = false,
    buttonSize: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    focusLeft: FocusRequester? = null,
    focusRight: FocusRequester? = null,
    focusUp: FocusRequester? = null,
    focusDown: FocusRequester? = null,
) {
    NovumIconButton(
        icon = icon,
        contentDescription = label,
        selected = selected,
        onClick = onActivate,
        modifier = Modifier
            .focusRequester(requester)
            .focusProperties {
                canFocus = interactive
                focusLeft?.let { left = it }
                focusRight?.let { right = it }
                focusUp?.let { up = it }
                focusDown?.let { down = it }
            }
            .onFocusChanged { if (it.isFocused) onFocused() }
            .then(if (interactive || allowWhenHidden) Modifier else Modifier.clearAndSetSemantics { }),
        enabled = interactive || allowWhenHidden,
        size = buttonSize,
        iconSize = iconSize,
        shape = NovumShapes.Pill,
    )
}

/** 数字是环形图标的一部分，和箭头等比缩放。完整的秒数和方向由读屏描述提供。 */
@Composable
private fun SeekButton(
    icon: ImageVector,
    label: String,
    seconds: Int,
    interactive: Boolean,
    allowWhenHidden: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
    focusLeft: FocusRequester? = null,
    focusRight: FocusRequester? = null,
    focusUp: FocusRequester? = null,
) {
    val valueText = stringResource(R.string.settings_seconds, seconds)
    NovumButton(
        onClick = onActivate,
        enabled = interactive || allowWhenHidden,
        modifier = Modifier
            .size(48.dp)
            .focusRequester(requester)
            .focusProperties {
                canFocus = interactive
                focusLeft?.let { left = it }
                focusRight?.let { right = it }
                focusUp?.let { up = it }
            }
            .onFocusChanged { if (it.isFocused) onFocused() }
            .then(
                if (interactive || allowWhenHidden) Modifier.semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = valueText
                } else Modifier.clearAndSetSemantics { },
            ),
        shape = NovumShapes.Pill,
        centerContent = true,
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            val density = LocalDensity.current
            Text(
                text = seconds.toString(),
                modifier = Modifier.offset(y = 1.dp),
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                fontSize = with(density) { 10.dp.toSp() },
                lineHeight = with(density) { 12.dp.toSp() },
                maxLines = 1,
            )
        }
    }
}

/** 控制条渐变遮罩：纯黑视频上仍要保证文字可读，同时中间留空不压画面。 */
internal val ControlScrimBrush: Brush = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.66f),
    0.22f to Color.Transparent,
    0.48f to Color.Transparent,
    0.70f to Color.Black.copy(alpha = 0.50f),
    1f to Color.Black.copy(alpha = 0.88f),
)

/** 播放页左上角 ClearLogo 高度：标题图在黑场遮罩上直出，比文本标题矮但更醒目。 */
private val PLAYER_LOGO_HEIGHT = 40.dp
