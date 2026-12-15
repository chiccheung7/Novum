package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumSwitchRowTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun fullWidthLabelStaysStaticAndOnlyTheNamedSwitchToggles() {
        val checked = mutableStateOf(false)
        val focus = FocusRequester()
        composeRule.setContent {
            NovumTheme {
                NovumInitialFocus(focus)
                NovumSwitchRow("自动连播", checked.value, { checked.value = it },
                    modifier = Modifier.width(700.dp), focusRequester = focus)
            }
        }
        val control = composeRule.onNodeWithContentDescription("自动连播")
        control.assertIsFocused().assertIsOff().assertWidthIsEqualTo(72.dp)
        val label = composeRule.onNodeWithText("自动连播").fetchSemanticsNode()
        assertFalse(label.config.contains(SemanticsActions.RequestFocus))
        assertFalse(label.config.contains(SemanticsActions.OnClick))
        assertTrue(control.fetchSemanticsNode().boundsInRoot.left >= label.boundsInRoot.right)
        control.performSemanticsAction(SemanticsActions.OnClick).assertIsOn()
        control.performKeyInput { pressKey(Key.DirectionCenter) }
        control.assertIsOff().assertIsFocused()
    }

    @Test
    fun arrowsChangeTheValueAndAllowNavigationBetweenControlsAndBackToTheMenu() {
        val checked = mutableStateOf(false)
        val first = FocusRequester()
        composeRule.setContent {
            NovumTheme {
                NovumInitialFocus(first)
                Row {
                    NovumButton(onClick = {}, modifier = Modifier.width(180.dp)) { Text("分区") }
                    Column(Modifier.width(600.dp)) {
                        NovumSwitchRow("开关一", checked.value, { checked.value = it }, focusRequester = first)
                        NovumSwitchRow("开关二", false, {})
                    }
                }
            }
        }
        val control = composeRule.onNodeWithContentDescription("开关一")
        control.performKeyInput { pressKey(Key.DirectionRight) }
        control.assertIsOn().assertIsFocused()
        control.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("开关二").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        control.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        control.assertIsOff().assertIsFocused()
        control.performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithText("分区").assertIsFocused()
    }

    @Test
    fun navigationOnlyArrowsLeaveTheSwitchValueUntouched() {
        val checked = mutableStateOf(false)
        val first = FocusRequester()
        composeRule.setContent {
            NovumTheme {
                NovumInitialFocus(first)
                Row {
                    NovumSwitchControl("记住登录", checked.value, { checked.value = it },
                        focusRequester = first, directionalKeys = false)
                    NovumButton(onClick = {}) { Text("登录") }
                }
            }
        }
        val control = composeRule.onNodeWithContentDescription("记住登录")
        control.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        control.assertIsOff()
        composeRule.onNodeWithText("登录").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        control.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        control.assertIsOn()
    }

    @Test
    fun disabledSwitchCannotTakeFocusOrDispatchChanges() {
        var changed = false
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumSwitchRow("不可用字幕", false, { changed = true }, enabled = false)
            }
        }
        val control = composeRule.onNodeWithContentDescription("不可用字幕")
        control.assertIsNotEnabled().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertFalse(changed) }
    }
}
