package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerBackNavigationTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun visibleControlsCloseBeforeTheSecondBackShowsExitConfirmationAndHeldBackDoesNotSkipLayers() = withStage {
        composeRule.onNodeWithContentDescription("播放").assertIsFocused()
        composeRule.onNodeWithContentDescription("后退5秒").assertExists()
        composeRule.onNodeWithContentDescription("播放").assertExists()
        composeRule.onNodeWithContentDescription("快进10秒").assertExists()
        for (tool in listOf("字幕", "音轨", "弹幕", "版本", "更多")) {
            composeRule.onNodeWithContentDescription(tool).assertExists()
        }
        composeRule.onNodeWithContentDescription("倍速").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("画面比例").assertDoesNotExist()
        composeRule.onAllNodesWithText("设置").assertCountEquals(0)
        composeRule.onAllNodesWithText("倍速").assertCountEquals(0)
        composeRule.onAllNodesWithText("画面比例").assertCountEquals(0)
        composeRule.onAllNodesWithText("播放设置").assertCountEquals(0)
        composeRule.onNodeWithContentDescription("播放").assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp)
        composeRule.onNodeWithContentDescription("后退5秒").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithContentDescription("快进10秒").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithContentDescription("更多").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithText("5").assertExists()
        composeRule.onNodeWithText("10").assertExists()
        composeRule.onNodeWithText("1.0×").assertDoesNotExist()
        savePreview("player-controls.png")
        key(NativeKeyEvent.KEYCODE_BACK)
        // A held remote button must not count as another deliberate Back press.
        key(NativeKeyEvent.KEYCODE_BACK, repeatCount = 1)
        key(NativeKeyEvent.KEYCODE_BACK, action = NativeKeyEvent.ACTION_UP)
        composeRule.onAllNodesWithText("退出播放？").assertCountEquals(0)

        press(NativeKeyEvent.KEYCODE_BACK)
        composeRule.onNodeWithText("退出播放？").assertExists()
        composeRule.onNodeWithText("取消").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(0, exits)
    }

    @Test fun playbackIntentCanBePausedBeforePlaybackBecomesReady() = withStage {
        composeRule.runOnIdle {
            player.play()
            assertFalse("The idle player has not started rendering", player.isPlaying)
        }
        settle()
        composeRule.onNodeWithContentDescription("暂停").assertIsFocused()
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        key(NativeKeyEvent.KEYCODE_DPAD_CENTER, action = NativeKeyEvent.ACTION_UP)
        composeRule.runOnIdle { assertFalse(player.playWhenReady) }
        composeRule.onNodeWithContentDescription("播放").assertIsFocused()
    }

    @Test fun hiddenControlsKeepOnlyPlaybackAndSeekActionsAvailable() = withStage {
        composeRule.runOnIdle { player.play() }
        settle()
        press(NativeKeyEvent.KEYCODE_BACK)

        composeRule.onNodeWithContentDescription("暂停").assertExists()
        composeRule.onNodeWithContentDescription("后退5秒").assertIsEnabled()
        composeRule.onNodeWithContentDescription("快进10秒").assertIsEnabled()
        composeRule.onAllNodesWithContentDescription("画面比例").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("更多").assertCountEquals(0)

        composeRule.onNodeWithContentDescription("暂停")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertFalse("Hidden playback action remains intentionally usable", player.playWhenReady) }
        composeRule.onNodeWithContentDescription("快进10秒")
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun controlsRemainReadableAtDoubleFontSizeAndShowIndependentSeekSteps() = withStage(fontScale = 2f, seekBackStepSeconds = 30, seekForwardStepSeconds = 15) {
        composeRule.onNodeWithContentDescription("播放").assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp)
        composeRule.onNodeWithContentDescription("后退30秒").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithContentDescription("快进15秒").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithContentDescription("更多").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithText("30").assertExists()
        composeRule.onNodeWithText("15").assertExists()
        composeRule.onNodeWithText("1.0×").assertDoesNotExist()
        composeRule.onAllNodesWithText("设置").assertCountEquals(0)
        composeRule.onAllNodesWithText("播放设置").assertCountEquals(0)
        savePreview("player-controls-v020-large-font.png")

        // This UI fixture intentionally has no prepared media timeline; seek behavior is
        // covered by SeekStepTest and PlayerTimelineTest.
        composeRule.onNodeWithContentDescription("快进15秒").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("后退30秒").performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun playbackPeekFromHiddenControlsAlsoClosesBeforeExitWithoutChangingPlaybackIntent() = withStage {
        press(NativeKeyEvent.KEYCODE_BACK)
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertTrue(player.playWhenReady) }

        press(NativeKeyEvent.KEYCODE_BACK)
        composeRule.onAllNodesWithText("退出播放？").assertCountEquals(0)
        composeRule.runOnIdle { assertTrue("Hiding controls must not pause or resume playback", player.playWhenReady) }

        press(NativeKeyEvent.KEYCODE_BACK)
        composeRule.onNodeWithText("退出播放？").assertExists()
        assertEquals(0, exits)
    }

    @Test fun systemBackClosesTheSettingsDrawerThenControlsThenAsksBeforeExiting() = withStage {
        press(NativeKeyEvent.KEYCODE_MENU)
        composeRule.onNodeWithText("选集").assertIsFocused()

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
        composeRule.onAllNodesWithText("退出播放？").assertCountEquals(0)

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onAllNodesWithText("退出播放？").assertCountEquals(0)

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onNodeWithText("退出播放？").assertExists()
        composeRule.onNodeWithText("退出", substring = false).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(1, exits)
    }

    @Test fun moreOpensValueListsAndRestoresTheInvokingRowAndIcon() = withStage {
        openTool("更多")
        composeRule.onNodeWithText("播放倍速").assertIsFocused()
        for (item in listOf("字幕", "音轨", "版本", "弹幕", "播放信息")) {
            composeRule.onNodeWithText(item).assertDoesNotExist()
        }
        clickRow("画面比例")
        composeRule.onNodeWithText("默认").assertIsFocused()
        popupKey("默认", NativeKeyEvent.KEYCODE_BACK)
        composeRule.onNodeWithText("画面比例").assertIsFocused()
        popupKey("画面比例", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
        openTool("更多")
        popupKey("播放倍速", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.onNodeWithText("1.0×").assertIsFocused()
        clickRow("1.5×")
        composeRule.runOnIdle { assertEquals(1.5f, player.playbackParameters.speed) }
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
        openTool("更多")
        clickRow("播放倍速")
        composeRule.onNodeWithText("1.5×").assertIsFocused()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onNodeWithText("播放倍速").assertIsFocused()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
    }

    @Test fun selectedAspectAndBothSeekStepsRemainIndependentAcrossReopen() = withStage {
        openTool("更多")
        clickRow("画面比例")
        clickRow("裁剪")
        openTool("更多")
        clickRow("画面比例")
        composeRule.onNodeWithText("裁剪").assertIsFocused()
        popupKey("裁剪", NativeKeyEvent.KEYCODE_BACK)
        clickRow("快退步长")
        clickRow("30 秒")
        composeRule.onNodeWithContentDescription("后退30秒").assertExists()
        composeRule.onNodeWithContentDescription("快进10秒").assertExists()
        openTool("更多")
        clickRow("快进步长")
        clickRow("15 秒")
        composeRule.onNodeWithText("30").assertExists()
        composeRule.onNodeWithText("15").assertExists()
        composeRule.onNodeWithContentDescription("快进15秒").assertExists()
        composeRule.onNodeWithContentDescription("后退30秒").assertExists()
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
    }

    @Test fun moreDoesNotDuplicateTrackTabsOrPlaybackInfoInsideAdvancedSettings() = withStage {
        openTool("更多")
        clickRow("高级设置")
        composeRule.onNodeWithTag("player-settings-drawer").assertDoesNotExist()
        composeRule.onNodeWithText("简介").assertIsFocused()
        for (label in listOf("字幕", "音轨", "弹幕", "版本", "信息")) {
            composeRule.onNodeWithText(label).assertDoesNotExist()
        }
        clickRow("简介")
        composeRule.onNodeWithTag("player-osd-list").assertExists()
        composeRule.onNodeWithText("暂无简介").assertExists()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        settle()
        composeRule.onNodeWithText("简介").assertIsFocused()
        popupKey("简介", NativeKeyEvent.KEYCODE_BACK)
        composeRule.onNodeWithText("高级设置").assertIsFocused()
        popupKey("高级设置", NativeKeyEvent.KEYCODE_BACK)
        composeRule.onNodeWithContentDescription("更多").assertIsFocused()
    }

    @Test fun unavailableQuickListsAlwaysHaveAFocusableWayOut() = withStage {
        for (label in listOf("字幕", "音轨", "弹幕", "版本")) {
            openTool(label)
            composeRule.onNodeWithText("没有可用选项").assertExists()
            composeRule.onNodeWithText("关闭").assertIsFocused()
            popupKey("关闭", NativeKeyEvent.KEYCODE_BACK)
            composeRule.onNodeWithContentDescription(label).assertIsFocused()
        }
        composeRule.onNodeWithText("退出播放？").assertDoesNotExist()
    }

    private fun openTool(label: String) {
        composeRule.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun clickRow(label: String) {
        composeRule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun popupKey(label: String, code: Int) {
        composeRule.onNodeWithText(label).performKeyPress(ComposeKeyEvent(NativeKeyEvent(0, 0, NativeKeyEvent.ACTION_DOWN, code, 0)))
        settle()
    }

    private lateinit var player: ExoPlayer
    private lateinit var dispatcher: OnBackPressedDispatcher
    private lateinit var rootView: android.view.View
    private var exits = 0

    private fun withStage(
        fontScale: Float = 1f,
        seekBackStepSeconds: Int = 5,
        seekForwardStepSeconds: Int = 10,
        test: () -> Unit,
    ) {
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        val mounted = mutableStateOf(true)
        val backStep = mutableStateOf(seekBackStepSeconds)
        val forwardStep = mutableStateOf(seekForwardStepSeconds)
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                rootView = LocalView.current.rootView
                dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {},
                        onRememberTrack = { _, _ -> },
                        plan = PlaybackPlan(
                            url = "https://fixture.example/video", method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                            durationMs = 240_000, startPositionMs = 0,
                        ),
                        videoAspectRatio = null, title = "Back navigation", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null,
                        onOpenEpisode = { _, _, _ -> }, onExit = { exits++ },
                        audioPassthrough = false, onSetPassthrough = {}, onRetryNextLine = {},
                        seekBackStepSeconds = backStep.value,
                        seekForwardStepSeconds = forwardStep.value,
                        onSeekBackStepSecondsChanged = { backStep.value = it },
                        onSeekForwardStepSecondsChanged = { forwardStep.value = it },
                    )
                    }
                }
            }
            settle()
            test()
        } finally {
            composeRule.runOnIdle { mounted.value = false }
            settle()
            player.release()
        }
    }

    private fun press(code: Int) {
        key(code)
    }

    private fun savePreview(filename: String) {
        val preview = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/$filename")
        assertTrue(preview.parentFile!!.isDirectory || preview.parentFile!!.mkdirs())
        composeRule.runOnIdle {
            val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(bitmap))
            preview.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }

    private fun key(code: Int, action: Int = NativeKeyEvent.ACTION_DOWN, repeatCount: Int = 0) {
        composeRule.onRoot().performKeyPress(ComposeKeyEvent(NativeKeyEvent(0, 0, action, code, repeatCount)))
        settle()
    }

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitForIdle()
    }
}
