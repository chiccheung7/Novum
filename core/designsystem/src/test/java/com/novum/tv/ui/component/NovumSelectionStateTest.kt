package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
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
}
