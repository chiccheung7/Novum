package com.novum.tv.ui.screen.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumIconButton
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumDimens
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
 * @param speedText 倍速钮当前档位文案。
 * @param scaleText 画面比例钮当前档位文案。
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
    speedText: String,
    scaleText: String,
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
        PlayerMediaTitle(
            title = title,
            logoUrl = logoUrl,
            episodeTitle = episodeTitle,
            logoFailed = logoFailed,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = NovumDimens.SafeHorizontal, top = NovumDimens.SafeVertical)
                .widthIn(max = 500.dp),
        ) { logoFailed = true }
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
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                ActionRow(
                    interactive = interactive,
                    speedText = speedText,
                    scaleText = scaleText,
                    requesters = requesters,
                    onFocusedItemChange = onFocusedItemChange,
                    onActivate = onActivate,
                    seekForwardStepSeconds = seekForwardStepSeconds,
                    seekBackStepSeconds = seekBackStepSeconds,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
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
                leadingAction = {
                    PlayPauseButton(
                        isPlaying = isPlaying,
                        interactive = interactive,
                        allowWhenHidden = true,
                        requester = requesters.getValue(ControlItem.PlayPause),
                        onFocused = { onFocusedItemChange(ControlItem.PlayPause) },
                        onActivate = { onActivate(ControlItem.PlayPause) },
                    )
                },
            )
        }
    }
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

/** 快退/播放/快进居左，倍速/比例/设置居右；声明顺序保持左右焦点链。 */
@Composable
private fun ActionRow(
    interactive: Boolean,
    speedText: String,
    scaleText: String,
    requesters: Map<ControlItem, FocusRequester>,
    onFocusedItemChange: (ControlItem) -> Unit,
    onActivate: (ControlItem) -> Unit,
    seekForwardStepSeconds: Int,
    seekBackStepSeconds: Int,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ControlChip(
            icon = NovumIcons.Rewind,
            label = stringResource(R.string.player_control_rewind, seekBackStepSeconds),
            valueText = stringResource(R.string.settings_seconds, seekBackStepSeconds),
            interactive = interactive,
            allowWhenHidden = true,
            requester = requesters.getValue(ControlItem.SeekBack),
            onFocused = { onFocusedItemChange(ControlItem.SeekBack) },
            onActivate = { onActivate(ControlItem.SeekBack) },
        )
        ControlChip(
            icon = NovumIcons.FastForward,
            label = stringResource(R.string.player_control_forward, seekForwardStepSeconds),
            valueText = stringResource(R.string.settings_seconds, seekForwardStepSeconds),
            interactive = interactive,
            allowWhenHidden = true,
            requester = requesters.getValue(ControlItem.SeekFwd),
            onFocused = { onFocusedItemChange(ControlItem.SeekFwd) },
            onActivate = { onActivate(ControlItem.SeekFwd) },
        )
        ControlChip(
            icon = NovumIcons.Speed,
            label = stringResource(R.string.player_info_speed),
            valueText = speedText,
            interactive = interactive,
            requester = requesters.getValue(ControlItem.Speed),
            onFocused = { onFocusedItemChange(ControlItem.Speed) },
            onActivate = { onActivate(ControlItem.Speed) },
        )
        ControlChip(
            icon = NovumIcons.Aspect,
            label = stringResource(R.string.player_control_scale),
            valueText = scaleText,
            interactive = interactive,
            requester = requesters.getValue(ControlItem.Scale),
            onFocused = { onFocusedItemChange(ControlItem.Scale) },
            onActivate = { onActivate(ControlItem.Scale) },
        )
        ControlChip(
            icon = NovumIcons.Settings,
            label = stringResource(R.string.player_control_settings),
            interactive = interactive,
            requester = requesters.getValue(ControlItem.Settings),
            onFocused = { onFocusedItemChange(ControlItem.Settings) },
            onActivate = { onActivate(ControlItem.Settings) },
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
        idle = NovumPalette.RowSelected,
    )
}

/** 紧凑次级操作；当前倍速与比例直接可见，焦点反馈交给 TV Material。 */
@Composable
private fun ControlChip(
    icon: ImageVector,
    label: String,
    interactive: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
    allowWhenHidden: Boolean = false,
    valueText: String? = null,
) {
    if (valueText == null) {
        PlayerControlIconButton(
            icon = icon,
            label = label,
            interactive = interactive,
            allowWhenHidden = allowWhenHidden,
            requester = requester,
            onFocused = onFocused,
            onActivate = onActivate,
        )
    } else {
        PlayerControlValueButton(
            icon = icon,
            label = label,
            valueText = valueText,
            interactive = interactive,
            allowWhenHidden = allowWhenHidden,
            requester = requester,
            onFocused = onFocused,
            onActivate = onActivate,
        )
    }
}

/**
 * The parent handles hidden-state media keys; only visible controls enter the focus chain.
 */
@Composable
private fun PlayerControlIconButton(
    icon: ImageVector,
    label: String,
    interactive: Boolean,
    allowWhenHidden: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
    buttonSize: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    idle: Color = NovumPalette.GlassVideoSoft,
) {
    NovumIconButton(
        icon = icon,
        contentDescription = label,
        onClick = onActivate,
        modifier = Modifier
            .focusRequester(requester)
            .focusProperties { canFocus = interactive }
            .onFocusChanged { if (it.isFocused) onFocused() }
            .then(if (interactive || allowWhenHidden) Modifier else Modifier.clearAndSetSemantics { }),
        enabled = interactive || allowWhenHidden,
        size = buttonSize,
        iconSize = iconSize,
        idle = idle,
        shape = NovumShapes.Pill,
    )
}

/** Labelled transport settings share the global button treatment while keeping player glass tint. */
@Composable
private fun PlayerControlValueButton(
    icon: ImageVector,
    label: String,
    valueText: String,
    interactive: Boolean,
    allowWhenHidden: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onActivate: () -> Unit,
) {
    NovumButton(
        onClick = onActivate,
        enabled = interactive || allowWhenHidden,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .focusRequester(requester)
            .focusProperties { canFocus = interactive }
            .onFocusChanged { if (it.isFocused) onFocused() }
            .then(
                if (interactive || allowWhenHidden) Modifier.semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = valueText
                } else Modifier.clearAndSetSemantics { },
            ),
        idle = NovumPalette.GlassVideoSoft,
        shape = NovumShapes.Pill,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = LocalContentColor.current, modifier = Modifier.size(22.dp))
            Text(valueText, style = NovumType.Caption, maxLines = 1)
        }
    }
}

/** 控制条渐变遮罩：纯黑视频上仍要保证文字可读，同时中间留空不压画面。 */
internal val ControlScrimBrush: Brush = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.66f),
    0.22f to Color.Transparent,
    0.62f to Color.Transparent,
    1f to Color.Black.copy(alpha = 0.88f),
)

/** 播放页左上角 ClearLogo 高度：标题图在黑场遮罩上直出，比文本标题矮但更醒目。 */
private val PLAYER_LOGO_HEIGHT = 40.dp
