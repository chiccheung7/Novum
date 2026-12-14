package com.novum.tv.ui.screen.player

import android.content.Context
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class PlayerModalCompletionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun naturalCompletionWaitsUntilTheExitAlertIsDismissed() = withStage { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.finish() }
        settle()
        assertEquals(0, completed())
        assertEquals(0, advanced())
        dismissExitAlert()
        assertEquals(1, completed())
        assertEquals(0, advanced())
    }

    @Test fun outroMarkerWaitsUntilTheExitAlertIsDismissed() = withStage(outroStartMs = 50_000L) { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.positionMs = 51_000L }
        settle()
        assertEquals(0, completed())
        assertEquals(0, advanced())
        dismissExitAlert()
        assertEquals(1, completed())
    }

    @Test fun automaticNextEpisodeCannotReplaceTheOpenExitAlert() = withStage(nextEpisodeId = "next") { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.positionMs = 56_000L }
        settle()
        assertEquals(0, completed())
        assertEquals(0, advanced())
        dismissExitAlert()
        assertEquals(1, advanced())
    }

    @Test fun nextEpisodeButtonRemainsAvailableDuringTheSilentAutoNextWindow() = withStage(nextEpisodeId = "next") { player, _, _ ->
        compose.runOnIdle { player.positionMs = 48_000L }
        settle()
        compose.onNodeWithText("下一集").assertExists()
        compose.onNodeWithText("10 秒后自动播放").assertDoesNotExist()
    }

    private fun withStage(
        outroStartMs: Long? = null,
        nextEpisodeId: String? = null,
        test: (ClockPlayer, () -> Int, () -> Int) -> Unit,
    ) {
        val base = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        val plan = PlaybackPlan("https://fixture.example/video", PlayMethod.DirectPlay,
            emptyList(), emptyList(), emptyList(), 60_000L, 0L)
        base.setMediaItem(buildMediaItem(plan, subtitlesEnabled = true))
        val player = ClockPlayer(base)
        val mounted = mutableStateOf(true)
        var completions = 0
        var advances = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        plan = plan, videoAspectRatio = null, title = "Modal completion", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        outroStartMs = outroStartMs, nextEpisodeId = nextEpisodeId,
                        onOpenEpisode = { _, _, _ -> advances++ }, onExit = {},
                        onPlaybackCompleted = { completions++ },
                        audioPassthrough = false, onSetPassthrough = {},
                    )
                }
            }
            settle()
            test(player, { completions }, { advances })
        } finally {
            compose.runOnIdle { mounted.value = false }
            settle()
            base.release()
        }
    }

    private fun openExitAlert() {
        repeat(2) {
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0)))
            settle()
        }
        compose.onNodeWithText("取消").assertIsFocused()
    }

    private fun dismissExitAlert() {
        compose.onNodeWithText("取消").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(640)
        compose.waitForIdle()
        // Dialog composition can be dispatched after the first clock advance.
        // Give its post-frame initial-focus handoff a frame in the new window.
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
    }

    /** A real surface/listener delegate with a deterministic timeline and no decoder or I/O. */
    private class ClockPlayer(base: Player) : ForwardingPlayer(base) {
        var positionMs = 1_000L
        private var state = Player.STATE_READY
        private val listeners = mutableSetOf<Player.Listener>()
        override fun getCurrentPosition(): Long = positionMs
        override fun getBufferedPosition(): Long = positionMs
        override fun getPlaybackState(): Int = state
        override fun getPlayWhenReady(): Boolean = true
        override fun isPlaying(): Boolean = state == Player.STATE_READY
        override fun addListener(listener: Player.Listener) { listeners += listener; super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { listeners -= listener; super.removeListener(listener) }
        fun finish() {
            positionMs = 60_000L
            state = Player.STATE_ENDED
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
        }
    }
}
