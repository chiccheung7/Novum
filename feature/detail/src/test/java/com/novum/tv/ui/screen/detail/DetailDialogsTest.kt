package com.novum.tv.ui.screen.detail

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.LaunchedEffect
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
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
        var plays = 0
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
                    titlePrefix = "作品", selectedId = "4k", onSelect = { plays++ }, onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("作品 · 4K · HDR10 · 30 Mbps").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("版本参数").assertIsDisplayed()
        composeRule.onNodeWithText("3840×2160", substring = true).assertExists()
        composeRule.onNodeWithText("23.976 fps", substring = true).assertExists()
        composeRule.onNodeWithText("10 bit", substring = true).assertExists()
        composeRule.onNodeWithText("Chinese · ASS", substring = true).assertExists()
        composeRule.runOnIdle { assertEquals(0, plays) }
        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("作品 · 4K · HDR10 · 30 Mbps").assertIsFocused()
    }
}
