package com.novum.tv.ui.screen.player

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import com.novum.tv.testing.RepoPaths
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.VideoSpec
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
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
class PlayerSettingsDrawerFocusTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tabStripKeepsHorizontalFocusNavigationWithoutOverflowGlyphs() {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    PlayerSettingsDrawer(
                        visible = true,
                        initialTab = DrawerTab.Episodes,
                        onTabsFocusChanged = {},
                        watchPartyAvailable = true,
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = emptyList(),
                        textTracks = emptyList(),
                        passthrough = false,
                        plan = PlaybackPlan(
                            url = "https://example.test/video",
                            method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(),
                            subtitleTracks = emptyList(),
                            subtitles = emptyList(),
                            durationMs = null,
                            startPositionMs = 0,
                        ),
                        title = "Playback drawer test",
                        subtitle = "",
                        audioLabel = "",
                        subtitleLabel = "",
                        onSelectAudio = {},
                        onSelectText = {},
                        onTogglePassthrough = {},
                        versions = listOf(MediaVersionOption("v1", label = "Version 1"), MediaVersionOption("v2", label = "Version 2")),
                        playbackSettings = AppSettings(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("选集").assertIsFocused()
        composeRule.onNodeWithText("‹").assertDoesNotExist()
        composeRule.onNodeWithText("›").assertDoesNotExist()

        listOf("选集" to "版本", "版本" to "简介", "简介" to "字幕", "字幕" to "弹幕",
            "弹幕" to "同播", "同播" to "音轨", "音轨" to "信息", "信息" to "播放").forEach { (from, to) ->
            press(from, NativeKeyEvent.KEYCODE_DPAD_RIGHT)
            composeRule.onNodeWithText(to).assertIsFocused()
        }
    }

    @Test
    fun drawerKeepsFocusInsideUntilClosedAndAllowsTabToContentNavigation() {
        val drawerVisible = mutableStateOf(true)
        val controlsFocus = FocusRequester()
        var tabsFocused = false
        composeRule.setContent {
            NovumTheme {
                // 与 PlayerStage 的 Back 交接时序一致：隐藏抽屉后等一帧再交还焦点。
                LaunchedEffect(drawerVisible.value) {
                    if (!drawerVisible.value) {
                        withFrameNanos { }
                        controlsFocus.requestFocus()
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    // 模拟抽屉后方仍可聚焦的控制条。首个 tab 按左不能逃回它。
                    Text(
                        text = "outside controls",
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(160.dp)
                            .fillMaxHeight()
                            .focusRequester(controlsFocus)
                            .focusable(),
                    )
                    PlayerSettingsDrawer(
                        visible = drawerVisible.value,
                        initialTab = DrawerTab.Episodes,
                        onTabsFocusChanged = { tabsFocused = it },
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = emptyList(),
                        textTracks = emptyList(),
                        passthrough = false,
                        plan = PlaybackPlan(
                            url = "https://example.test/video",
                            method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(),
                            subtitleTracks = emptyList(),
                            subtitles = emptyList(),
                            durationMs = null,
                            startPositionMs = 0,
                        ),
                        subtitle = "",
                        audioLabel = "",
                        subtitleLabel = "",
                        onSelectAudio = {},
                        onSelectText = {},
                        onTogglePassthrough = {},
                        episodes = listOf(
                            Episode(
                                id = "episode-100",
                                title = "test episode",
                                seasonIndex = 1,
                                index = 100,
                                played = false,
                                progressMs = 0,
                                runtimeMinutes = null,
                                imageUrl = null,
                                overview = null,
                            ),
                        ),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("选集").assertIsFocused()
        composeRule.onNodeWithText("章节").assertDoesNotExist()

        press("选集", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        composeRule.onNodeWithText("选集").assertIsFocused()
        composeRule.onNodeWithText("outside controls").assertIsNotFocused()

        // onExit 只取消离开整块抽屉；不能把 tab 行到内容区的移动一起取消。
        press("选集", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("S01E100 · test episode").assertIsFocused()

        press("S01E100 · test episode", NativeKeyEvent.KEYCODE_DPAD_UP)
        // 宽内容行向上会按几何位置选一个 tab，不要求恰好回到第一个 tab。
        composeRule.runOnIdle { assertTrue("内容区按上应返回 tab 行", tabsFocused) }
        composeRule.onNodeWithText("S01E100 · test episode").assertIsNotFocused()
        composeRule.onNodeWithText("outside controls").assertIsNotFocused()

        composeRule.runOnIdle { drawerVisible.value = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("outside controls").assertIsFocused()
    }

    @Test
    fun reopeningBeforeTheExitAnimationEndsReselectsTheInitialTabAndReclaimsFocus() {
        val drawerVisible = mutableStateOf(true)
        val controlsFocus = FocusRequester()
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NovumTheme {
                LaunchedEffect(drawerVisible.value) {
                    if (!drawerVisible.value) {
                        withFrameNanos { }
                        controlsFocus.requestFocus()
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    NovumButton(
                        onClick = { drawerVisible.value = true },
                        modifier = Modifier.align(Alignment.CenterStart).focusRequester(controlsFocus),
                    ) { Text("outside settings") }
                    PlayerSettingsDrawer(
                        visible = drawerVisible.value, initialTab = DrawerTab.Episodes,
                        onClose = { drawerVisible.value = false }, onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = listOf(TrackOption("en", "English", true)),
                        textTracks = emptyList(), passthrough = false,
                        plan = PlaybackPlan(
                            "https://example.test/video", PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), null, 0L,
                        ),
                        subtitle = "", audioLabel = "", subtitleLabel = "",
                        onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("选集").assertIsFocused()
        val audio = composeRule.onNode(hasText("音轨") and hasClickAction())
        audio.performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitForIdle()
        audio.assertIsFocused().assertIsSelected()
        composeRule.onNodeWithText("English").assertExists()

        audio.performKeyPress(ComposeKeyEvent(
            NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0),
        ))
        // This is deliberately shorter than the 220ms exit animation. The
        // original composition and selected audio page must still be alive.
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("player-settings-drawer").assertExists()
        composeRule.onNodeWithText("English").assertExists()
        composeRule.onNodeWithText("outside settings").assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("选集").assertIsFocused().assertIsSelected()
        audio.assertIsNotSelected()
        composeRule.onNodeWithText("English").assertDoesNotExist()
        composeRule.onNodeWithText("outside settings").assertIsNotFocused()
    }

    @Test
    fun subtitleAdjustmentsUseOnlyTheirRightControlsAndKeepTrackRowsSelectable() {
        val delay = mutableStateOf(0L)
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    PlayerSettingsDrawer(
                        visible = true, initialTab = DrawerTab.Subtitle, onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd), audioTracks = emptyList(),
                        textTracks = listOf(
                            TrackOption(id = "zh", label = "中文字幕", codec = "ass", selected = true),
                            TrackOption(id = "en", label = "English", codec = "srt", selected = false),
                        ),
                        passthrough = false,
                        plan = PlaybackPlan(
                            url = "https://example.test/video", method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                            durationMs = null, startPositionMs = 0,
                        ),
                        subtitle = "", audioLabel = "", subtitleLabel = "",
                        onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                        subtitleDelayMs = delay.value, onSubtitleDelayChanged = { delay.value = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val control = composeRule.onNodeWithContentDescription("字幕延迟")
        control.performSemanticsAction(SemanticsActions.RequestFocus)
        control.assertIsFocused()
        val label = composeRule.onNodeWithText("字幕延迟").fetchSemanticsNode().config
        assertFalse(label.contains(SemanticsActions.RequestFocus))
        assertFalse(label.contains(SemanticsActions.OnClick))
        control.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT, 0)))
        control.assertIsFocused()
        composeRule.runOnIdle { assertEquals(0L, delay.value) }
        control.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT, 0)))
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(100L, delay.value) }
        control.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0)))
        composeRule.onNodeWithContentDescription("字幕字号").assertIsFocused()
        // 真正的字幕轨仍然整行可选择，不因调节行拆分而改变。
        composeRule.onNodeWithText("English").performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
    }

    @Test
    fun qualityTabKeepsPlaybackStatsWithoutNetworkDiagnosticsAtLargeFontSize() {
        var tabsFocused = false
        val stats = PlayerLiveStats().apply {
            videoWidth = 3840; videoHeight = 2160; displayMode = "3840×2160 @ 60Hz"
            audioOutput = "PCM"
        }
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlayerSettingsDrawer(
                            visible = true, initialTab = DrawerTab.Quality, onTabsFocusChanged = { tabsFocused = it },
                            modifier = Modifier.align(Alignment.CenterEnd), audioTracks = emptyList(), textTracks = emptyList(),
                            passthrough = false,
                            plan = PlaybackPlan(
                                url = "https://example.test/video", method = PlayMethod.DirectPlay,
                                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                                durationMs = null, startPositionMs = 0,
                                videoSpec = VideoSpec(3840, 2160, "HEVC", 30_000_000, 23.976f, "HDR10", "MKV", "EAC3", 6),
                                lineLabel = "不应展示的媒体线路",
                            ),
                            subtitle = "Direct Play", audioLabel = "Chinese", subtitleLabel = "ASS",
                            onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                            liveStats = stats,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("3840×2160").assertExists()
        composeRule.onNodeWithText("所选线路").assertDoesNotExist()
        composeRule.onNodeWithText("不应展示的媒体线路").assertDoesNotExist()
        composeRule.onNodeWithText("实际媒体出口").assertDoesNotExist()
        composeRule.onNodeWithText("实时网速").assertDoesNotExist()
        composeRule.onNodeWithText("传输期间平均").assertDoesNotExist()
        composeRule.onNodeWithText("测试当前媒体速度").assertDoesNotExist()
        composeRule.onNodeWithText("取消测速").assertDoesNotExist()
        press("信息", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.runOnIdle { assertTrue("只读信息页滚动时焦点应保留在固定页签", tabsFocused) }
        composeRule.onNodeWithText("信息").assertIsFocused()
    }

    @Test
    fun qualityTabOmitsRowsWithoutAvailableValuesInsteadOfShowingUnknownPlaceholders() {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    PlayerSettingsDrawer(
                        visible = true,
                        initialTab = DrawerTab.Quality,
                        onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = emptyList(),
                        textTracks = emptyList(),
                        passthrough = false,
                        plan = PlaybackPlan(
                            url = "https://example.test/video",
                            method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(),
                            subtitleTracks = emptyList(),
                            subtitles = emptyList(),
                            durationMs = null,
                            startPositionMs = 0,
                        ),
                        subtitle = "",
                        audioLabel = "",
                        subtitleLabel = "",
                        onSelectAudio = {},
                        onSelectText = {},
                        onTogglePassthrough = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("未知").assertDoesNotExist()
        composeRule.onNodeWithText("SDR").assertExists()
    }

    @Test
    fun informationAndTrackNamesWrapCompletelyAtLargeFontScale() {
        val audioName = "Commentary · Dolby TrueHD Atmos 7.1 · Director and cinematographer discussion · Extended collector edition"
        val subtitleName = "Chinese-English bilingual · Full dialogue, song lyrics and signs · Extended collector edition subtitle"
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlayerSettingsDrawer(
                            visible = true, initialTab = DrawerTab.Quality, onTabsFocusChanged = {},
                            modifier = Modifier.align(Alignment.CenterEnd),
                            audioTracks = listOf(TrackOption("0:0", audioName, true)),
                            textTracks = emptyList(), passthrough = false,
                            plan = PlaybackPlan(
                                url = "https://example.test/video", method = PlayMethod.DirectPlay,
                                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                                durationMs = null, startPositionMs = 0,
                            ),
                            subtitle = "Direct Play", audioLabel = audioName, subtitleLabel = subtitleName,
                            onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFullText(audioName)
        assertFullText(subtitleName)
        composeRule.onNode(hasText("音轨") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFullText(audioName)
        composeRule.onNodeWithText(audioName).performScrollTo()
        composeRule.waitForIdle()
        saveStressPreview("player-audio-large-font.png")
    }

    @Test
    fun longLocalSubtitleNameWrapsWithoutRemovingItsDistinguishingSuffix() {
        val subtitleName = "Chinese-English bilingual · Full dialogue, song lyrics and signs · Extended collector edition subtitle"
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlayerSettingsDrawer(
                            visible = true, initialTab = DrawerTab.Subtitle, onTabsFocusChanged = {},
                            modifier = Modifier.align(Alignment.CenterEnd), audioTracks = emptyList(),
                            textTracks = listOf(TrackOption("0:0", subtitleName, selected = true, language = "zh")),
                            passthrough = false,
                            plan = PlaybackPlan(
                                url = "https://example.test/video", method = PlayMethod.DirectPlay,
                                audioTracks = emptyList(),
                                subtitleTracks = listOf(com.novum.tv.model.TrackOption(7, subtitleName, "zh")),
                                subtitles = emptyList(), durationMs = null, startPositionMs = 0,
                                mediaSourceId = "version",
                            ),
                            subtitle = "", audioLabel = "", subtitleLabel = "",
                            onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFullText(subtitleName)
        saveStressPreview("player-subtitle-large-font.png")
    }

    @Test
    fun timelineTimeRowFitsScaledTextWithoutCuttingTheGlyphs() {
        val focused = mutableStateOf(true)
        val position = mutableLongStateOf(3_723_000L)
        val duration = mutableLongStateOf(7_384_000L)
        val buffered = mutableLongStateOf(4_000_000L)
        val requester = FocusRequester()
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    PlayerProgressBar(
                        position = position, duration = duration, buffered = buffered, scrubTarget = null,
                        interactive = true, focused = focused.value, requester = requester, onFocusChanged = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertFullText("1:02:03")
        assertFullText("-1:01:01")
        val shownTrackBounds = composeRule.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot
        composeRule.runOnIdle { focused.value = false }
        composeRule.waitForIdle()
        assertFullText("1:02:03")
        assertFullText("-1:01:01")
        assertEquals(shownTrackBounds, composeRule.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot)
        composeRule.runOnIdle { focused.value = true }
        composeRule.waitForIdle()
        assertFullText("1:02:03")
        assertFullText("-1:01:01")
        saveStressPreview("player-timeline-large-font.png")
        for ((ms, current, remaining) in listOf(
            Triple(3_595_000L, "59:55", "-1:03:09"),
            Triple(3_605_000L, "1:00:05", "-1:02:59"),
            Triple(3_785_000L, "1:03:05", "-59:59"),
        )) {
            composeRule.runOnIdle { position.longValue = ms }
            assertFullText(current)
            assertFullText(remaining)
            assertEquals(shownTrackBounds, composeRule.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot)
        }
    }

    private fun saveStressPreview(filename: String) {
        val output = RepoPaths.root.resolve(".workbuddy/player-layout/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun assertFullText(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        composeRule.runOnIdle {
            assertEquals(1, layouts.size)
            assertFalse("Player text must remain fully readable: $text", layouts.single().hasVisualOverflow)
            assertFalse(layouts.single().isLineEllipsized(layouts.single().lineCount - 1))
        }
    }

    private fun press(text: String, keyCode: Int) {
        composeRule.onNodeWithText(text).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, keyCode, 0)),
        )
        composeRule.waitForIdle()
    }
}
