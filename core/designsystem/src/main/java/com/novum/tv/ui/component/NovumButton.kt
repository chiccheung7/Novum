package com.novum.tv.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ButtonScale
import androidx.tv.material3.Border
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes

/**
 * 品牌按钮：统一 TV 按钮的四态配色。
 *
 * 首页与详情文本按钮共用 [NovumDimens.ButtonHeight] 最小高度；播放按钮随图标和文案取宽。
 * 按钮常态使用 [NovumPalette.Glass]，聚焦白底黑字，按压态浅灰，禁用态降低亮度。
 *
 * 定宽按钮必须传 [centerContent]=true；不定宽按钮不能启用，否则会撑满整行。
 *
 * @param onClick 点击回调。
 * @param onLongClick 长按 OK 回调。
 * @param enabled 是否可用。
 * @param centerContent 是否水平居中。
 * @param scale 聚焦/按压缩放。
 * @param primary 可用时保持白底的播放主操作。
 * @param content 按钮内容。
 */
@Composable
fun NovumButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    centerContent: Boolean = false,
    scale: ButtonScale = ButtonDefaults.scale(
        focusedScale = NovumFocusTokens.ButtonScale,
        pressedScale = 1f,
        disabledScale = 1f,
    ),
    primary: Boolean = false,
    idle: Color = NovumPalette.Glass,
    outlined: Boolean = true,
    shape: Shape = NovumShapes.Pill,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = BUTTON_MIN_HEIGHT)
            // Surface 不向内部 Row 传递最小高度；先按内容确定按钮实际高度，
            // 再由 InnerContent 填满可用高度，使最小高度和外部定高都真正居中。
            .height(IntrinsicSize.Min),
        onLongClick = onLongClick,
        enabled = enabled,
        scale = scale,
        // 首页双 CTA 与详情页播放/选季统一使用胶囊形。
        shape = ButtonDefaults.shape(shape),
        border = novumButtonBorder(primary, outlined, shape),
        contentPadding = contentPadding,
        colors = novumButtonColors(primary, idle),
    ) {
        // TV Material resolves the container and LocalContentColor from the same
        // interaction state, including focus changes while an error screen opens.
        InnerContent(centerContent = centerContent, content = content)
    }
}

/** 保留自定义单选、复选语义时与普通按钮共用底色及描边。 */
fun Modifier.novumControlSurface(
    shape: Shape,
    focused: Boolean,
    pressed: Boolean,
    selected: Boolean,
    enabled: Boolean = true,
): Modifier = clip(shape)
    .background(NovumPalette.controlBackground(focused, pressed, selected, enabled))
    .then(if (enabled && !focused && !pressed) Modifier.border(1.dp, NovumPalette.ControlOutline, shape) else Modifier)

/** 常白的播放操作通过细圈和缩放表示焦点，按下时保持底色。 */
@Composable
fun novumButtonBorder(primary: Boolean = false, outlined: Boolean = true, shape: Shape = NovumShapes.Pill) = ButtonDefaults.border(
    border = if (!primary && outlined) Border(BorderStroke(1.dp, NovumPalette.ControlOutline), shape = shape) else Border.None,
    focusedBorder = if (primary) Border(BorderStroke(1.dp, NovumPalette.Paper),
        inset = NovumFocusTokens.OutlineInset, shape = shape) else Border.None,
    disabledBorder = Border.None,
    focusedDisabledBorder = Border.None,
)

@Composable
fun novumButtonColors(primary: Boolean = false, idle: Color = NovumPalette.Glass) = ButtonDefaults.colors(
    containerColor = if (primary) NovumPalette.Paper else idle,
    contentColor = if (primary) NovumPalette.Ink else NovumPalette.Paper,
    focusedContainerColor = NovumPalette.Paper,
    focusedContentColor = NovumPalette.Ink,
    pressedContainerColor = if (primary) NovumPalette.Paper else NovumPalette.PaperPressed,
    pressedContentColor = NovumPalette.Ink,
    disabledContainerColor = NovumPalette.GlassDisabled,
    disabledContentColor = NovumPalette.PaperFaint,
)

/**
 * 按钮内容容器：定宽时水平居中（不定宽时不能 fillMaxWidth，否则按钮会被撑满整行）。
 */
@Composable
private fun InnerContent(
    centerContent: Boolean,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxHeight()
            .then(if (centerContent) Modifier.fillMaxWidth() else Modifier),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 胶囊形按钮与全站按钮保持一致。 */
private val BUTTON_MIN_HEIGHT = NovumDimens.ButtonHeight

/** 首页、详情及其骨架共用尺寸；大字体时整组按钮按同一比例放宽。 */
@Composable
fun novumActionButtonWidth(): Dp =
    NovumDimens.ActionButtonWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
