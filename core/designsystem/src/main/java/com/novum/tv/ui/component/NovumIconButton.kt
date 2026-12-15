package com.novum.tv.ui.component

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.Border
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes

/**
 * 图标按钮：单一动作的图标形态，供详情页操作与 Hero 收藏使用。
 * 配色与 [NovumButton] 一致，选中状态使用深银灰底和图标变体。
 * 禁用态降低亮度且不进入焦点链。
 *
 * @param icon 图标；选中与未选中使用不同变体。
 * @param contentDescription 无障碍描述。
 * @param onClick 点击回调。
 * @param onLongClick 长按 OK 回调。
 * @param enabled 是否可用。
 * @param selected 无障碍选中态，与图标变体同步。
 * @param size 正方形按钮尺寸。
 */
@Composable
fun NovumIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    size: Dp = 48.dp,
    shape: Shape = NovumShapes.Pill,
    iconSize: Dp? = null,
) {
    // semantics lambda 里 receiver 的 contentDescription 属性会遮蔽同名参数，先取别名
    val description = contentDescription
    IconButton(
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        modifier = modifier.size(size)
            .focusProperties { canFocus = enabled }
            .semantics {
                this[SemanticsProperties.ContentDescription] = listOf(description)
                this[SemanticsProperties.Selected] = selected
            },
        scale = IconButtonDefaults.scale(
            focusedScale = NovumFocusTokens.ButtonScale,
            pressedScale = 1f,
        ),
        shape = IconButtonDefaults.shape(shape),
        border = IconButtonDefaults.border(
            border = Border.None,
            focusedBorder = Border.None,
            disabledBorder = Border.None,
            focusedDisabledBorder = Border.None,
        ),
        colors = IconButtonDefaults.colors(
            containerColor = NovumPalette.controlBackground(false, false, selected),
            contentColor = NovumPalette.controlContent(false, false, selected),
            focusedContainerColor = NovumPalette.controlBackground(true, false, selected),
            focusedContentColor = NovumPalette.controlContent(true, false, selected),
            pressedContainerColor = NovumPalette.PaperPressed,
            pressedContentColor = NovumPalette.ControlInk,
            disabledContainerColor = NovumPalette.GlassDisabled,
            disabledContentColor = NovumPalette.PaperFaint,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(iconSize ?: minOf(22.dp, size * 0.46f)),
        )
    }
}

/** 首页与详情共用收藏图标和选中态，焦点路径和收藏请求由各页面管理。 */
@Composable
fun NovumFavoriteButton(
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
) = NovumIconButton(
    icon = if (selected) NovumIcons.Check else NovumIcons.Add,
    contentDescription = contentDescription,
    onClick = onClick,
    selected = selected,
    size = size,
    iconSize = 22.dp,
    modifier = modifier,
)
