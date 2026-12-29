package com.novum.tv.ui.screen.player

import android.content.Context
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerOsdTrackSelectionTest {
    @get:Rule val compose = createComposeRule()
    private val remembered = mutableListOf<Pair<String, Boolean>>()
    private val versions = mutableListOf<String>()
    private val danmuChanges = mutableListOf<Boolean>()
    private val danmuSearches = mutableListOf<String>()

    @Test fun pickingTracksAndTurningSubtitlesOffOnlyChangesTheRequestedTrackType() = withStage { player ->
        openTool("字幕")
        compose.onNodeWithText("简体中文").assertIsFocused()
        choose("中英双语", "字幕")
        compose.runOnIdle {
            assertEquals(listOf(1), player.trackSelectionParameters.overrides[player.text]?.trackIndices)
            assertEquals(listOf("1:1" to true), remembered)
        }

        openTool("音轨")
        compose.onNodeWithText("原声").assertIsFocused()
        choose("导演评论", "音轨")
        compose.runOnIdle {
            val selected = player.trackSelectionParameters.overrides
            assertEquals(listOf(1), selected[player.audio]?.trackIndices)
            assertEquals(listOf(1), selected[player.text]?.trackIndices)
            assertEquals(listOf("1:1" to true, "0:1" to false), remembered)
        }

        openTool("字幕")
        compose.onNodeWithText("中英双语").assertIsFocused()
        choose("关闭字幕", "字幕")
        compose.runOnIdle {
            val params = player.trackSelectionParameters
            assertTrue(C.TRACK_TYPE_TEXT in params.disabledTrackTypes)
            assertNull(params.overrides[player.text])
            assertEquals(listOf(1), params.overrides[player.audio]?.trackIndices)
            assertEquals(TEXT_OFF_ID to true, remembered.last())
        }

        openTool("字幕")
        compose.onNodeWithText("关闭字幕").assertIsFocused()
        choose("简体中文", "字幕")
        compose.runOnIdle {
            val params = player.trackSelectionParameters
            assertFalse(C.TRACK_TYPE_TEXT in params.disabledTrackTypes)
            assertEquals(listOf(0), params.overrides[player.text]?.trackIndices)
            assertEquals(listOf(1), params.overrides[player.audio]?.trackIndices)
            assertEquals(listOf("1:1" to true, "0:1" to false, TEXT_OFF_ID to true, "1:0" to true), remembered)
        }
    }

    @Test fun insertedTrackReusingTheFocusedFormatIdKeepsFocusAndSelectsTheNewIndex() = withStage { player ->
        openTool("音轨")
        compose.onNodeWithText("原声").assertIsFocused()
            .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        settle()
        compose.onNodeWithText("导演评论").assertIsFocused()
        compose.runOnIdle {
            player.replaceAudio("配音", "原声", "导演评论") { if (it == "配音") "导演评论" else it }
        }
        settle()
        compose.onNodeWithText("导演评论").assertIsDisplayed().assertIsFocused()
        choose("导演评论", "音轨")
        compose.runOnIdle {
            assertEquals(listOf(2), player.trackSelectionParameters.overrides[player.audio]?.trackIndices)
            assertEquals(listOf("0:2" to false), remembered)
        }
    }

    @Test fun removingTheFocusedTrackReturnsToTheActiveOneWithoutMakingASelection() = withStage { player ->
        openTool("音轨")
        compose.onNodeWithText("原声").assertIsFocused()
            .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        settle()
        compose.onNodeWithText("导演评论").assertIsFocused()
        compose.runOnIdle { player.replaceAudio("原声") }
        settle()
        compose.onNodeWithText("原声").assertIsSelected().assertIsFocused()
        assertTrue(remembered.isEmpty())
    }

    @Test fun versionAndDanmakuToolsDispatchOnlyTheChosenAction() = withStage {
        openTool("版本")
        compose.onNodeWithText("测试作品 · 1080p").assertIsFocused()
        choose("测试作品 · 1080p", "版本")
        assertTrue(versions.isEmpty())
        openTool("版本")
        choose("测试作品 · 4K", "版本")
        assertEquals(listOf("uhd"), versions)

        openTool("弹幕")
        compose.onNodeWithContentDescription("显示弹幕").assertIsFocused().assertIsOff()
            .performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithContentDescription("弹幕").assertIsFocused()
        openTool("弹幕")
        compose.onNodeWithContentDescription("显示弹幕").assertIsFocused().assertIsOn()
            .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT)))
        settle()
        compose.onNodeWithContentDescription("弹幕").assertIsFocused()
        assertEquals(listOf(true, false), danmuChanges)
        assertTrue(remembered.isEmpty())
    }

    @Test fun lineRetryMovesFocusFromPassthroughToDelayAndDoesNotStealItBack() = withStage {
        openTool("音轨")
        compose.onNodeWithText("音频设置").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        val toggle = compose.onNodeWithContentDescription("音频直通（杜比 / DTS）")
        val delay = compose.onNodeWithContentDescription("音频延迟")
        toggle.assertIsEnabled().assertIsFocused()
        compose.runOnIdle { lineRetryPosition.value = 0L }
        settle()
        toggle.assertIsNotEnabled()
        delay.assertIsFocused()
        compose.runOnIdle { lineRetryPosition.value = null }
        settle()
        toggle.assertIsEnabled()
        delay.assertIsFocused()
    }

    private fun openDanmuSearch() {
        openTool("弹幕")
        compose.onNodeWithText("弹幕设置").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithContentDescription("弹幕开关").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithContentDescription("手动搜索").performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    @Test fun currentTitleCanBeSearchedWithoutFocusingTheKeyboard() = withStage {
        openDanmuSearch()
        compose.onNodeWithContentDescription("手动搜索").assertIsFocused().performKeyPress(
            KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)),
        )
        settle()
        compose.onNodeWithText("搜索「测试作品」").assertIsFocused().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf("测试作品"), danmuSearches)
        compose.onNodeWithText("剧集61").assertIsFocused()
    }

    @Test fun editedTitleSurvivesReturningFromResultsAndCanBeSubmittedAgain() = withStage {
        openDanmuSearch()
        val field = compose.onNodeWithContentDescription("搜索片名")
        field.performSemanticsAction(SemanticsActions.RequestFocus)
        field.performTextReplacement("另一译名")
        settle()
        field.performImeAction()
        settle()
        compose.onNodeWithText("剧集61").assertIsFocused().performKeyPress(
            KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)),
        )
        settle()
        compose.onNodeWithText("另一译名").assertExists()
        compose.onNodeWithText("搜索").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf("另一译名", "另一译名"), danmuSearches)
    }

    @Test fun danmuPopupFocusJumpsInBothDirectionsAndBackRestoresTheChosenSeries() = withStage {
        openDanmuSearch()
        val episodes = (1_000 downTo 1).map { DanmuEpisode("row-$it", "第${it}集") }
        compose.runOnIdle {
            danmu.value = danmu.value.copy(search = DanmuSearch.Episodes(results.animes[60], episodes, 932))
        }
        settle()
        fun press(label: String, code: Int) {
            compose.onNodeWithText(label).assertIsDisplayed().assertIsFocused()
                .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, code)))
            settle()
        }
        press("第68集", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        press("第78集", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        press("第68集", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        press("第67集", NativeKeyEvent.KEYCODE_BACK)
        assertEquals(results, danmu.value.search)
        press("剧集61", NativeKeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription("手动搜索").assertIsFocused()
    }

    @Test fun advancedToolPagesStayInTheAnchoredListAndRestoreEachParent() = withStage {
        fun enter(row: String) {
            compose.onNodeWithText(row).performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onNodeWithTag("player-settings-drawer").assertDoesNotExist()
            compose.onNodeWithTag("player-osd-list").assertIsDisplayed()
        }
        fun pressControl(label: String, key: Int) {
            compose.onNodeWithContentDescription(label).assertIsFocused()
                .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, key)))
            settle()
        }
        fun backFromRow(label: String) {
            compose.onNodeWithText(label).assertIsFocused()
                .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
            settle()
        }
        openTool("字幕")
        enter("字幕样式与延迟")
        compose.onNodeWithContentDescription("字幕").assertIsSelected()
        pressControl("字幕延迟", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("+100ms").assertExists()
        pressControl("字幕延迟", NativeKeyEvent.KEYCODE_BACK)
        backFromRow("字幕样式与延迟")
        compose.onNodeWithContentDescription("字幕").assertIsFocused().assertIsNotSelected()

        openTool("音轨")
        enter("音频设置")
        // A held right key from the parent must not toggle passthrough and dismiss this page.
        compose.onNodeWithContentDescription("音频直通（杜比 / DTS）").assertIsFocused().assertIsOff()
            .performKeyPress(KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT, 1)))
        settle()
        pressControl("音频直通（杜比 / DTS）", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressControl("音频延迟", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithText("-100ms").assertExists()
        pressControl("音频延迟", NativeKeyEvent.KEYCODE_BACK)
        backFromRow("音频设置")
        compose.onNodeWithContentDescription("音轨").assertIsFocused()

        openTool("弹幕")
        enter("弹幕设置")
        pressControl("弹幕开关", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription("弹幕开关").assertIsOn()
        pressControl("弹幕开关", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        pressControl("手动搜索", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription("手动搜索").assertIsOn()
        pressControl("手动搜索", NativeKeyEvent.KEYCODE_BACK)
        backFromRow("弹幕设置")
        compose.onNodeWithContentDescription("弹幕").assertIsFocused()

        openTool("更多")
        enter("高级设置")
        enter("播放")
        pressControl("自动跳过片头/片尾", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("标记片头").performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        compose.onNodeWithText("标记片头").assertIsFocused()
            .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT)))
        settle()
        pressControl("重置片头标记", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        // Deliver complete remote presses to the popup window, including one while its
        // previous list has detached and the next row has not yet acquired focus.
        val marker = compose.onNodeWithText("标记片头").assertIsFocused().fetchSemanticsNode()
        val popup = (marker.root as ViewRootForTest).view.rootView
        fun back(action: Int, repeat: Int = 0) = compose.runOnIdle {
            popup.dispatchKeyEvent(NativeKeyEvent(0L, 0L, action, NativeKeyEvent.KEYCODE_BACK, repeat))
        }
        back(NativeKeyEvent.ACTION_DOWN)
        back(NativeKeyEvent.ACTION_DOWN, repeat = 1)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("标记片头").assertIsFocused()
        back(NativeKeyEvent.ACTION_UP)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("播放").assertIsDisplayed()
        back(NativeKeyEvent.ACTION_DOWN)
        back(NativeKeyEvent.ACTION_UP)
        settle()
        compose.onNodeWithText("高级设置").assertIsFocused()
        // Returning more slowly must restore each row too, even when the same source
        // has obtained a fresh URL while a child is open.
        enter("高级设置")
        enter("播放")
        compose.runOnIdle { streamUrl.value = "https://new-line.invalid/video" }
        settle()
        pressControl("自动跳过片头/片尾", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("标记片头").assertIsFocused()
            .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT)))
        settle()
        compose.onNodeWithText("播放").assertIsDisplayed().assertIsFocused()
        back(NativeKeyEvent.ACTION_DOWN)
        back(NativeKeyEvent.ACTION_UP)
        settle()
        compose.onNodeWithText("高级设置").assertIsDisplayed().assertIsFocused()
        back(NativeKeyEvent.ACTION_DOWN)
        back(NativeKeyEvent.ACTION_UP)
        settle()
        compose.onNodeWithTag("player-osd-list").assertDoesNotExist()
        compose.onNodeWithContentDescription("更多").assertIsFocused()
        assertTrue(remembered.isEmpty())
    }

    private fun openTool(label: String) {
        compose.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithContentDescription(label).assertIsSelected()
    }

    private fun choose(label: String, tool: String) {
        compose.onNodeWithText(label).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithText(label).assertDoesNotExist()
        compose.onNodeWithContentDescription(tool).assertIsFocused()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
    }

    private val streamUrl = mutableStateOf("https://fixture.invalid/video")
    private val lineRetryPosition = mutableStateOf<Long?>(null)

    private val danmu = mutableStateOf(DanmuSession())
    private val results = DanmuSearch.Results("剧集", (1..100).map { DanmuAnime("id-$it", "剧集$it") }, 60)

    private fun withStage(test: (TrackPlayer) -> Unit) {
        val player = TrackPlayer(ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build())
        val mounted = mutableStateOf(true)
        val audioDelay = mutableStateOf(0L)
        val subtitleDelay = mutableStateOf(0L)
        val actions = DanmuActions(
            setEnabled = { enabled ->
                danmuChanges += enabled
                danmu.value = danmu.value.copy(config = danmu.value.config.copy(enabled = enabled))
            },
            updateConfig = {}, adjustOffset = {}, resetOffset = {}, retry = {},
            searchAnime = { keyword ->
                danmuSearches += keyword
                danmu.value = danmu.value.copy(search = results.copy(keyword = keyword))
            },
            openAnime = {}, selectEpisode = {}, useAutoMatch = {},
            closeSearch = {
                danmu.value = danmu.value.copy(search = if (danmu.value.search is DanmuSearch.Episodes) results else DanmuSearch.Idle)
            },
        )
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player, audioDelayMs = audioDelay.value, onAudioDelayChanged = { audioDelay.value = it },
                        subtitleDelayMs = subtitleDelay.value, onSubtitleDelayChanged = { subtitleDelay.value = it },
                        playbackSettings = AppSettings(), introEndMs = 10_000L,
                        onRememberTrack = { track, isText -> remembered += track.id to isText },
                        playbackItemId = "movie",
                        plan = PlaybackPlan(streamUrl.value, PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), 240_000L, 0L, mediaSourceId = "hd"),
                        videoAspectRatio = null, title = "测试作品", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null, onOpenEpisode = { _, _, _ -> }, onExit = {},
                        audioPassthrough = false, onSetPassthrough = {},
                        lineRetryPositionMs = lineRetryPosition.value,
                        versions = listOf(MediaVersionOption("hd", resolution = "1080p"),
                            MediaVersionOption("uhd", resolution = "4K")),
                        onSelectVersion = { versions += it }, danmu = danmu.value, danmuActions = actions,
                        danmuSearchPrefill = "测试作品",
                    )
                }
            }
            settle()
            test(player)
        } finally {
            compose.runOnIdle { mounted.value = false }
            settle()
            player.release()
        }
    }

    /** Publish the selected formats from the real Media3 overrides, without starting network I/O. */
    private class TrackPlayer(base: Player) : ForwardingPlayer(base) {
        var audio = TrackGroup("audio", format("原声", MimeTypes.AUDIO_AAC), format("导演评论", MimeTypes.AUDIO_AC3))
            private set
        val text = TrackGroup("text", format("简体中文", MimeTypes.APPLICATION_SUBRIP),
            format("中英双语", MimeTypes.APPLICATION_SUBRIP))
        private val listeners = mutableSetOf<Player.Listener>()
        private var params = TrackSelectionParameters.Builder().build()

        fun replaceAudio(vararg labels: String, formatId: (String) -> String = { it }) {
            audio = TrackGroup("audio", *labels.map {
                format(it, if (it == "导演评论") MimeTypes.AUDIO_AC3 else MimeTypes.AUDIO_AAC, formatId(it))
            }.toTypedArray())
            val updated = currentTracks
            listeners.toList().forEach { it.onTracksChanged(updated) }
        }

        override fun getCurrentTracks() = Tracks(listOf(audio, text).map { group ->
            val selected = params.overrides[group]?.trackIndices?.firstOrNull() ?: 0
            Tracks.Group(group, false, IntArray(group.length) { C.FORMAT_HANDLED },
                BooleanArray(group.length) { it == selected && group.type !in params.disabledTrackTypes })
        })

        override fun getTrackSelectionParameters() = params
        override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) {
            params = parameters
            val updated = currentTracks
            listeners.toList().forEach { it.onTracksChanged(updated) }
        }

        override fun addListener(listener: Player.Listener) { listeners.add(listener); super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { listeners.remove(listener); super.removeListener(listener) }

        private fun format(label: String, mime: String, id: String = label) =
            Format.Builder().setId(id).setSampleMimeType(mime).setLabel(label).build()
    }
}
