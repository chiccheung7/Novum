package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.novum.tv.core.error.NovumError
import com.novum.tv.data.remote.uhd.UhdSpeedMeasurement
import com.novum.tv.data.remote.uhd.UhdSpeedSample
import com.novum.tv.data.remote.uhd.UhdSpeedTransferException
import com.novum.tv.data.repository.uhd.UhdSpeedTestPhase
import com.novum.tv.data.repository.uhd.UhdSpeedTestProgress
import com.novum.tv.data.repository.uhd.UhdSpeedTestResult
import com.novum.tv.ui.LinePickerState
import com.novum.tv.ui.component.LineOption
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
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class UhdSpeedTestContentTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun selectingATestLineClearsReadingsRetainsSizeAndCanReturnToPlaybackWithoutDownloading() {
        val selected = LineOption("https://other.example", "备用线路", "", 21)
        val blocked = LineOption("http://unconfirmed.example", "未确认线路", "", Long.MAX_VALUE, true)
        val state = mutableStateOf(UhdSpeedTestState(
            selectedSizeMiB = 64,
            result = UhdSpeedTestResult("主线路", "", UhdSpeedMeasurement(64 * MIB, 500, 100.0, 105.0, 8), true, 64),
        ))
        var opens = 0
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.width(600.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    UhdSpeedTestContent(
                        state.value, onToggle = { error("No test requested") },
                        pickerState = LinePickerState(lines = listOf(selected, blocked)),
                        playbackLineName = "主线路",
                        onLoadLines = { opens++ },
                        onSelectLine = { state.value = state.value.withLine(it) },
                    )
                }
            }
        }
        val picker = composeRule.onNodeWithTag("uhd-speed-line")
        val follow = composeRule.onNode(hasText("跟随播放线路") and hasAnyAncestor(isDialog()))
        val manual = composeRule.onNode(hasText("备用线路") and hasAnyAncestor(isDialog()))
        picker.assertTextEquals("主线路").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("未确认线路").assertDoesNotExist()
        follow.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        manual.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        picker.assertTextEquals("备用线路")
        composeRule.onNodeWithTag("uhd-speed-readout").assertDoesNotExist()
        composeRule.onNodeWithTag("uhd-speed-size").assertTextEquals("64 MiB")
        composeRule.onNodeWithTag("uhd-speed-action").assertTextEquals("开始测速")
        composeRule.runOnIdle { assertEquals(selected, state.value.testLine) }
        picker.performSemanticsAction(SemanticsActions.OnClick)
        manual.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        follow.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        picker.assertTextEquals("主线路")
        composeRule.runOnIdle {
            assertEquals(2, opens)
            assertEquals(UhdSpeedTestState(selectedSizeMiB = 64), state.value)
        }
    }

    @Test
    fun selectingASizeUsesTheSharedPickerAndTheActionKeepsFocusAcrossStartAndCancel() {
        val state = mutableStateOf(UhdSpeedTestState())
        var toggles = 0
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.width(600.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    UhdSpeedTestContent(state.value, onToggle = {
                        toggles++
                        state.value = state.value.copy(running = !state.value.running, cancelled = state.value.running)
                    }, onSelectSize = { state.value = state.value.copy(selectedSizeMiB = it) })
                }
            }
        }
        composeRule.onNodeWithTag("uhd-speed-readout").assertDoesNotExist()
        composeRule.onNodeWithTag("uhd-speed-status").assertDoesNotExist()
        composeRule.onNodeWithText("计入账户流量", substring = true).assertExists()
        composeRule.onNodeWithTag("uhd-speed-size").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("64 MiB").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(64, state.value.selectedSizeMiB) }

        val action = composeRule.onNodeWithTag("uhd-speed-action")
        action.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        action.performSemanticsAction(SemanticsActions.OnClick)
        action.assertIsFocused().assertTextEquals("取消测速")
        composeRule.onNodeWithTag("uhd-speed-line").assertIsNotEnabled()
        composeRule.onNodeWithTag("uhd-speed-size").assertIsNotEnabled()
        composeRule.onNodeWithText("64 MiB").assertExists()
        action.performSemanticsAction(SemanticsActions.OnClick)
        action.assertIsFocused().assertTextEquals("重新测速")
        composeRule.runOnIdle { assertEquals(2, toggles) }
    }

    @Test
    fun runningShowsInstantSpeedAndProgressThenCompletionShowsTheAverage() {
        val state = mutableStateOf(UhdSpeedTestState(
            running = true, selectedSizeMiB = 64,
            progress = UhdSpeedTestProgress("测试线路", UhdSpeedSample(16 * MIB, 500, 8.1, 12.3, 20.0),
                UhdSpeedTestPhase.Download, 64),
        ))
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.width(600.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    UhdSpeedTestContent(state.value, {})
                }
            }
        }
        composeRule.onNodeWithTag("uhd-speed-readout").assertTextEquals("12.3")
        composeRule.onNodeWithText("实时速度").assertExists()
        composeRule.onNodeWithText("16.0 / 64 MiB").assertDoesNotExist()
        composeRule.onNodeWithText("已下载").assertDoesNotExist()
        composeRule.onNodeWithTag("uhd-speed-status").performScrollTo()
        val actionBottom = composeRule.onNodeWithTag("uhd-speed-action")
            .fetchSemanticsNode().boundsInRoot.bottom
        val statusTop = composeRule.onNodeWithTag("uhd-speed-status")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("Speed controls should precede live status and readings", actionBottom <= statusTop)
        composeRule.onNodeWithTag("uhd-speed-progress").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.25f, 0f..1f),
        ))
        composeRule.runOnIdle {
            state.value = state.value.copy(progress = UhdSpeedTestProgress("测试线路",
                UhdSpeedSample(64 * MIB, 2000, 8.1, 12.3, 20.0), UhdSpeedTestPhase.Report, 64))
        }
        composeRule.onNodeWithText("平均速度").assertExists()
        composeRule.onNodeWithTag("uhd-speed-readout").assertTextEquals("8.1")
        composeRule.onNodeWithText("Mbps").assertExists()
        composeRule.onNodeWithText("1.0 MB/s · 下载耗时 2000 ms").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = UhdSpeedTestState(selectedSizeMiB = 64,
                result = UhdSpeedTestResult("测试线路", "", UhdSpeedMeasurement(64 * MIB, 2000, 8.1, 20.0, 8), true, 64))
        }
        composeRule.onNodeWithTag("uhd-speed-readout").assertTextEquals("8.1")
        composeRule.onNodeWithText("平均速度").assertExists()
        composeRule.onNodeWithText("实时速度").assertDoesNotExist()
        composeRule.onNodeWithText("测速完成").assertDoesNotExist()
        composeRule.onNodeWithTag("uhd-speed-action").assertTextEquals("重新测速")
        composeRule.onNodeWithTag("uhd-speed-progress").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(1f, 0f..1f),
        ))
    }

    @Test
    fun cooldownAndTransferFailuresGiveSpecificAdvice() {
        val state = mutableStateOf(UhdSpeedTestState(error = NovumError.Server(429, "请在 10 秒后重试测速")))
        composeRule.setContent { NovumTheme { UhdSpeedTestContent(state.value, {}) } }
        composeRule.onNodeWithTag("uhd-speed-status").assertTextEquals("请在 10 秒后重试测速")
        composeRule.runOnIdle {
            state.value = UhdSpeedTestState(error = NovumError.Network(
                UhdSpeedTransferException(UhdSpeedTransferException.Reason.UnexpectedSize)))
        }
        composeRule.onNodeWithTag("uhd-speed-status").assertTextEquals("收到的数据量与所选测试大小不符，请检查线路")
    }

    @Test
    fun theStatusDescribesTheActiveWorkWithoutAnEndpointChecklist() {
        val state = mutableStateOf(UhdSpeedTestState(running = true))
        composeRule.setContent { NovumTheme { UhdSpeedTestContent(state.value, {}) } }
        for ((phase, expected) in listOf(
            UhdSpeedTestPhase.Route to "正在选择测速线路…",
            UhdSpeedTestPhase.Resolve to "正在连接测速线路…",
            UhdSpeedTestPhase.Session to "正在准备测速…",
            UhdSpeedTestPhase.Download to "正在下载测速数据…",
            UhdSpeedTestPhase.Report to "正在保存测速结果…",
        )) {
            composeRule.runOnIdle { state.value = state.value.copy(progress = UhdSpeedTestProgress(phase = phase)) }
            composeRule.onNodeWithTag("uhd-speed-status").assertTextEquals(expected)
        }
    }

    @Test
    fun narrowLargeTextAndWideLayoutsKeepReadoutLabelsAndActionsUnclipped() {
        val width = mutableStateOf(432.dp)
        val fontScale = mutableStateOf(1.3f)
        val state = UhdSpeedTestState(running = true, selectedSizeMiB = 100,
            progress = UhdSpeedTestProgress("测试线路", UhdSpeedSample(95 * MIB, 500, 800_000.0, 1_000_000.0, 1_000_000.0),
                UhdSpeedTestPhase.Download, 100))
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.value)) {
                NovumTheme {
                    Box(Modifier.width(width.value).fillMaxHeight()) {
                        Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
                            UhdSpeedTestContent(state, {})
                        }
                    }
                }
            }
        }
        for ((testWidth, scale) in listOf(432.dp to 1.3f, 432.dp to 2f, 900.dp to 1f)) {
            composeRule.runOnIdle { width.value = testWidth; fontScale.value = scale }
            composeRule.onNodeWithTag("uhd-speed-action").performScrollTo().assertIsDisplayed()
            for (text in listOf("正在下载测速数据…", "实时速度", "Mbps", "1000000.0", "测试大小", "100 MiB",
                "取消测速", "峰值速度", "1000000.0 Mbps")) {
                val layouts = mutableListOf<TextLayoutResult>()
                composeRule.onNodeWithText(text, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                composeRule.runOnIdle {
                    layouts.forEach { assertFalse("$text overflows at $testWidth / $scale", it.hasVisualOverflow) }
                }
            }
        }
    }

    private companion object { const val MIB = 1024L * 1024 }
}
