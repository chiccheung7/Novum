package com.novum.tv.ui.component

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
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
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumRetryDialogTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun compactMenuShowsTwoActionsAndInitiallyFocusesRetry() {
        var retries = 0
        var returns = 0
        show(onRetry = { retries++ }, onReturn = { returns++ })

        composeRule.onNode(isDialog()).assertExists()
        val retry = composeRule.onNodeWithText("重试").assertIsDisplayed().assertIsFocused()
        val back = composeRule.onNodeWithText("返回").assertIsDisplayed()
        val retryBounds = retry.fetchSemanticsNode().boundsInRoot
        val backBounds = back.fetchSemanticsNode().boundsInRoot
        assertEquals("The actions have equal widths", retryBounds.width, backBounds.width, 0.5f)
        assertTrue("Focused actions retain a visible gap", backBounds.left - retryBounds.right >= 8f)
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("网络连接失败", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(NovumType.Section.fontSize, layouts.single().layoutInput.style.fontSize)
        val title = composeRule.onNodeWithText("网络连接失败").fetchSemanticsNode().boundsInRoot
        assertEquals("标题应在两个操作上方居中", (retryBounds.left + backBounds.right) / 2f, title.center.x, 1f)

        retry.performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, retries); assertEquals(0, returns) }
        retry.performKeyInput { pressKey(Key.DirectionRight) }
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, retries); assertEquals(1, returns) }
    }

    @Test
    fun directionsStayInsideTheTwoActions() {
        show()
        val retry = composeRule.onNodeWithText("重试")
        val back = composeRule.onNodeWithText("返回")
        retry.assertIsFocused().performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
        }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        back.assertIsFocused().performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
        }
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        retry.assertIsFocused()
    }

    @Test
    fun nonRetryableErrorKeepsRetryVisibleButFocusesReturn() {
        var retries = 0
        var returns = 0
        show(retryEnabled = false, onRetry = { retries++ }, onReturn = { returns++ })
        composeRule.onNodeWithText("重试").assertIsDisplayed().assertIsNotEnabled()
        val back = composeRule.onNodeWithText("返回")
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(0, retries); assertEquals(1, returns) }
    }

    @Test
    @Suppress("DEPRECATION") // Keep the dialog mounted to verify repeated Back dismissal is ignored.
    fun heldBackAndPlatformDismissNavigateOnlyOnce() {
        var returns = 0
        show(onReturn = { returns++ })
        val retry = composeRule.onNode(hasText("重试") and hasAnyAncestor(isDialog()))
        listOf(0, 1, 2).forEach { repeat ->
            retry.performKeyPress(ComposeKeyEvent(
                NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, repeat),
            ))
        }
        retry.performKeyPress(ComposeKeyEvent(
            NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_BACK, 0),
        ))
        // Keep the window mounted to exercise the platform's duplicate dismiss callback.
        composeRule.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
        composeRule.onNodeWithText("返回").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(1, returns) }
    }

    @Test
    fun longMessageScrollsWithoutMovingTheActions() = checkLongMessage(fontScale = 1f)

    @Test
    fun largeFontKeepsLongMessageAndActionsReachable() = checkLongMessage(fontScale = 2f)

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun shortWindowReservesActionsBeforeMeasuringTheMessage() = checkLongMessage(fontScale = 2f)

    private fun checkLongMessage(fontScale: Float) {
        var retries = 0
        val message = (1..60).joinToString("\n\n") { "错误详情 $it：" + "请检查网络连接后重试。".repeat(4) }
        show(message = message, fontScale = fontScale, onRetry = { retries++ })
        val title = composeRule.onNodeWithText("网络连接失败")
        val retry = composeRule.onNodeWithText("重试")
        val back = composeRule.onNodeWithText("返回")
        val body = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val titleBounds = title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val retryBounds = retry.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val backBounds = back.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val bodyBounds = body.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val windowBounds = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("Text has a nonzero viewport", bodyBounds.height > 0f)
        assertTrue("Title sits above the scrolling text", titleBounds.bottom <= bodyBounds.top)
        assertTrue("Actions sit below the scrolling text", bodyBounds.bottom <= retryBounds.top)
        assertTrue("Actions never overlap", retryBounds.right < backBounds.left)
        listOf(retryBounds, backBounds).forEach { bounds ->
            assertTrue("Whole action stays inside the window", bounds.left >= windowBounds.left &&
                bounds.right <= windowBounds.right && bounds.top >= windowBounds.top && bounds.bottom <= windowBounds.bottom)
        }
        val range = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Long text can scroll", range.maxValue() > 0f)
        listOf("重试", "返回").forEach { label ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("$label must fit at font scale $fontScale", !layouts.single().hasVisualOverflow)
        }

        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        body.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertTrue("Remote down scrolls text", body.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        assertEquals("Title stays fixed", titleBounds, title.fetchSemanticsNode().boundsInRoot)
        assertEquals("Retry stays fixed", retryBounds.center.y, retry.fetchSemanticsNode().boundsInRoot.center.y, 0.5f)
        assertEquals("Return stays fixed", backBounds.center.y, back.fetchSemanticsNode().boundsInRoot.center.y, 0.5f)
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, Float.MAX_VALUE) }
        composeRule.waitForIdle()
        body.performKeyInput { pressKey(Key.DirectionDown) }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    private fun show(
        message: String = "请检查网络后重试",
        retryEnabled: Boolean = true,
        fontScale: Float = 1f,
        onRetry: () -> Unit = {},
        onReturn: () -> Unit = {},
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                NovumTheme {
                    NovumRetryDialog("网络连接失败", message, onRetry, onReturn, retryEnabled)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
    }
}
