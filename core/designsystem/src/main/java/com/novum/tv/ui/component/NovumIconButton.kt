package com.novum.tv.ui.component

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.Border
import androidx.compose.foundation.BorderStroke
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes

/**
 * 图标按钮：单一动作的图标形态，供详情页操作与 Hero 收藏使用。
 * 配色与 [NovumButton] 一致：聚焦白底黑图标、未聚焦浅灰玻璃；选中语义由图标变体承载。
 * 禁用态降低亮度且不进入焦点链。
 *
 * @param icon 图标；选中与未选中使用不同变体。
 * @param contentDescription 无障碍描述。
 * @param onClick 点击回调。
 * @param onLongClick 长按 OK 回调。
 * @param enabled 是否可用。
 * @param selected 无障碍选中态；图标变体表达状态，底色仍与同行按钮一致。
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
    /** 未聚焦图标颜色覆盖；聚焦和禁用时仍遵循控件状态配色。 */
    tintOverride: Color? = null,
) {
    var focused by remember { mutableStateOf(false) }
    // semantics lambda 里 receiver 的 contentDescription 属性会遮蔽同名参数，先取别名
    val description = contentDescription
    IconButton(
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        modifier = modifier.size(size)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                this[SemanticsProperties.ContentDescription] = listOf(description)
                this[SemanticsProperties.Selected] = selected
            },
        scale = IconButtonDefaults.scale(
            focusedScale = NovumFocusTokens.ButtonScale,
            pressedScale = 1f,
        ),
        shape = IconButtonDefaults.shape(NovumShapes.Pill),
        border = IconButtonDefaults.border(
            border = Border(BorderStroke(1.dp, NovumPalette.ControlOutline), shape = NovumShapes.Pill),
        ),
        colors = IconButtonDefaults.colors(
            containerColor = NovumPalette.Glass,
            contentColor = NovumPalette.Paper,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.Ink,
            pressedContainerColor = NovumPalette.PaperPressed,
            pressedContentColor = NovumPalette.Ink,
            disabledContainerColor = NovumPalette.GlassDisabled,
            disabledContentColor = NovumPalette.PaperMuted,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            // tint 负责明暗反转；选中语义由调用方的实心或描边图标变体承载。
            tint = iconButtonTint(focused, enabled, tintOverride),
            modifier = Modifier.size(size * 0.4f),
        )
    }
}

/** 焦点白底必须使用深色图标；红心/绿勾的形状仍保留当前状态。 */
internal fun iconButtonTint(focused: Boolean, enabled: Boolean, tintOverride: Color?): Color = when {
    !enabled -> NovumPalette.PaperMuted
    focused -> NovumPalette.Ink
    else -> tintOverride ?: NovumPalette.Paper
}
