package com.novum.tv.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.Icon
import androidx.tv.material3.Border
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemBorder
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.LocalContentColor
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * 统一的选择列表行，供全站列表选择使用。
 *
 * - 选中项在焦点移开后保留底色，行尾勾选标识当前值。
 * - **调节行**（延迟/字号/高度，传 [adjustable]）：**不显示选中态**——它不是"选项"，
 *   而是"当前值"；传 [adjustmentFraction] 时显示统一控制条，未传时保留档位条或箭头。
 * - **普通行**：无选中态。
 *
 * 聚焦态全站统一白底黑字（TV 焦点规范里对比最强的一档）。
 *
 * @param text 选项文案。
 * @param selected 是否为当前生效项。
 * @param onClick 点击回调。
 * @param value 行尾次要值；null 不渲染。
 * @param focusRequester 焦点索取器。
 * @param onFocused 焦点变化回调。
 * @param alwaysOpaque 是否保持文字完全不透明。
 * @param adjustable 是否为调节行：不显示选中态，获焦时给左右调节提示。
 * @param enabled 是否可操作；false = 只展示不可聚焦（灰字、不进焦点链），
 *   用于「只有一条音轨」「没有字幕」这类没有选择余地的行。
 */
@Composable
fun NovumOptionRow(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    alwaysOpaque: Boolean = false,
    adjustable: Boolean = false,
    /** 有限档位时传总档数：行尾先画档位条，再显示数值（调节行专用）。 */
    segmentCount: Int? = null,
    /** 档位条当前档（0 起）。 */
    segmentLevel: Int = 0,
    enabled: Boolean = true,
    /** 控制条当前归一值（0..1）；外层处理按键及实际值写回。 */
    adjustmentFraction: Float? = null,
    /** 有正负方向的调节值在控制条上的零位。 */
    adjustmentCenterFraction: Float? = null,
    /** 已看分集以对勾标记，状态文字仅用于无障碍朗读。 */
    played: Boolean = false,
    /** 单选列表允许长名称换行；带行尾值的设置行保持默认单行。 */
    textMaxLines: Int = 1,
) {
    if (!adjustable) {
        NovumSelectableOptionRow(
            text = text,
            selected = selected,
            onClick = onClick,
            modifier = modifier,
            value = value,
            focusRequester = focusRequester,
            onFocused = onFocused,
            enabled = enabled,
            played = played,
            textMaxLines = textMaxLines,
        )
        return
    }
    var focused by remember { mutableStateOf(false) }
    // 调节行使用独立的方向键控制与数值条，没有可选列表的选中语义。
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; onFocused?.invoke(it.isFocused) }
            .clip(NovumShapes.Card)
            .border(
                width = NovumFocusTokens.OutlineWidth,
                color = if (focused) NovumPalette.Paper else Color.Transparent,
                shape = NovumShapes.Card,
            )
            // 不可操作的行不进入焦点链（clickable(enabled=false) 不产生焦点节点）
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        val textColor = when {
            !enabled -> NovumPalette.PaperFaint
            focused -> NovumPalette.Paper
            alwaysOpaque -> NovumPalette.Paper
            else -> interactiveTextColor(focused = false, selected = selected)
        }
        Text(
            text = text,
            style = NovumType.Body,
            color = textColor,
            maxLines = textMaxLines.coerceAtLeast(1),
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            // 播放抽屉使用统一控制条；其他调用继续使用原档位条。
            if (adjustmentFraction != null) {
                NovumAdjustmentBar(
                    fraction = adjustmentFraction,
                    stepCount = segmentCount ?: 0,
                    centerFraction = adjustmentCenterFraction,
                    enabled = enabled,
                    modifier = Modifier.padding(end = 14.dp),
                )
            } else if (segmentCount != null) {
                NovumSegmentBar(
                    count = segmentCount,
                    level = segmentLevel,
                    modifier = Modifier.padding(end = 14.dp),
                )
            }
            // 没有控制条的旧调用保留方向提示。
            val showChevrons = segmentCount == null && adjustmentFraction == null
            if (showChevrons) {
                AdjustChevron(direction = -1, visible = focused, color = textColor)
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = value,
                // 行尾次要值（时间码、剩余时长或开关）比行文案小一档。
                style = NovumType.Caption,
                color = textColor,
                modifier = if (adjustmentFraction != null) Modifier.width(112.dp) else Modifier,
                textAlign = if (adjustmentFraction != null) TextAlign.End else TextAlign.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showChevrons) {
                Spacer(modifier = Modifier.width(6.dp))
                AdjustChevron(direction = 1, visible = focused, color = textColor)
            }
        }
        if (played) {
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = NovumIcons.CheckFilled,
                contentDescription = stringResource(R.string.detail_episode_played),
                tint = NovumPalette.Paper,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** Shared by TV selection lists, settings categories and search history. */
@Composable
fun novumListItemColors() = ListItemDefaults.colors(
    containerColor = NovumPalette.Glass,
    contentColor = NovumPalette.Paper,
    focusedContainerColor = NovumPalette.Paper,
    focusedContentColor = NovumPalette.Ink,
    pressedContainerColor = NovumPalette.PaperPressed,
    pressedContentColor = NovumPalette.Ink,
    selectedContainerColor = NovumPalette.RowSelected,
    selectedContentColor = NovumPalette.Paper,
    focusedSelectedContainerColor = NovumPalette.Paper,
    focusedSelectedContentColor = NovumPalette.Ink,
    pressedSelectedContainerColor = NovumPalette.PaperPressed,
    pressedSelectedContentColor = NovumPalette.Ink,
    disabledContainerColor = NovumPalette.GlassDisabled,
    disabledContentColor = NovumPalette.PaperFaint,
)

@Composable
fun novumListItemBorder(): ListItemBorder {
    val outline = Border(BorderStroke(1.dp, NovumPalette.ControlOutline), shape = NovumShapes.Card)
    return ListItemDefaults.border(
        border = outline,
        selectedBorder = outline,
        focusedBorder = Border.None,
        focusedSelectedBorder = Border.None,
        pressedBorder = Border.None,
        pressedSelectedBorder = Border.None,
        disabledBorder = Border.None,
        focusedDisabledBorder = Border.None,
    )
}

/** Official TV list item owns selection, focus, click and disabled semantics. */
@Composable
private fun NovumSelectableOptionRow(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    value: String?,
    focusRequester: FocusRequester?,
    onFocused: ((Boolean) -> Unit)?,
    enabled: Boolean,
    played: Boolean,
    textMaxLines: Int,
) {
    ListItem(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            // Unavailable tracks stay outside the remote's focus chain.
            .focusProperties { canFocus = enabled }
            .onFocusChanged { onFocused?.invoke(it.isFocused) },
        shape = ListItemDefaults.shape(NovumShapes.Card),
        // Drawer rows fill their panel; scaling would overlap the neighboring rows.
        scale = ListItemDefaults.scale(focusedScale = 1f),
        border = novumListItemBorder(),
        colors = novumListItemColors(),
        headlineContent = {
            Text(
                text = text,
                style = NovumType.Body,
                color = LocalContentColor.current,
                maxLines = textMaxLines.coerceAtLeast(1),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
            )
        },
        trailingContent = if (value != null || played || selected) ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (value != null) {
                    Text(value, style = NovumType.Caption, color = LocalContentColor.current,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (selected && !played) {
                    if (value != null) Spacer(Modifier.width(12.dp))
                    Icon(NovumIcons.Check, null, Modifier.size(20.dp))
                }
                if (played) {
                    if (value != null) Spacer(Modifier.width(12.dp))
                    Icon(NovumIcons.CheckFilled, stringResource(R.string.detail_episode_played), Modifier.size(24.dp))
                }
            }
        }) else null,
    )
}

/** 调节行 `‹ ›` 槽位宽度：恒定占位，聚焦淡入时文字不位移。 */
private val CHEVRON_SLOT = 22.dp

/**
 * 调节提示箭头：两条圆头斜线画出的 chevron。
 *
 * 用线条而不是 `‹›` 字形——字形在不同字体下的粗细/基线不一致，看着"生硬"；
 * 线条可以精确控制粗细（2dp）与圆头，和全站 1.8dp 图标笔触同族。
 *
 * @param direction -1 = 左（减小），1 = 右（增大）。
 * @param visible 是否显示（未聚焦时淡出，但保留占位）。
 * @param color 线条颜色。
 */
@Composable
private fun AdjustChevron(direction: Int, visible: Boolean, color: Color) {
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        label = "chevronAlpha",
    )
    Box(
        modifier = Modifier.size(CHEVRON_SLOT).alpha(alpha),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(width = 10.dp, height = 16.dp)) {
            val stroke = 2.dp.toPx()
            val left = size.width * 0.25f
            val right = size.width * 0.75f
            val top = size.height * 0.2f
            val bottom = size.height * 0.8f
            val middle = size.height * 0.5f
            if (direction < 0) {
                drawLine(color, Offset(right, top), Offset(left, middle), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color, Offset(left, middle), Offset(right, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
            } else {
                drawLine(color, Offset(left, top), Offset(right, middle), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color, Offset(right, middle), Offset(left, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}
