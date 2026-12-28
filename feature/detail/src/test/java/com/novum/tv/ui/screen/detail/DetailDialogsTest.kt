package com.novum.tv.ui.screen.detail

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.ui.component.NovumFocusScrollTuning
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class DetailDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun seasonBeyondFirstScreenIsVisibleAndFocusedOnOpen() {
        composeRule.setContent {
            NovumTheme {
                SeasonMenuDialog(
                    seasons = (1..20).map {
                        Season(id = "s$it", name = "Season $it", index = it, episodeCount = 10, unplayedCount = 1)
                    },
                    selectedSeasonId = "s20",
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.runOnUiThread {
            ShadowDialog.getLatestDialog().window!!.decorView.dispatchWindowFocusChanged(true)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第 20 季").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithText("选择季").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1129dp-h635dp-land-mdpi")
    fun fiveSeasonsRemainFullyVisibleAtBothEndsWithSmallUi() = checkFiveSeasonMenu()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun fiveSeasonsRemainFullyVisibleAtBothEndsOfTheTvMenu() = checkFiveSeasonMenu()

    @Test
    @Config(qualifiers = "w835dp-h470dp-land-mdpi")
    fun fiveSeasonsRemainFullyVisibleAtBothEndsWithMediumUi() = checkFiveSeasonMenu()

    @Test
    @Config(qualifiers = "w738dp-h415dp-land-mdpi")
    fun fiveSeasonsRemainFullyVisibleAtBothEndsWithLargeUi() = checkFiveSeasonMenu()

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun fiveSeasonsRemainFullyVisibleAtBothEndsWithLargestUi() = checkFiveSeasonMenu()

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun fiveSeasonsRemainFullyVisibleWithLargerTextAndLargestUi() = checkFiveSeasonMenu(fontScale = 1.3f)

    // 模拟 960×540dp 画布在设置中各档缩放后的空间，并沿用应用入口的滚动阈值。
    private fun checkFiveSeasonMenu(fontScale: Float = 1f) {
        var selected: String? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NovumTheme {
                    NovumFocusScrollTuning {
                        SeasonMenuDialog(
                            seasons = (1..5).map { Season("s$it", "Season $it", it, 20, unplayedCount = 10 + it) },
                            selectedSeasonId = "s1",
                            onSelect = { selected = it },
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        composeRule.runOnUiThread {
            ShadowDialog.getLatestDialog().window!!.decorView.dispatchWindowFocusChanged(true)
        }
        val list = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val clipped = mutableListOf<String>()
        fun checkEdge(index: Int) {
            val viewport = list.getUnclippedBoundsInRoot()
            val label = "第 $index 季"
            val row = composeRule.onNodeWithText(label).assertIsFocused().getUnclippedBoundsInRoot()
            if (row.top < viewport.top + 2.dp || row.bottom > viewport.bottom - 2.dp) {
                clipped += "$label 行 $row 超出了列表安全区域 $viewport"
            }
            for (text in listOf(label, "${10 + index} 集未看")) {
                val node = composeRule.onNodeWithText(text, useUnmergedTree = true)
                val bounds = node.getUnclippedBoundsInRoot()
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                if (layouts.single().hasVisualOverflow || bounds.top < viewport.top || bounds.bottom > viewport.bottom ||
                    bounds.left < viewport.left || bounds.right > viewport.right
                ) clipped += "$text 文字 $bounds 在 $viewport 内未能完整显示"
            }
        }
        for (index in 1..4) {
            composeRule.onNodeWithText("第 $index 季").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        }
        checkEdge(5)
        for (index in 5 downTo 2) {
            composeRule.onNodeWithText("第 $index 季").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        }
        checkEdge(1)
        assertTrue(clipped.joinToString("\n"), clipped.isEmpty())
        assertEquals(null, selected)
        composeRule.onNodeWithText("第 1 季").performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals("s1", selected)
    }

    @Test
    fun scrollingSeasonMenuToTheLastRowKeepsItFullyVisible() {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                SeasonMenuDialog(
                    seasons = (1..24).map {
                        Season(id = "s$it", name = "Season $it", index = it, episodeCount = 10, unplayedCount = 10)
                    },
                    selectedSeasonId = "s1",
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.runOnUiThread {
            ShadowDialog.getLatestDialog().window!!.decorView.dispatchWindowFocusChanged(true)
        }
        composeRule.waitForIdle()

        (1 until 24).forEach { previousSeason ->
            composeRule.onNodeWithText("第 $previousSeason 季").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("第 24 季").assertIsFocused().assertIsDisplayed()
        val scrollViewport = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
            .getUnclippedBoundsInRoot()
        val lastSeason = composeRule.onNodeWithText("第 24 季").getUnclippedBoundsInRoot()
        assertTrue("末季行应完整显示在列表视口内",
            lastSeason.top >= scrollViewport.top && lastSeason.bottom <= scrollViewport.bottom)
        composeRule.onNodeWithText("第 24 季").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("第 23 季").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun versionParametersExpandWithoutStartingPlaybackAndReturnToTheChosenVersion() {
        val selections = mutableListOf<String>()
        composeRule.setContent {
            NovumTheme {
                VersionDialog(
                    versions = listOf(
                        MediaVersionOption("4k", "影院版", "4K", "HDR10", "30 Mbps", width = 3840, height = 2160,
                            codec = "hevc", container = "mkv", frameRate = 23.976f, sizeBytes = 2_147_483_648L,
                            durationMs = 5_629_000, bitDepth = 10, audioDetails = listOf("Chinese · EAC3 · 6ch"),
                            subtitleDetails = listOf("Chinese · ASS")),
                        MediaVersionOption("hd", "普通版", "1080p", "SDR", "8 Mbps"),
                    ),
                    titlePrefix = "作品", selectedId = "hd", onSelect = { selections.add(it) }, onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("跟随设置").assertDoesNotExist()
        val selected = composeRule.onNodeWithText("作品 · 1080p · SDR · 8 Mbps")
        selected.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("作品 · 4K · HDR10 · 30 Mbps").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("版本参数").assertIsDisplayed()
        composeRule.onNodeWithText("3840×2160", substring = true).assertExists()
        composeRule.onNodeWithText("23.976 fps", substring = true).assertExists()
        composeRule.onNodeWithText("10 bit", substring = true).assertExists()
        composeRule.onNodeWithText("Chinese · ASS", substring = true).assertExists()
        composeRule.runOnIdle { assertTrue(selections.isEmpty()) }
        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        selected.assertIsSelected()
        composeRule.runOnIdle { assertTrue(selections.isEmpty()) }
        composeRule.onNodeWithText("作品 · 4K · HDR10 · 30 Mbps").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(listOf("4k"), selections) }
    }
}
