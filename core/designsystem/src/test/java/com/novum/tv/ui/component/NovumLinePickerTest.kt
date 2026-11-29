package com.novum.tv.ui.component

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 线路选择面板测试：覆盖渲染、选中态、单选回调及加载/失败态。
 * 直接驱动 [NovumLinePickerPanel]，不启动 Dialog 窗口。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumLinePickerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleLines = listOf(
        LineOption("https://hk.example.com", "香港线路", "hk.example.com", 45L),
        LineOption("https://us.example.com", "美国线路", "us.example.com", 180L),
    )

    @Test
    fun showsLinesWithLatencyAndPinnedCurrent() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines,
                    pinnedUrl = "https://us.example.com",
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithText("选择线路").assertIsDisplayed()
        composeRule.onNodeWithText("香港线路").assertIsDisplayed()
        composeRule.onNodeWithText("美国线路").assertIsDisplayed()
        // 线路延迟显示在列表行中。
        composeRule.onNodeWithText("API 180 ms").assertIsDisplayed()
        // 锁定线路 = 当前项（行 contentDescription）
        composeRule.onNodeWithContentDescription("美国线路（当前）").assertIsDisplayed()
            .assertIsSelected()
        composeRule.onNodeWithContentDescription("香港线路").assertIsNotSelected()
    }

    @Test
    fun marksUnapprovedHttpLinesBeforeSelection() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = listOf(
                        LineOption(
                            "http://line.example",
                            "线路 A",
                            "line.example",
                            Long.MAX_VALUE,
                            cleartextNeedsConfirmation = true,
                        ),
                    ),
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithText("HTTP · 需确认").assertIsDisplayed()
    }

    @Test
    fun lowestLatencyLineIsCurrentWhenNotPinned() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines,
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }

        // 未锁线时当前项 = 延迟最低线路（香港 45ms），无「自动」行
        composeRule.onNodeWithContentDescription("香港线路（当前）").assertIsDisplayed()
    }

    @Test
    fun arrivingLinesReceiveFocusAfterLoading() {
        val loading = mutableStateOf(true)
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines.takeUnless { loading.value },
                    pinnedUrl = sampleLines[1].baseUrl,
                    onSelectLine = {},
                    loading = loading.value,
                    failed = false,
                )
            }
        }
        composeRule.onNodeWithText("正在获取线路…").assertIsDisplayed()
        composeRule.runOnIdle { loading.value = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("美国线路（当前）").assertIsFocused()
    }

    @Test
    fun missingPinnedLineFallsBackToAnAvailableFocusTarget() {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines,
                    pinnedUrl = "https://removed.example.com",
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("香港线路（当前）").assertIsFocused()
    }

    @Test
    fun selectingLineInvokesCallback() {
        var selected: LineOption? = null
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines,
                    pinnedUrl = null,
                    onSelectLine = { selected = it },
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule
            .onNodeWithText("香港线路")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue("选中线路应把该线路交给回调", selected?.baseUrl == "https://hk.example.com")
    }

    @Test
    fun loadingStateShowsHint() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = null,
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = true,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithText("正在获取线路…").assertIsDisplayed()
    }

    @Test
    fun failedStateShowsHints() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = null,
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false,
                    failed = true,
                )
            }
        }

        composeRule.onNodeWithText("线路列表获取失败").assertIsDisplayed()
        composeRule.onNodeWithText("将沿用当前服务器地址").assertIsDisplayed()
        composeRule.onNodeWithText("重试").assertIsDisplayed()
        composeRule.onNodeWithText("取消").assertIsDisplayed()
    }

    @Test
    fun failedStateRetryIsReachable() {
        var retries = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = null,
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false,
                    failed = true,
                    onRetry = { retries++ },
                )
            }
        }

        composeRule.onNodeWithText("重试").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertTrue("失败态应提供可执行的重试动作", retries == 1) }
    }

    @Test
    fun longNamesAtDoubleFontSizeLeaveTheHttpStatusFullyReadable() {
        val longName = "这是一条名称很长的大陆备用线路".repeat(10)
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    NovumLinePickerPanel(
                        lines = listOf(LineOption("http://line.example", longName, "line.example", Long.MAX_VALUE, true)),
                        pinnedUrl = null, onSelectLine = {}, loading = false, failed = false,
                    )
                }
            }
        }
        // clickable 行合并子文本；精确测量需读取未合并的 Text，避免拿到长名称的布局结果。
        val name = composeRule.onNodeWithText(longName, useUnmergedTree = true).assertIsDisplayed()
        val status = composeRule.onNodeWithText("HTTP · 需确认", useUnmergedTree = true).assertIsDisplayed()
        val nameLayouts = mutableListOf<TextLayoutResult>()
        val statusLayouts = mutableListOf<TextLayoutResult>()
        name.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(nameLayouts) }
        status.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(statusLayouts) }
        composeRule.runOnIdle {
            assertTrue(nameLayouts.single().hasVisualOverflow)
            val layout = statusLayouts.single()
            assertEquals("HTTP · 需确认", layout.layoutInput.text.text)
            assertTrue("状态不能被长名称挤压：size=${layout.size}, constraints=${layout.layoutInput.constraints}, " +
                "lines=${layout.lineCount}, widthOverflow=${layout.didOverflowWidth}, heightOverflow=${layout.didOverflowHeight}, " +
                "font=${layout.layoutInput.style.fontSize}, density=${layout.layoutInput.density}", !layout.hasVisualOverflow)
        }
        assertTrue(name.fetchSemanticsNode().boundsInRoot.right <= status.fetchSemanticsNode().boundsInRoot.left)
    }

    @Test
    fun doubleFontSizeAlsoKeepsTheApiLatencyCompleteBesideLongNames() {
        val longName = "这是一条名称很长的大陆主线路".repeat(10)
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    NovumLinePickerPanel(
                        lines = listOf(LineOption("https://line.example", longName, "line.example", 180L)),
                        pinnedUrl = null, onSelectLine = {}, loading = false, failed = false,
                    )
                }
            }
        }
        val name = composeRule.onNodeWithText(longName, useUnmergedTree = true).assertIsDisplayed()
        val status = composeRule.onNodeWithText("API 180 ms", useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        status.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        composeRule.runOnIdle {
            assertEquals("API 180 ms", layouts.single().layoutInput.text.text)
            assertTrue("API 延迟应完整显示", !layouts.single().hasVisualOverflow)
        }
        assertTrue(name.fetchSemanticsNode().boundsInRoot.right <= status.fetchSemanticsNode().boundsInRoot.left)
    }
}
