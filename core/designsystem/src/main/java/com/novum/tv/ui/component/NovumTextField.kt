package com.novum.tv.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * TV 文本输入框。
 *
 * 与手机输入框的差异：
 * - 聚焦态用**边框变色**而不是放大，避免输入时布局抖动；
 * - 按遥控器「确定」键显式拉起软键盘（部分电视不会自动弹出）；
 * - 标签固定在上方，错误提示由调用方在下方渲染。
 *
 * @param value 当前文本。
 * @param onValueChange 文本变化回调。
 * @param label 字段标签。
 * @param placeholder 占位提示，为空时不显示。
 * @param isPassword 是否密码框（以圆点掩码显示）。
 * @param imeAction 软键盘回车键行为。
 * @param keyboardActions 软键盘动作回调，如 `onSearch`（搜索框专用）。
 * @param showLabel 是否显示字段上方的标签；隐藏时仍保留无障碍名称。
 * @param keyboardType 系统输入法类型，例如端口的数字键盘。
 */
@Composable
fun NovumTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    isPassword: Boolean = false,
    imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    showLabel: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) NovumPalette.Paper else NovumPalette.Border,
        label = "fieldBorder",
    )
    val keyboard = LocalSoftwareKeyboardController.current
    val field = rememberControlledTextField(value, onValueChange)
    val keyboardHandler = keyboardActions.asKeyboardActionHandler(imeAction)

    Column(modifier = modifier.fillMaxWidth()) {
        if (showLabel) {
            Text(
                text = label,
                modifier = Modifier.padding(bottom = 6.dp),
                style = NovumType.Caption,
                color = NovumPalette.PaperMuted,
            )
        }
        val fieldModifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
                .clip(NovumShapes.Card)
                .background(NovumPalette.Surface)
                .border(width = if (focused) NovumFocusTokens.OutlineWidth else 1.dp, color = borderColor, shape = NovumShapes.Card)
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .onFocusChanged { state -> focused = state.isFocused }
                // TV 上不在获得焦点时自动弹键盘；按确定键后才显示软键盘，避免遮挡页面内容。
                .onPreviewKeyEvent { event ->
                    // 只有「确定」键才拉起键盘；回车交给输入框处理 IME 动作（如搜索）
                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionCenter) {
                        keyboard?.show()
                    }
                    false
                }
        val decorator = TextFieldDecorator { innerTextField ->
                Box {
                    if (value.isEmpty() && placeholder != null) {
                        Text(
                            text = placeholder,
                            style = NovumType.Body,
                            color = NovumPalette.PaperMuted,
                        )
                    }
                    innerTextField()
                }
        }
        val options = KeyboardOptions(imeAction = imeAction,
            keyboardType = if (isPassword && keyboardType == KeyboardType.Text) KeyboardType.Password else keyboardType)
        if (isPassword) {
            BasicSecureTextField(
                state = field.state,
                inputTransformation = field.inputTransformation,
                modifier = fieldModifier,
                textStyle = NovumType.Body.copy(color = NovumPalette.Paper),
                cursorBrush = SolidColor(NovumPalette.Accent),
                keyboardOptions = options,
                onKeyboardAction = keyboardHandler,
                textObfuscationMode = TextObfuscationMode.Hidden,
                decorator = decorator,
            )
        } else {
            BasicTextField(
                state = field.state,
                inputTransformation = field.inputTransformation,
                modifier = fieldModifier,
                textStyle = NovumType.Body.copy(color = NovumPalette.Paper),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(NovumPalette.Accent),
                keyboardOptions = options,
                onKeyboardAction = keyboardHandler,
                decorator = decorator,
            )
        }
    }
}
