package com.novum.tv.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumScrollableInfoDialogTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun largeFontLongBodyScrollsWhileTitleAndCloseStayVisible() {
        val open = mutableStateOf(true)
        var dismissals = 0
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    if (open.value) NovumScrollableInfoDialog("剧情简介", "完整段落\n".repeat(100), {
                        dismissals++
                        open.value = false
                    })
                }
            }
        }
        composeRule.waitForIdle()
        val body = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val initialScroll = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        composeRule.onNodeWithText("关闭").assertIsDisplayed().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertTrue(body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > initialScroll)
        composeRule.onNodeWithText("剧情简介").assertIsDisplayed()
        // TV Material 按钮按遥控 OK 激活；触摸点击不代表此控件的交互路径。
        composeRule.onNodeWithText("关闭").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, dismissals); assertTrue(!open.value) }
        composeRule.onNodeWithText("剧情简介").assertDoesNotExist()
    }
}
