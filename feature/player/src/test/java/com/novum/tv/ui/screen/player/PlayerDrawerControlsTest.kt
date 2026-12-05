package com.novum.tv.ui.screen.player

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.DanmuArea
import com.novum.tv.model.Episode
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.core.designsystem.R
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerDrawerControlsTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val audioDelay = mutableStateOf(0L)
    private val subtitleDelay = mutableStateOf(0L)
    private val subtitleHeight = mutableStateOf(0)
    private val subtitleWeight = mutableStateOf(1)
    private val danmu = mutableStateOf(DanmuSession(config = DanmuConfig(enabled = true)))
    private val playbackSettings = mutableStateOf(AppSettings())
    private val introEnd = mutableStateOf<Long?>(null)
    private val outroStart = mutableStateOf<Long?>(null)
    private var playbackChanges = 0
    private var drawerCloses = 0
    private var adjusting = false

    @Test
    fun informationShowsTheSystemReportSeparatelyFromTheRequestedRefreshRate() {
        val target = ModeCandidate(1, 1920, 1080, 50f)
        val reported = ModeCandidate(2, 1920, 1080, 60f)
        val stats = PlayerLiveStats().apply {
            displayMode = modeText(reported.width, reported.height, reported.refreshRate)
            displayMatchStatus = displayMatchStatus(true, 25f, target, reported)
        }
        showDrawer(DrawerTab.Quality, liveStats = stats)
        composeRule.onNodeWithText("系统报告显示模式").assertIsDisplayed()
        composeRule.onNodeWithText("1920×1080 @ 60.00 Hz").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(
            R.string.player_stats_frame_rate_match_pending, 50f, 60f,
        )).assertIsDisplayed()
        composeRule.onAllNodesWithText(composeRule.activity.getString(
            R.string.player_stats_frame_rate_match_reported, 50f,
        )).assertCountEquals(0)

        composeRule.runOnIdle {
            stats.displayMode = modeText(target.width, target.height, target.refreshRate)
            stats.displayMatchStatus = displayMatchStatus(true, 25f, target, target)
        }
        composeRule.onNodeWithText("1920×1080 @ 50.00 Hz").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(
            R.string.player_stats_frame_rate_match_reported, 50f,
        )).assertIsDisplayed()
    }

    @Test
    fun seekStepChangesWithRemoteAndKeepsItsFocusWithoutChangingThePlaybackEngine() {
        showDrawer(DrawerTab.Playback)
        focus("快进 / 快退步长")
        assertProgress("快进 / 快退步长", 0.25f, steps = 3)
        press("快进 / 快退步长", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(15, playbackSettings.value.seekStepSeconds); assertTrue(adjusting) }
        composeRule.onNodeWithContentDescription("快进 / 快退步长").assertIsFocused()
        press("快进 / 快退步长", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(10, playbackSettings.value.seekStepSeconds) }
        press("快进 / 快退步长", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(15, playbackSettings.value.seekStepSeconds) }
        composeRule.runOnIdle { playbackSettings.value = playbackSettings.value.copy(seekStepSeconds = 60) }
        press("快进 / 快退步长", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle {
            assertEquals(60, playbackSettings.value.seekStepSeconds)
            assertEquals(PlayerEngineType.Media3, playbackSettings.value.playerEngine)
        }
        composeRule.onNodeWithContentDescription("快进 / 快退步长").assertIsFocused()
        savePreview("drawer-playback.png")
    }

    @Test
    fun openingAndEndingMarkersCanBeSetAndClearedInsidePlaybackWithoutASeparateTab() {
        showDrawer(DrawerTab.Playback)
        composeRule.onAllNodesWithText("跳到目标位置", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.player_drawer_markers)).assertCountEquals(0)
        val setIntro = composeRule.activity.getString(R.string.player_marker_intro_action)
        val setOutro = composeRule.activity.getString(R.string.player_marker_outro_action)
        val clearIntro = composeRule.activity.getString(R.string.player_marker_intro_reset_description)
        val clearOutro = composeRule.activity.getString(R.string.player_marker_outro_reset_description)
        focus(setIntro)
        press(setIntro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        target(setIntro).assertIsSelected()
        focus(setOutro)
        press(setOutro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        target(setOutro).assertIsSelected()
        composeRule.runOnIdle { assertEquals(80_000L, introEnd.value); assertEquals(1_200_000L, outroStart.value) }
        assertEquals(target(setIntro).fetchSemanticsNode().boundsInRoot.top, target(clearIntro).fetchSemanticsNode().boundsInRoot.top, 0.01f)
        assertEquals(target(setOutro).fetchSemanticsNode().boundsInRoot.top, target(clearOutro).fetchSemanticsNode().boundsInRoot.top, 0.01f)
        focus(setIntro)
        press(setIntro, NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        target(clearIntro).assertIsFocused()
        press(clearIntro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        target(setIntro).assertIsNotSelected().assertIsFocused()
        target(clearIntro).assertIsNotEnabled()
        focus(setOutro)
        press(setOutro, NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        target(clearOutro).assertIsFocused()
        press(clearOutro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        target(setOutro).assertIsNotSelected().assertIsFocused()
        target(clearOutro).assertIsNotEnabled()
        composeRule.onAllNodesWithText("设为片头结束").assertCountEquals(0)
        composeRule.onAllNodesWithText("设为片尾开始").assertCountEquals(0)
        savePreview("drawer-markers.png")
    }

    @Test
    fun playbackOptionsCanBeChangedByRemoteWithoutLeavingTheDrawer() {
        showDrawer(DrawerTab.Playback)
        focus("播放内核")
        press("播放内核", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        engineOption(PlayerEngineType.Media3).assertIsFocused().assertIsSelected()
        pressEngineOption(PlayerEngineType.Media3, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressEngineOption(PlayerEngineType.Mpv, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(PlayerEngineType.Mpv, playbackSettings.value.playerEngine) }
        target("播放内核").assertIsFocused()
        focus("播放模式")
        press("播放模式", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        modeOption(PlaybackMode.LocalDirect).assertIsFocused().assertIsSelected()
        pressModeOption(PlaybackMode.LocalDirect, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressModeOption(PlaybackMode.Auto, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(PlaybackMode.Auto, playbackSettings.value.playbackMode) }
        target("播放模式").assertIsFocused()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        focus("最大直连码率")
        press("最大直连码率", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(80_000_000L, playbackSettings.value.maxStreamingBitrate) }
        composeRule.onNodeWithContentDescription("最大直连码率").assertIsFocused()
    }

    @Test
    fun engineListOpensAtTheCurrentChoiceAndRemoteNavigationDoesNotChangeIt() {
        playbackSettings.value = playbackSettings.value.copy(playerEngine = PlayerEngineType.Mpv)
        showDrawer(DrawerTab.Playback)
        focus("播放内核")
        target("播放内核").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        engineOption(PlayerEngineType.Mpv).assertIsFocused().assertIsSelected()
        engineOption(PlayerEngineType.Media3).assertIsNotSelected()
        pressEngineOption(PlayerEngineType.Mpv, NativeKeyEvent.KEYCODE_DPAD_UP)
        engineOption(PlayerEngineType.Media3).assertIsFocused().assertIsNotSelected()
        engineOption(PlayerEngineType.Mpv).assertIsSelected()
        pressEngineOption(PlayerEngineType.Media3, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        engineOption(PlayerEngineType.Mpv).assertIsFocused().assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(PlayerEngineType.Mpv, playbackSettings.value.playerEngine)
            assertEquals(0, playbackChanges)
        }
    }

    @Test
    fun engineSelectionClosesTheListRestoresFocusAndBecomesTheNextSelectedChoice() {
        showDrawer(DrawerTab.Playback)
        focus("播放内核")
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        pressEngineOption(PlayerEngineType.Media3, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressEngineOption(PlayerEngineType.Mpv, NativeKeyEvent.KEYCODE_ENTER)
        composeRule.runOnIdle {
            assertEquals(PlayerEngineType.Mpv, playbackSettings.value.playerEngine)
            assertEquals(1, playbackChanges)
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        target("播放内核").assertIsFocused().assertIsDisplayed()
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        engineOption(PlayerEngineType.Mpv).assertIsFocused().assertIsSelected()
        engineOption(PlayerEngineType.Media3).assertIsNotSelected()
    }

    @Test
    fun selectingTheCurrentEngineOrModeDoesNotReloadPlayback() {
        showDrawer(DrawerTab.Playback)
        focus("播放内核")
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        pressEngineOption(PlayerEngineType.Media3, NativeKeyEvent.KEYCODE_ENTER)
        target("播放内核").assertIsFocused()
        focus("播放模式")
        press("播放模式", NativeKeyEvent.KEYCODE_ENTER)
        pressModeOption(PlaybackMode.LocalDirect, NativeKeyEvent.KEYCODE_ENTER)
        target("播放模式").assertIsFocused()
        composeRule.runOnIdle { assertEquals(0, playbackChanges) }
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun modeListNavigationWaitsForConfirmationAndBackCancelsInline() {
        playbackSettings.value = playbackSettings.value.copy(playbackMode = PlaybackMode.Auto)
        showDrawer(DrawerTab.Playback)
        focus("播放模式")
        press("播放模式", NativeKeyEvent.KEYCODE_ENTER)
        modeOption(PlaybackMode.Auto).assertIsSelected().assertIsFocused()
        pressModeOption(PlaybackMode.Auto, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        modeOption(PlaybackMode.ForceTranscode).assertIsFocused().assertIsNotSelected()
        composeRule.runOnIdle {
            assertEquals(PlaybackMode.Auto, playbackSettings.value.playbackMode)
            assertEquals(0, playbackChanges)
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        target("播放模式").assertIsFocused()
        modeOption(PlaybackMode.ForceTranscode).assertDoesNotExist()
        press("播放模式", NativeKeyEvent.KEYCODE_ENTER)
        pressModeOption(PlaybackMode.Auto, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressModeOption(PlaybackMode.ForceTranscode, NativeKeyEvent.KEYCODE_ENTER)
        composeRule.runOnIdle {
            assertEquals(PlaybackMode.ForceTranscode, playbackSettings.value.playbackMode)
            assertEquals(false, playbackSettings.value.preferDirect)
            assertEquals(1, playbackChanges)
        }
        target("播放模式").assertIsFocused()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun automaticMarkerSkipSwitchesUseTheSharedSettingsSnapshot() {
        playbackSettings.value = playbackSettings.value.copy(autoSkipIntro = true, autoSkipOutro = false)
        showDrawer(DrawerTab.Playback)
        val intro = composeRule.activity.getString(R.string.settings_auto_skip_intro)
        val outro = composeRule.activity.getString(R.string.settings_auto_skip_outro)
        focus(intro)
        press(intro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle {
            assertEquals(false, playbackSettings.value.autoSkipIntro)
            assertEquals(false, playbackSettings.value.autoSkipOutro)
        }
        focus(outro)
        press(outro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle {
            assertEquals(false, playbackSettings.value.autoSkipIntro)
            assertEquals(true, playbackSettings.value.autoSkipOutro)
            playbackSettings.value = playbackSettings.value.copy(autoSkipIntro = true)
        }
        focus(intro)
        press(intro, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle {
            assertEquals(false, playbackSettings.value.autoSkipIntro)
            assertEquals(true, playbackSettings.value.autoSkipOutro)
            assertEquals(PlayerEngineType.Media3, playbackSettings.value.playerEngine)
        }
    }

    @Test
    fun backCancelsEngineSelectionAndRestoresTheScrollableEngineRow() {
        playbackSettings.value = playbackSettings.value.copy(playerEngine = PlayerEngineType.Mpv)
        showDrawer(DrawerTab.Playback)
        focus("播放内核")
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        pressEngineOption(PlayerEngineType.Mpv, NativeKeyEvent.KEYCODE_DPAD_UP)
        engineOption(PlayerEngineType.Media3).assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        target("播放内核").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(PlayerEngineType.Mpv, playbackSettings.value.playerEngine)
            assertEquals(0, playbackChanges)
            assertEquals(0, drawerCloses)
        }
        press("播放内核", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        target("播放模式").assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(1, drawerCloses) }
    }

    @Test
    fun engineListKeepsTheSelectedChoiceVisibleAtDoubleFontScale() {
        playbackSettings.value = playbackSettings.value.copy(playerEngine = PlayerEngineType.Mpv)
        showDrawer(DrawerTab.Playback, fontScale = 2f)
        focus("播放内核")
        press("播放内核", NativeKeyEvent.KEYCODE_ENTER)
        engineOption(PlayerEngineType.Mpv).assertIsFocused().assertIsSelected().assertIsDisplayed()
        engineOption(PlayerEngineType.Media3).assertExists()
        composeRule.onAllNodesWithText("LibVLC").assertCountEquals(0)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        savePreview("drawer-engine-list-large-font.png")
    }

    @Test
    fun mpvDecodeListOpensAtTheStoredModeAndRemoteNavigationDoesNotSave() {
        playbackSettings.value = playbackSettings.value.copy(
            playerEngine = PlayerEngineType.Mpv,
            mpvDecodeMode = MpvDecodeMode.Copy,
        )
        showDrawer(DrawerTab.Playback)
        val title = composeRule.activity.getString(R.string.settings_mpv_decode_mode)
        focus(title)
        target(title).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        decodeOption(MpvDecodeMode.Copy).assertIsFocused().assertIsSelected()
        decodeOption(MpvDecodeMode.Auto).assertIsNotSelected()
        decodeOption(MpvDecodeMode.Software).assertIsNotSelected()
        pressDecodeOption(MpvDecodeMode.Copy, NativeKeyEvent.KEYCODE_DPAD_UP)
        decodeOption(MpvDecodeMode.Auto).assertIsFocused().assertIsNotSelected()
        pressDecodeOption(MpvDecodeMode.Auto, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressDecodeOption(MpvDecodeMode.Copy, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        decodeOption(MpvDecodeMode.Software).assertIsFocused().assertIsNotSelected()
        decodeOption(MpvDecodeMode.Copy).assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(MpvDecodeMode.Copy, playbackSettings.value.mpvDecodeMode)
            assertEquals(0, playbackChanges)
        }
    }

    @Test
    fun directOutputIsAnInlineConfirmedChoiceAndDoesNotPretendGpuQualityIsActive() {
        val initial = playbackSettings.value.copy(playerEngine = PlayerEngineType.Mpv, mpvHighQuality = true, mpvDecodeMode = MpvDecodeMode.Copy)
        playbackSettings.value = initial
        showDrawer(DrawerTab.Playback)
        val title = composeRule.activity.getString(R.string.settings_mpv_video_output)
        val gpu = composeRule.activity.getString(R.string.settings_mpv_output_gpu)
        val direct = composeRule.activity.getString(R.string.settings_mpv_output_direct)
        fun option(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(hasContentDescription(title)))
        fun key(text: String, code: Int) {
            option(text).performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, code, 0)))
            option(text).performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, code, 0)))
            composeRule.waitForIdle()
        }
        focus(title)
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        option(gpu).assertIsSelected().assertIsFocused()
        key(gpu, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        option(direct).assertIsFocused().assertIsNotSelected()
        composeRule.runOnIdle { assertEquals(initial, playbackSettings.value) }
        key(direct, NativeKeyEvent.KEYCODE_ENTER)
        target(title).assertIsFocused().assertIsDisplayed()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_mpv_direct_hint), substring = true).assertExists()
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.settings_mpv_decode_mode)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.settings_mpv_high_quality)).assertCountEquals(0)
        composeRule.runOnIdle {
            assertEquals(initial.copy(mpvVideoOutput = com.novum.tv.data.settings.MpvVideoOutput.DirectExperimental), playbackSettings.value)
            assertEquals(1, playbackChanges)
        }
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        option(direct).assertIsFocused().assertIsSelected()
        key(direct, NativeKeyEvent.KEYCODE_DPAD_UP)
        key(gpu, NativeKeyEvent.KEYCODE_ENTER)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_mpv_decode_mode)).assertExists()
        composeRule.runOnIdle { assertEquals(initial, playbackSettings.value) }
    }

    @Test
    fun mpvDecodeSelectionSavesOnlyTheModeAndRestoresFocusToTheDrawerRow() {
        val initial = playbackSettings.value.copy(
            playerEngine = PlayerEngineType.Mpv,
            mpvHighQuality = true,
            seekStepSeconds = 30,
        )
        playbackSettings.value = initial
        showDrawer(DrawerTab.Playback)
        val title = composeRule.activity.getString(R.string.settings_mpv_decode_mode)
        focus(title)
        press(title, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        decodeOption(MpvDecodeMode.Auto).assertIsFocused().assertIsSelected()
        pressDecodeOption(MpvDecodeMode.Auto, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressDecodeOption(MpvDecodeMode.Copy, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressDecodeOption(MpvDecodeMode.Software, NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle {
            assertEquals(initial.copy(mpvDecodeMode = MpvDecodeMode.Software), playbackSettings.value)
            assertEquals(1, playbackChanges)
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        target(title).assertIsFocused().assertIsDisplayed()
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        decodeOption(MpvDecodeMode.Software).assertIsFocused().assertIsSelected()
        decodeOption(MpvDecodeMode.Auto).assertIsNotSelected()
    }

    @Test
    fun backCancelsMpvDecodeSelectionAndRestoresTheScrollableDrawerRow() {
        playbackSettings.value = playbackSettings.value.copy(
            playerEngine = PlayerEngineType.Mpv,
            mpvDecodeMode = MpvDecodeMode.Copy,
        )
        showDrawer(DrawerTab.Playback)
        val title = composeRule.activity.getString(R.string.settings_mpv_decode_mode)
        focus(title)
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        pressDecodeOption(MpvDecodeMode.Copy, NativeKeyEvent.KEYCODE_DPAD_DOWN)
        decodeOption(MpvDecodeMode.Software).assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        target(title).assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(MpvDecodeMode.Copy, playbackSettings.value.mpvDecodeMode)
            assertEquals(0, playbackChanges)
        }
        press(title, NativeKeyEvent.KEYCODE_ENTER)
        decodeOption(MpvDecodeMode.Copy).assertIsFocused().assertIsSelected()
    }

    @Test
    fun audioBarTracksBothDirectionsAndKeepsFocusAtTheLimits() {
        showDrawer(DrawerTab.Audio)
        focus("音频延迟")
        assertProgress("音频延迟", 0.5f)
        press("音频延迟", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(-100L, audioDelay.value); assertTrue(adjusting) }
        assertProgress("音频延迟", 0.475f)
        composeRule.onNodeWithText("-100ms").assertExists()
        composeRule.runOnIdle { audioDelay.value = 2_000L }
        press("音频延迟", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(2_000L, audioDelay.value) }
        assertProgress("音频延迟", 1f)
        composeRule.onNodeWithContentDescription("音频延迟").assertIsFocused()
        composeRule.runOnIdle { audioDelay.value = -2_000L }
        press("音频延迟", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(-2_000L, audioDelay.value) }
        assertProgress("音频延迟", 0f)
        savePreview("drawer-audio.png")
    }

    @Test
    fun subtitleBarRespectsDelayFloorAndHeightMovesInTheDisplayedDirection() {
        showDrawer(DrawerTab.Subtitle, fontScale = 1.3f)
        focus("字幕延迟")
        press("字幕延迟", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(0L, subtitleDelay.value) }
        press("字幕延迟", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(100L, subtitleDelay.value) }
        assertProgress("字幕延迟", 0.05f)
        focus("字幕高度")
        assertProgress("字幕高度", 0.5f, steps = 3)
        press("字幕高度", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(3, subtitleHeight.value) }
        assertProgress("字幕高度", 0.25f, steps = 3)
        press("字幕高度", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        press("字幕高度", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(1, subtitleHeight.value) }
        assertProgress("字幕高度", 0.75f, steps = 3)
        savePreview("drawer-subtitles-large-font.png")
    }

    @Test
    fun missingSubtitlesDisableControlsAndDanmakuOffsetKeepsItsFullRange() {
        showDrawer(DrawerTab.Subtitle, withSubtitles = false)
        composeRule.onNodeWithText("字幕开关").assertDoesNotExist()
        composeRule.onNodeWithText("字幕延迟").assertDoesNotExist()
        composeRule.onNodeWithText("字幕字号").assertDoesNotExist()
        composeRule.onNodeWithText("字幕粗细").assertDoesNotExist()
        composeRule.onNodeWithText("字幕高度").assertDoesNotExist()
        composeRule.onNodeWithText("此片源不支持字幕操作").assertExists()
        focus("弹幕")
        composeRule.onNodeWithText("弹幕").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        savePreview("drawer-danmaku.png")
        focus("时间偏移")
        assertProgress("时间偏移", 0.5f)
        press("时间偏移", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.runOnIdle { assertEquals(-100L, danmu.value.offsetMs) }
        composeRule.onNodeWithText("-0.1s").assertExists()
        composeRule.runOnIdle { danmu.value = danmu.value.copy(offsetMs = DANMU_OFFSET_LIMIT_MS) }
        press("时间偏移", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(DANMU_OFFSET_LIMIT_MS, danmu.value.offsetMs) }
        assertProgress("时间偏移", 1f)
        savePreview("drawer-danmaku-offset.png")
    }

    @Test
    fun missingAudioHidesAudioOperationsAndShowsAnExplanation() {
        showDrawer(DrawerTab.Audio, withAudioTracks = false)
        composeRule.onNodeWithText("音频直通（杜比 / DTS）").assertDoesNotExist()
        composeRule.onNodeWithText("音频延迟").assertDoesNotExist()
        composeRule.onNodeWithText("此片源不支持音轨操作").assertExists()
    }

    @Test
    fun threeChoiceRowsCycleWithOkWithoutBarsOrArrowAdjustments() {
        showDrawer(DrawerTab.Subtitle)
        focus("字幕粗细")
        composeRule.onNodeWithContentDescription("字幕粗细").assert(
            SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo),
        )
        press("字幕粗细", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(1, subtitleWeight.value) }
        press("字幕粗细", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(2, subtitleWeight.value) }
        press("字幕粗细", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(0, subtitleWeight.value) }
        savePreview("drawer-subtitle-weight.png")

        focus("弹幕")
        composeRule.onNodeWithText("弹幕").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        focus("显示区域")
        composeRule.onNodeWithContentDescription("显示区域").assert(
            SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo),
        )
        press("显示区域", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        composeRule.runOnIdle { assertEquals(DanmuArea.Half, danmu.value.config.area) }
        press("显示区域", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(DanmuArea.Full, danmu.value.config.area) }
        press("显示区域", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals(DanmuArea.Top, danmu.value.config.area) }
        composeRule.onNodeWithText("仅顶部").assertExists()
        savePreview("drawer-three-choice.png")
    }

    @Test
    fun watchedEpisodesUseAnIconInsteadOfVisibleStatusText() {
        showDrawer(DrawerTab.Episodes)
        composeRule.onNodeWithContentDescription("已看完").assertExists()
        composeRule.onAllNodesWithText("已看完").assertCountEquals(0)
        focus("S01E01")
        press("S01E01", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("S01E02").assertIsFocused()
        savePreview("drawer-watched.png")
    }

    @Test
    fun unsupportedAudioRowsAreDisabledEvenWhenMultipleTracksExist() {
        showDrawer(DrawerTab.Audio, audioOptions = listOf(
            TrackOption("0:0", "Supported audio", true),
            TrackOption("0:1", "Unsupported audio", false, supported = false),
        ))
        composeRule.onNodeWithText("Unsupported audio").assertIsNotEnabled()
    }

    private fun showDrawer(
        tab: DrawerTab,
        fontScale: Float = 1f,
        withSubtitles: Boolean = true,
        withAudioTracks: Boolean = true,
        audioOptions: List<TrackOption>? = null,
        liveStats: PlayerLiveStats? = null,
    ) {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            // 遥控器使用键盘模式；Robolectric 的窗口默认处于触摸模式。
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                NovumTheme {
                    Box(Modifier.requiredSize(1280.dp, 720.dp).background(NovumPalette.Ink)) {
                        PlayerSettingsDrawer(
                            visible = true,
                            initialTab = tab,
                            onTabsFocusChanged = {},
                            onClose = { drawerCloses++ },
                            onAdjustFocusChanged = { adjusting = it },
                            modifier = Modifier.align(Alignment.CenterEnd),
                            audioTracks = audioOptions ?: if (withAudioTracks) {
                                listOf(TrackOption("audio", "English · 6 channels", true, codec = "AC-3"))
                            } else {
                                emptyList()
                            },
                            textTracks = if (withSubtitles) listOf(
                                TrackOption(TEXT_OFF_ID, "关闭字幕", false),
                                TrackOption("text", "简体中文", true),
                            ) else emptyList(),
                            passthrough = false,
                            plan = PlaybackPlan(
                                url = "https://example.test/video", method = PlayMethod.DirectPlay,
                                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                                durationMs = null, startPositionMs = 0,
                            ),
                            subtitle = "", audioLabel = "", subtitleLabel = "",
                            liveStats = liveStats,
                            playbackSettings = playbackSettings.value.takeIf { tab == DrawerTab.Playback },
                            onPlaybackSettingsChanged = { playbackChanges++; playbackSettings.value = it },
                            onSeekStepSecondsChanged = { playbackSettings.value = playbackSettings.value.copy(seekStepSeconds = it) },
                            introEndMs = introEnd.value,
                            outroStartMs = outroStart.value,
                            onSetIntroEndMarker = { introEnd.value = 80_000L },
                            onSetOutroStartMarker = { outroStart.value = 1_200_000L },
                            onClearIntroEndMarker = { introEnd.value = null },
                            onClearOutroStartMarker = { outroStart.value = null },
                            episodes = listOf(
                                Episode("ep-1", "第一集", 1, 1, true, 0L, 45, null, overview = null),
                                Episode("ep-2", "第二集", 1, 2, false, 0L, 45, null, overview = null),
                            ),
                            onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                            audioDelayMs = audioDelay.value,
                            onAudioDelayChanged = { audioDelay.value = it },
                            subtitleDelayMs = subtitleDelay.value,
                            onSubtitleDelayChanged = { subtitleDelay.value = it },
                            subtitleOffsetLevel = subtitleHeight.value,
                            onSubtitleOffsetLevelChanged = { subtitleHeight.value = it },
                            subtitleWeight = subtitleWeight.value,
                            onSubtitleWeightChanged = { subtitleWeight.value = it },
                            danmu = danmu.value,
                            danmuActions = DanmuActions(
                                setEnabled = { enabled -> danmu.value = danmu.value.copy(config = danmu.value.config.copy(enabled = enabled)) },
                                updateConfig = { update -> danmu.value = danmu.value.copy(config = update(danmu.value.config)) },
                                adjustOffset = { delta -> danmu.value = danmu.value.copy(offsetMs = (danmu.value.offsetMs + delta).coerceIn(-DANMU_OFFSET_LIMIT_MS, DANMU_OFFSET_LIMIT_MS)) },
                                resetOffset = { danmu.value = danmu.value.copy(offsetMs = 0L) },
                                retry = {}, searchAnime = {}, openAnime = {}, selectEpisode = {}, closeSearch = {}, useAutoMatch = {},
                            ),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun focus(text: String) {
        target(text).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        target(text).assertIsFocused()
    }

    private fun press(text: String, key: Int) {
        target(text).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        target(text).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)),
        )
        composeRule.waitForIdle()
    }

    private fun assertProgress(text: String, current: Float, steps: Int = 0) {
        target(text).assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(current, 0f..1f, steps),
        ))
    }

    private fun target(text: String) = if (text in setOf("音频延迟", "字幕延迟", "字幕高度", "字幕粗细", "显示区域", "时间偏移", "最大直连码率", "快进 / 快退步长", "重置片头标记", "重置片尾标记", "自动跳过片头", "自动跳过片尾")) {
        composeRule.onNodeWithContentDescription(text)
    } else {
        composeRule.onNodeWithText(text)
    }

    private fun engineOption(engine: PlayerEngineType) = composeRule.onNode(
        hasText(composeRule.activity.getString(when (engine) {
            PlayerEngineType.Media3 -> com.novum.tv.core.designsystem.R.string.settings_player_engine_media3
            PlayerEngineType.Mpv -> com.novum.tv.core.designsystem.R.string.settings_player_engine_mpv
        })) and hasAnyAncestor(hasContentDescription(composeRule.activity.getString(R.string.settings_player_engine))),
    )

    private fun pressEngineOption(engine: PlayerEngineType, key: Int) {
        engineOption(engine).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        engineOption(engine).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)),
        )
        composeRule.waitForIdle()
    }

    private fun decodeOption(mode: MpvDecodeMode) = composeRule.onNode(
        hasText(composeRule.activity.getString(when (mode) {
            MpvDecodeMode.Auto -> R.string.settings_mpv_decode_auto
            MpvDecodeMode.Copy -> R.string.settings_mpv_decode_copy
            MpvDecodeMode.Software -> R.string.settings_mpv_decode_software
        })) and hasAnyAncestor(hasContentDescription(composeRule.activity.getString(R.string.settings_mpv_decode_mode))),
    )

    private fun modeOption(mode: PlaybackMode) = composeRule.onNode(
        hasText(composeRule.activity.getString(when (mode) {
            PlaybackMode.LocalDirect -> R.string.settings_playback_mode_local
            PlaybackMode.Auto -> R.string.settings_playback_mode_auto
            PlaybackMode.ForceTranscode -> R.string.settings_playback_mode_force
        })) and hasAnyAncestor(hasContentDescription(composeRule.activity.getString(R.string.settings_playback_mode))),
    )

    private fun pressModeOption(mode: PlaybackMode, key: Int) {
        modeOption(mode).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        modeOption(mode).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)),
        )
        composeRule.waitForIdle()
    }

    private fun pressDecodeOption(mode: MpvDecodeMode, key: Int) {
        decodeOption(mode).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        decodeOption(mode).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)),
        )
        composeRule.waitForIdle()
    }

    private fun savePreview(filename: String) {
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        composeRule.activityRule.scenario.onActivity { activity ->
            val rootView = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
                ?: activity.window.decorView
            val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(bitmap))
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }
}
