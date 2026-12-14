package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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

    @Test fun versionAndDanmakuToolsDispatchOnlyTheChosenAction() = withStage {
        openTool("版本")
        compose.onNodeWithText("测试作品 · 1080p").assertIsFocused()
        choose("测试作品 · 1080p", "版本")
        assertTrue(versions.isEmpty())
        openTool("版本")
        choose("测试作品 · 4K", "版本")
        assertEquals(listOf("uhd"), versions)

        openTool("弹幕")
        compose.onNodeWithText("已关闭").assertIsDisplayed()
        choose("显示弹幕", "弹幕")
        openTool("弹幕")
        compose.onNodeWithText("已开启").assertIsDisplayed()
        choose("显示弹幕", "弹幕")
        assertEquals(listOf(true, false), danmuChanges)
        assertTrue(remembered.isEmpty())
    }

    private fun openTool(label: String) {
        compose.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
        settle()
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

    private fun withStage(test: (TrackPlayer) -> Unit) {
        val player = TrackPlayer(ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build())
        val mounted = mutableStateOf(true)
        val danmu = mutableStateOf(DanmuSession())
        val actions = DanmuActions(
            setEnabled = { enabled ->
                danmuChanges += enabled
                danmu.value = danmu.value.copy(config = danmu.value.config.copy(enabled = enabled))
            },
            updateConfig = {}, adjustOffset = {}, resetOffset = {}, retry = {}, searchAnime = {},
            openAnime = {}, selectEpisode = {}, closeSearch = {}, useAutoMatch = {},
        )
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player, audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {},
                        onRememberTrack = { track, isText -> remembered += track.id to isText },
                        plan = PlaybackPlan("https://fixture.invalid/video", PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), 240_000L, 0L, mediaSourceId = "hd"),
                        videoAspectRatio = null, title = "测试作品", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null, onOpenEpisode = { _, _, _ -> }, onExit = {},
                        audioPassthrough = false, onSetPassthrough = {},
                        versions = listOf(MediaVersionOption("hd", resolution = "1080p"),
                            MediaVersionOption("uhd", resolution = "4K")),
                        onSelectVersion = { versions += it }, danmu = danmu.value, danmuActions = actions,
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
        val audio = TrackGroup("audio", format("原声", MimeTypes.AUDIO_AAC), format("导演评论", MimeTypes.AUDIO_AC3))
        val text = TrackGroup("text", format("简体中文", MimeTypes.APPLICATION_SUBRIP),
            format("中英双语", MimeTypes.APPLICATION_SUBRIP))
        private val listeners = mutableSetOf<Player.Listener>()
        private var params = TrackSelectionParameters.Builder().build()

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

        private fun format(label: String, mime: String) = Format.Builder().setSampleMimeType(mime).setLabel(label).build()
    }
}
