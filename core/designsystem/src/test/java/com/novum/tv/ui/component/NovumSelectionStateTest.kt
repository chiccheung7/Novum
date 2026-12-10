package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumSelectionStateTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun fullWidthSwitchExposesTheActualToggleState() {
        val checked = mutableStateOf(false)
        composeRule.setContent {
            NovumTheme {
                NovumSwitchRow("自动连播", checked.value, { checked.value = it })
            }
        }
        composeRule.onNodeWithContentDescription("自动连播").assertIsOff()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("自动连播").assertIsOn()
    }

    @Test
    fun focusingAnotherOptionDoesNotChangeTheReportedSelection() {
        val selected = mutableStateOf(0)
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                Column {
                    listOf("全部", "电影").forEachIndexed { index, label ->
                        NovumChip(label, selected.value == index, { selected.value = index })
                    }
                    listOf("音轨一", "音轨二").forEachIndexed { index, label ->
                        NovumOptionRow(label, selected.value == index, { selected.value = index })
                    }
                    NovumIconButton(
                        icon = NovumIcons.FavoriteFilled,
                        contentDescription = "收藏状态",
                        onClick = { selected.value = 1 - selected.value },
                        selected = selected.value == 0,
                    )
                }
            }
        }

        composeRule.onNodeWithText("全部").assertIsSelected()
        composeRule.onNodeWithText("音轨一").assertIsSelected()
        composeRule.onNodeWithContentDescription("收藏状态").assertIsSelected()
        composeRule.onNodeWithText("电影")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().assertIsNotSelected()
        composeRule.onNodeWithText("全部").assertIsSelected()
        composeRule.onNodeWithText("电影").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("全部").assertIsNotSelected()
        composeRule.onNodeWithText("电影").assertIsSelected()
        composeRule.onNodeWithText("音轨二").assertIsSelected()
        composeRule.onNodeWithContentDescription("收藏状态").assertIsNotSelected()
    }

    @Test
    fun optionNavigationSkipsUnavailableTracksAndPreservesTheSelectedValue() {
        var selected = "中文音轨"
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                Column {
                    NovumOptionRow("中文音轨", true, {}, value = "5.1")
                    NovumOptionRow("不可用音轨", false, { selected = "不可用音轨" }, enabled = false)
                    NovumOptionRow("英文音轨", false, { selected = "英文音轨" }, value = "7.1")
                }
            }
        }
        composeRule.onNodeWithText("中文音轨")
            .assertIsSelected().performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("不可用音轨").assertIsNotEnabled()
        composeRule.onNodeWithText("英文音轨").assertIsFocused().assertIsNotSelected()
        composeRule.onNodeWithText("中文音轨").assertIsSelected()
        composeRule.runOnIdle { assertEquals("中文音轨", selected) }
        composeRule.onNodeWithText("英文音轨").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("英文音轨", selected) }
    }

    @Test
    fun iconNavigationSkipsDisabledActionsInBothDirections() {
        var disabledClicks = 0
        var favoriteClicks = 0
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                Column {
                    NovumIconButton(NovumIcons.Play, "播放动作", {})
                    NovumIconButton(NovumIcons.Replay, "不可用重播", { disabledClicks++ }, enabled = false)
                    NovumIconButton(NovumIcons.Favorite, "收藏动作", { favoriteClicks++ })
                }
            }
        }
        val disabled = composeRule.onNodeWithContentDescription("不可用重播")
        composeRule.onNodeWithContentDescription("播放动作")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        disabled.assertIsNotEnabled().assertIsNotFocused()
        composeRule.onNodeWithContentDescription("收藏动作").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("播放动作").assertIsFocused()
        disabled.assertIsNotFocused()
        composeRule.runOnIdle {
            assertEquals(0, disabledClicks)
            assertEquals(1, favoriteClicks)
        }
    }

    @Test
    fun adjustableRowsExposeTheirValueWithoutASelectionState() {
        composeRule.setContent {
            NovumTheme {
                NovumOptionRow("字幕延迟", selected = true, onClick = {},
                    value = "+0.5 秒", adjustable = true, adjustmentFraction = .6f)
            }
        }
        composeRule.onNodeWithText("字幕延迟")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        composeRule.onNodeWithText("+0.5 秒").assertExists()
    }
}
