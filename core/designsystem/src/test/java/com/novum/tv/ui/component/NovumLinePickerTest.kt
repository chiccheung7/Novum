package com.novum.tv.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertCountEquals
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performScrollTo
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.testing.RepoPaths
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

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
    fun unnamedLineUsesANumberedNameWhileKeepingItsAddressOutOfTheNormalList() {
        val url = "https://line.example/emby"
        var selected: LineOption? = null
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = listOf(LineOption(url, "", "line.example/emby", 20L)),
                    pinnedUrl = url,
                    onSelectLine = { selected = it },
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithText("线路 1").assertIsDisplayed().performClick()
        composeRule.onAllNodesWithText(url, substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("line.example", substring = true).assertCountEquals(0)
        composeRule.runOnIdle {
            assertEquals(url, selected?.baseUrl)
            assertEquals("线路 1", selected?.displayName)
        }
    }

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
        composeRule.onNodeWithText("API 延迟 180 ms").assertIsDisplayed()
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
    fun explainsUnavailableApiLatencyWithoutCallingItVideoBandwidth() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = listOf(
                        LineOption("https://line.example", "线路 A", "line.example", Long.MAX_VALUE),
                    ),
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithText(
            "暂未测得 API 响应时间，按服务端顺序显示。API 延迟不代表视频带宽。",
        ).assertIsDisplayed()
    }

    @Test
    fun automaticModeFocusesAndMarksTheActualSelectedLineWithoutAnAutomaticRow() {
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines,
                    pinnedUrl = null,
                    currentUrl = sampleLines[1].baseUrl,
                    onSelectLine = {},
                    loading = false,
                    failed = false,
                )
            }
        }

        composeRule.onNodeWithContentDescription("美国线路（当前）").assertIsDisplayed().assertIsSelected().assertIsFocused()
        composeRule.onNodeWithContentDescription("香港线路").assertIsNotSelected()
        composeRule.onAllNodesWithText("自动选择线路").assertCountEquals(0)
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

        composeRule.onNodeWithContentDescription("香港线路").assertIsFocused().assertIsNotSelected()
    }

    @Test
    fun manualSelectionPersistsOnlyAfterConfirmingARealLine() {
        var selections = 0
        var selected: LineOption? = sampleLines[1]
        val pinned = mutableStateOf<String?>(sampleLines[1].baseUrl)
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = sampleLines, pinnedUrl = pinned.value,
                    onSelectLine = { selected = it; selections++; pinned.value = it?.baseUrl },
                    loading = false, failed = false, currentUrl = sampleLines[0].baseUrl,
                )
            }
        }
        composeRule.onNodeWithContentDescription("美国线路（当前）").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("香港线路").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(0, selections)
            assertEquals(sampleLines[1], selected)
            assertEquals(sampleLines[1].baseUrl, pinned.value)
        }
        composeRule.onNodeWithContentDescription("香港线路")
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(1, selections)
            assertEquals(sampleLines[0], selected)
        }
        composeRule.onNodeWithContentDescription("香港线路（当前）").assertIsSelected().assertIsFocused()
        composeRule.onNodeWithContentDescription("美国线路").assertIsNotSelected()
    }

    @Test
    @Suppress("DEPRECATION") // Exercise duplicate platform Back delivery after Compose already handled it.
    fun closingAutomaticModeAfterMovingFocusDoesNotPinALine() {
        var selections = 0
        var dismissals = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerDialog(
                    lines = sampleLines,
                    pinnedUrl = null,
                    currentUrl = sampleLines[0].baseUrl,
                    onSelectLine = { selections++ },
                    loading = false, failed = false,
                    onDismiss = { dismissals++ },
                )
            }
        }
        composeRule.onNodeWithContentDescription("香港线路（当前）").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("美国线路").assertIsFocused().assertIsNotSelected()
        composeRule.onNodeWithContentDescription("香港线路（当前）").assertIsSelected()
        composeRule.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
        composeRule.runOnIdle { assertEquals(0, selections); assertEquals(1, dismissals) }
    }

    @Test
    fun unresolvedAutomaticChoiceFocusesARealEligibleLineWithoutInventingTheCurrentLine() {
        val blocked = LineOption("http://unapproved.example", "待确认线路", "unapproved.example", 1L, true)
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = listOf(blocked) + sampleLines,
                    pinnedUrl = null,
                    onSelectLine = {},
                    loading = false, failed = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("香港线路").assertIsFocused().assertIsNotSelected()
        composeRule.onNodeWithContentDescription("美国线路").assertIsNotSelected()
        composeRule.onNodeWithContentDescription("待确认线路").assertIsNotSelected()
        composeRule.onAllNodesWithText("自动选择线路").assertCountEquals(0)
    }

    @Test
    fun failedDiscoveryKeepsThePinAndOnlyOffersRetryOrCancel() {
        var selections = 0
        var dismissals = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerPanel(
                    lines = null, pinnedUrl = sampleLines[1].baseUrl,
                    onSelectLine = { selections++ },
                    loading = false, failed = true,
                    onDismiss = { dismissals++ },
                )
            }
        }
        composeRule.onAllNodesWithText("自动选择线路").assertCountEquals(0)
        composeRule.onNodeWithText("取消")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(0, selections); assertEquals(1, dismissals) }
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
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleShowsTheSelectedLongLineAndCanChooseAnotherRealLine() {
        val longName = "香港主线路 · 高码率媒体专用线路 · 带备用国际出口"
        val lines = List(12) { index ->
            LineOption("https://line$index.example", if (index == 11) longName else "线路 $index", "line$index.example", 188)
        }
        var selected: LineOption? = null
        composeRule.setContent {
            NovumTheme {
                NovumFocusScrollTuning {
                    NovumLinePickerDialog(lines, lines.last().baseUrl,
                        onSelectLine = { selected = it },
                        loading = false, failed = false, onDismiss = {})
                }
            }
        }
        saveDialogPreview("line-selection-800x450.png")
        val selectedRow = composeRule.onNodeWithContentDescription("$longName（当前）")
            .assertIsFocused().assertIsDisplayed()
        val rowBounds = selectedRow.fetchSemanticsNode().boundsInRoot
        val window = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("The complete focused border stays inside the dialog padding",
            rowBounds.top >= window.top + 27f && rowBounds.bottom <= window.bottom - 27f)
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(longName, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        composeRule.runOnIdle { assertTrue("The realistic long line name fits two lines", !layouts.single().hasVisualOverflow) }
        composeRule.onAllNodesWithText("自动选择线路").assertCountEquals(0)
        composeRule.onNodeWithContentDescription("线路 0").performScrollTo()
            .assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(lines[0], selected) }
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleLoadingKeepsCancelVisibleAndFocused() {
        var dismissals = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerDialog(null, "https://stale.example", {}, loading = true,
                    failed = false, onDismiss = { dismissals++ })
            }
        }
        composeRule.onNodeWithText("选择线路").assertIsDisplayed()
        composeRule.onNodeWithText("正在获取线路…").assertIsDisplayed()
        composeRule.onNodeWithText("取消").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleFailureKeepsBothRecoveryActionsClearOfTheBorderAndEachOther() {
        var dismissals = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerDialog(null, "https://stale.example", {}, loading = false,
                    failed = true, onDismiss = { dismissals++ })
            }
        }
        saveDialogPreview("line-failed-800x450.png")
        composeRule.onNodeWithText("线路列表获取失败").assertIsDisplayed()
        composeRule.onNodeWithText("将沿用当前服务器地址").assertIsDisplayed()
        val retry = composeRule.onNode(hasText("重试") and hasClickAction()).assertIsFocused().assertIsDisplayed()
        val cancel = composeRule.onNode(hasText("取消") and hasClickAction()).assertIsDisplayed()
        val retryBounds = retry.fetchSemanticsNode().boundsInRoot
        val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        assertTrue("Scaling either action leaves a gap", cancelBounds.left - retryBounds.right > retryBounds.width * 0.1f)
        val window = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("Action scaling has bottom clearance", retryBounds.bottom + retryBounds.height * 0.05f < window.bottom - 27f)
        retry.performKeyInput { pressKey(Key.DirectionRight) }
        cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleExposesTheCompleteLongLineWithoutSelectingIt() {
        val name = "完整线路名称与很长的服务商说明".repeat(20)
        val line = LineOption("http://line.example/path", name, "line.example", Long.MAX_VALUE, true)
        var selections = 0
        composeRule.setContent {
            NovumTheme {
                NovumLinePickerDialog(listOf(line), line.baseUrl, { selections++ },
                    loading = false, failed = false, onDismiss = {})
            }
        }
        composeRule.onNodeWithText("HTTP · 需确认").assertIsDisplayed()
        composeRule.onNodeWithText("查看完整线路").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        val body = composeRule.onNodeWithText("$name\n\n${line.baseUrl}\n\nHTTP · 需确认")
        val layouts = mutableListOf<TextLayoutResult>()
        body.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        composeRule.runOnIdle {
            assertTrue("The full name is laid out, with scrolling rather than ellipsis", !layouts.single().hasVisualOverflow)
            assertEquals(0, selections)
        }
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, Float.MAX_VALUE) }
        composeRule.onNodeWithText("关闭").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithContentDescription("$name（当前）").assertIsFocused()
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
        val status = composeRule.onNodeWithText("API 延迟 180 ms", useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        status.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        composeRule.runOnIdle {
            assertEquals("API 延迟 180 ms", layouts.single().layoutInput.text.text)
            assertTrue("API 延迟应完整显示", !layouts.single().hasVisualOverflow)
        }
        assertTrue(name.fetchSemanticsNode().boundsInRoot.right <= status.fetchSemanticsNode().boundsInRoot.left)
    }

    private fun saveDialogPreview(filename: String) {
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        val output = RepoPaths.root.resolve(".workbuddy/dialog-layout/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        composeRule.runOnIdle {
            val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView
            val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(35, 42, 54))
            decor.draw(canvas)
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }
}
