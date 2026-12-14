package com.novum.tv.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumConfirmDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun initialRemoteActionCancelsRatherThanConfirms() {
        var confirmations = 0
        var cancellations = 0
        composeRule.setContent {
            NovumTheme {
                NovumConfirmDialog(
                    title = "退出登录？",
                    message = "退出后需要重新登录，确定继续吗？",
                    confirmText = "确认退出",
                    cancelText = "取消",
                    onConfirm = { confirmations++ },
                    onCancel = { cancellations++ },
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.onNodeWithText("确认退出").assertWidthIsEqualTo(172.dp).assertHeightIsEqualTo(52.dp)
        val cancelBounds = composeRule.onNodeWithText("取消").fetchSemanticsNode().boundsInRoot
        val confirmBounds = composeRule.onNodeWithText("确认退出").fetchSemanticsNode().boundsInRoot
        assertTrue("Focused actions must retain a visible gap", confirmBounds.left - cancelBounds.right >= 16f)
        val titleBounds = composeRule.onNodeWithText("退出登录？").fetchSemanticsNode().boundsInRoot
        assertEquals(titleBounds.center.x, (cancelBounds.left + confirmBounds.right) / 2f, 1f)
        for ((text, typography) in listOf(
            "退出登录？" to NovumType.DialogTitle,
            "退出后需要重新登录，确定继续吗？" to NovumType.Body,
            "确认退出" to NovumType.ButtonLg,
        )) {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(typography.fontSize, layouts.single().layoutInput.style.fontSize)
            assertTrue("$text must fit", !layouts.single().hasVisualOverflow)
        }
        composeRule.onNodeWithText("取消").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(1, cancellations)
            assertEquals(0, confirmations)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun narrowWindowKeepsBothActionsInsideTheScreen() {
        composeRule.setContent {
            NovumTheme {
                NovumConfirmDialog(
                    title = "退出播放？",
                    message = "确认后将停止播放。",
                    confirmText = "退出",
                    cancelText = "取消",
                    onConfirm = {},
                    onCancel = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        // 312dp panel minus 60dp padding and a 28dp action gap.
        composeRule.onNodeWithText("退出").assertWidthIsEqualTo(112.dp)
        composeRule.onNodeWithText("取消").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun narrowWindowAtDoubleFontScaleAllowsWrappingAndRemoteScrolling() {
        checkLongMessage(fontScale = 2f)
    }

    @Test
    fun manyNewlinesKeepTitleAndActionsFixedWhileRemoteScrollsTheBody() {
        checkLongMessage(fontScale = 1f)
    }

    @Test
    fun doubleFontScaleKeepsLongNotesAndBothActionsReachable() {
        checkLongMessage(fontScale = 2f)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun shortWindowReservesActionsBeforeMeasuringLongBody() {
        checkLongMessage(fontScale = 2f)
    }

    private fun checkLongMessage(fontScale: Float) {
        var confirmations = 0
        val message = (1..60).joinToString("\n\n") { "更新说明 $it：" + "修复长段落换行与大字体显示。".repeat(4) }
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                NovumTheme {
                    NovumConfirmDialog(
                        title = "更新说明",
                        message = message,
                        confirmText = "下载更新",
                        cancelText = "稍后再说",
                        onConfirm = { confirmations++ },
                        onCancel = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        val title = composeRule.onNodeWithText("更新说明")
        val cancel = composeRule.onNodeWithText("稍后再说")
        val confirm = composeRule.onNodeWithText("下载更新")
        val body = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val titleBounds = title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cancelBounds = cancel.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val confirmBounds = confirm.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val bodyBounds = body.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val windowBounds = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("Body must have a nonzero viewport", bodyBounds.height > 0f)
        assertTrue("Title is outside the body viewport", titleBounds.bottom <= bodyBounds.top)
        assertTrue("Actions are outside the body viewport", bodyBounds.bottom <= cancelBounds.top)
        assertTrue("Actions must not overlap", cancelBounds.right < confirmBounds.left)
        listOf(cancelBounds, confirmBounds).forEach { bounds ->
            assertTrue("Whole action remains within the window", bounds.left >= windowBounds.left &&
                bounds.right <= windowBounds.right && bounds.top >= windowBounds.top && bounds.bottom <= windowBounds.bottom)
        }
        val scrollRange = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Long body must scroll", scrollRange.maxValue() > 0f)

        cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        body.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertTrue("Remote down advances the text", body.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        assertEquals("Title stays fixed", titleBounds, title.fetchSemanticsNode().boundsInRoot)
        assertEquals("Cancel stays fixed", cancelBounds.center.y, cancel.fetchSemanticsNode().boundsInRoot.center.y, 0.5f)
        assertEquals("Confirm stays fixed", confirmBounds.center.y, confirm.fetchSemanticsNode().boundsInRoot.center.y, 0.5f)

        // At the body end, Down returns to the safe action; Right then reaches Confirm.
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, Float.MAX_VALUE) }
        composeRule.waitForIdle()
        body.performKeyInput { pressKey(Key.DirectionDown) }
        cancel.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionRight) }
        confirm.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, confirmations) }
    }
}
