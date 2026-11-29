package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumAdjustmentRowTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun onlyRightControlTakesFocusAndArrowsStayInsideAtBothBounds() {
        val value = mutableStateOf(0)
        val focus = FocusRequester()
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            NovumTheme {
                Column {
                    NovumAdjustmentRow(
                        label = "delay", value = "${value.value}ms", onClick = {},
                        fraction = value.value / 2f, focusRequester = focus,
                        onStep = { value.value = (value.value + it).coerceIn(0, 2) },
                    )
                    NovumAdjustmentRow(label = "size", value = "medium", onClick = {})
                }
            }
            LaunchedEffect(Unit) {
                inputMode.requestInputMode(InputMode.Keyboard)
                focus.requestFocus()
            }
        }
        composeRule.waitForIdle()
        val label = composeRule.onNodeWithText("delay").fetchSemanticsNode()
        assertFalse(label.config.contains(SemanticsActions.RequestFocus))
        assertFalse(label.config.contains(SemanticsActions.OnClick))
        val control = composeRule.onNodeWithContentDescription("delay").assertIsFocused()
        assertTrue(label.boundsInRoot.right <= control.fetchSemanticsNode().boundsInRoot.left)

        control.performKeyInput { pressKey(Key.DirectionLeft) }
        control.assertIsFocused()
        composeRule.runOnIdle { assertEquals(0, value.value) }
        control.performKeyInput { repeat(3) { pressKey(Key.DirectionRight) } }
        control.assertIsFocused()
        composeRule.runOnIdle { assertEquals(2, value.value) }
        control.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("size").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        control.assertIsFocused()
    }

    @Test
    fun compactValuesCycleOnOkWithoutAddingFocusToTheLabel() {
        var clicks = 0
        composeRule.setContent {
            NovumTheme { NovumAdjustmentRow("weight", "normal", onClick = { clicks++ }, modifier = Modifier) }
        }
        composeRule.onNodeWithContentDescription("weight").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(1, clicks) }
        assertFalse(composeRule.onNodeWithText("weight").fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
    }
}
