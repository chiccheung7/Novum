package com.novum.tv.ui.component

import android.view.KeyEvent
import android.view.View
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumStepperRowTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun threeOptionsUseOkToCycleWithoutAControlBarOrArrowAdjustment() {
        val level = mutableStateOf(1)
        showRow(level, count = 3)
        composeRule.onAllNodes(progressMatcher, useUnmergedTree = true).assertCountEquals(0)

        composeRule.onNodeWithContentDescription("setting").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.runOnIdle { assertEquals(1, level.value) }
        composeRule.onNodeWithContentDescription("setting").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(2, level.value) }
        composeRule.onNodeWithContentDescription("setting").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(0, level.value) }
    }

    @Test
    fun fourOptionsExposeAControlBarAndArrowAdjustment() {
        val level = mutableStateOf(1)
        showRow(level, count = 4)
        composeRule.onAllNodes(progressMatcher, useUnmergedTree = true).assertCountEquals(1)

        composeRule.onNodeWithContentDescription("setting").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.runOnIdle { assertEquals(2, level.value) }
        composeRule.onNodeWithContentDescription("setting").performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.runOnIdle { assertEquals(1, level.value) }
        composeRule.onNodeWithContentDescription("setting").assertIsFocused()
        val label = composeRule.onNodeWithText("setting").fetchSemanticsNode().config
        assertFalse("调节标签不接收焦点", label.contains(SemanticsActions.RequestFocus))
        assertFalse("调节标签不接收点击", label.contains(SemanticsActions.OnClick))
    }

    @Test
    fun rapidNativeRepeatsAccumulateBeforeSettingsAreWrittenBack() {
        val focus = FocusRequester()
        val changes = mutableListOf<Int>()
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                NovumInitialFocus(focus)
                NovumStepperRow(
                    label = "setting", value = "0", level = 0,
                    levelCount = 6, onLevelChange = { changes += it }, focusRequester = focus,
                )
            }
        }
        composeRule.onNodeWithContentDescription("setting").assertIsFocused()

        // TV repeats can arrive in a batch before Compose or DataStore publishes a new value.
        composeRule.runOnUiThread {
            repeat(3) { repeat ->
                view.dispatchKeyEvent(KeyEvent(0L, repeat * 16L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, repeat))
            }
            view.dispatchKeyEvent(KeyEvent(0L, 48L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
        }
        composeRule.runOnIdle { assertEquals(listOf(1, 2, 3), changes) }
    }

    private fun showRow(level: androidx.compose.runtime.MutableState<Int>, count: Int) {
        val focus = FocusRequester()
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) {
                inputMode.requestInputMode(InputMode.Keyboard)
                focus.requestFocus()
            }
            NovumTheme {
                NovumStepperRow(
                    label = "setting", value = level.value.toString(), level = level.value,
                    levelCount = count, onLevelChange = { level.value = it }, focusRequester = focus,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private val progressMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
}
