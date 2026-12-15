package com.novum.tv.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** 标签保持静态，右侧开关与设置页共用按钮样式。确认切换，左右键可直接关、开。 */
@Composable
fun NovumSwitchRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    /** 已在开/关两端时是否继续吞掉方向键（抽屉里传 true，防焦点逃出面板）。 */
    consumeAtBoundary: Boolean = false,
    enabled: Boolean = true,
) {
    SwitchRow(
        text = text,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.fillMaxWidth(),
        focusRequester = focusRequester,
        onFocused = onFocused,
        horizontalPadding = 20.dp,
        verticalPadding = 8.dp,
        consumeAtBoundary = consumeAtBoundary,
        enabled = enabled,
    )
}

/**
 * 行内开关：标签只作说明，焦点与高亮仅落在开关控件上。
 *
 * @param text 文案。
 * @param checked 是否开启。
 * @param onCheckedChange 切换回调。
 * @param focusRequester 焦点索取器。
 * @param onFocused 焦点变化回调。
 */
@Composable
fun NovumSwitchInline(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    labelSpacing: Dp = 8.dp,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(labelSpacing, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = NovumType.Body,
            color = NovumPalette.Paper,
            modifier = Modifier.weight(1f, fill = false),
        )
        NovumSwitchControl(text, checked, onCheckedChange, focusRequester = focusRequester, onFocused = onFocused)
    }
}

/**
 * 全宽布局只负责标签与留白，不接收点击或焦点。
 */
@Composable
private fun SwitchRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier,
    focusRequester: FocusRequester?,
    onFocused: ((Boolean) -> Unit)?,
    horizontalPadding: Dp,
    verticalPadding: Dp,
    consumeAtBoundary: Boolean,
    enabled: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
    ) {
        Text(
            text = text,
            style = NovumType.Body,
            color = if (enabled) NovumPalette.Paper else NovumPalette.PaperFaint,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(16.dp))
        NovumSwitchControl(
            text, checked, onCheckedChange,
            focusRequester = focusRequester, onFocused = onFocused,
            consumeAtBoundary = consumeAtBoundary, enabled = enabled,
        )
    }
}

/** 唯一的布尔交互目标：焦点、命名、checked 状态与遥控按键均归属开关本体。 */
@Composable
fun NovumSwitchControl(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    consumeAtBoundary: Boolean = false,
    enabled: Boolean = true,
    directionalKeys: Boolean = true,
) {
    val stateText = stringResource(if (checked) R.string.settings_state_on else R.string.settings_state_off)
    val thumb = animateFloatAsState(if (checked) 1f else 0f, tween(130), label = "switchThumb")
    NovumButton(
        onClick = { if (enabled) onCheckedChange(!checked) },
        selected = checked,
        enabled = enabled,
        centerContent = true,
        contentPadding = PaddingValues(8.dp),
        scale = ButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        modifier = modifier
            .width(72.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { onFocused?.invoke(it.isFocused) }
            .focusProperties { canFocus = enabled }
            .onPreviewKeyEvent { event ->
                if (!enabled || !directionalKeys) return@onPreviewKeyEvent false
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    // 左=关、右=开：方向语义固定，长按/连按不会来回抖。
                    Key.DirectionLeft -> when {
                        checked -> { onCheckedChange(false); true }
                        else -> consumeAtBoundary
                    }

                    Key.DirectionRight -> when {
                        !checked -> { onCheckedChange(true); true }
                        else -> consumeAtBoundary
                    }

                    else -> false
                }
            }
            .semantics {
                role = Role.Switch
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                contentDescription = text
                stateDescription = stateText
            },
    ) {
        val tint = LocalContentColor.current
        Canvas(Modifier.size(56.dp, 28.dp)) {
            val radius = size.height / 2f
            val x = radius + (size.width - size.height) * thumb.value
            drawCircle(tint, radius, center = Offset(x, radius))
        }
    }
}
