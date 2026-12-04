package com.novum.tv.ui.screen.player

import android.content.Context
import android.os.Looper
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.player.NativeBackendUnavailableException
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerNativeBackendFailureUiTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun timedOutNativeBackendCanBeReplacedWithoutCodecOrServerFallbackOrStaleFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val native = ErrorSource(ExoPlayer.Builder(context).build())
        val media3 = ErrorSource(ExoPlayer.Builder(context).build())
        val plan = PlaybackPlan(
            url = "https://fixture.example/video", method = PlayMethod.DirectPlay,
            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
            durationMs = 240_000, startPositionMs = 1_000,
            fallbackUrl = "https://fixture.example/transcode", fallbackMethod = PlayMethod.Transcode,
            effectivePlaybackMode = PlaybackMode.Auto,
        )
        val continuity = PlaybackContinuity()
        val tracks = EngineTrackContinuity()
        val checkpoints = PlaybackCheckpoints()
        continuity.replace(native)
        native.setMediaItem(buildMediaItem(continuity.playbackPlan(plan), true), 92_000L)
        native.playWhenReady = false
        continuity.onPlaybackIntent(native, false)
        val active = mutableStateOf<Player>(native)
        val mounted = mutableStateOf(true)
        var subtitleRecoveries = 0
        var localEngineRecoveries = 0
        var serverRecoveries = 0
        var genericFailures = 0
        var nativeFailures = 0
        var media3Selections = 0
        var exits = 0
        val timeout = PlaybackException(
            "worker unavailable",
            NativeBackendUnavailableException(NativeBackendUnavailableException.Reason.Timeout),
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = active.value,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {},
                        onRememberTrack = { _, _ -> },
                        plan = plan,
                        videoAspectRatio = null, title = "Native worker timeout", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null, onOpenEpisode = { _, _, _ -> },
                        onExit = { exits++ }, onMethodChanged = {},
                        onRequestTranscode = { serverRecoveries++ },
                        onRequestLocalDirect = { serverRecoveries++ },
                        onRetryPlayback = { _, _ -> serverRecoveries++ },
                        onRetryNextLine = { serverRecoveries++ },
                        onSubtitleSwitchFailed = { subtitleRecoveries++; true },
                        onTryLocalEngine = { localEngineRecoveries++; true },
                        onPlaybackFailed = { genericFailures++ },
                        onNativeBackendFailed = { checkpoint ->
                            nativeFailures++
                            checkpoints.save(checkpoint)
                            // The real screen must capture before Stage clears the item.
                            continuity.prepareReplacement(tracks::capture)
                        },
                        onUseMedia3 = { position ->
                            media3Selections++
                            assertEquals(92_000L, position)
                            continuity.prepareReplacement(tracks::capture)
                            continuity.replace(media3)
                            val inherited = continuity.playbackPlan(plan)
                            media3.setMediaItem(buildMediaItem(inherited, true), continuity.startPosition(inherited))
                            active.value = media3
                        },
                        audioPassthrough = false, onSetPassthrough = {},
                    )
                }
            }
            settle()
            val retiredListeners = native.listeners.toList()
            composeRule.runOnIdle { native.fail(timeout) }
            settle()
            composeRule.onNodeWithText("播放内核响应超时，重试将使用 Media3 继续播放").assertExists()
            val retry = composeRule.onNode(hasText("重试") and hasAnyAncestor(isDialog()))
            val back = composeRule.onNode(hasText("返回") and hasAnyAncestor(isDialog()))
            retry.assertIsFocused()
            back.assertExists()
            for (key in listOf(NativeKeyEvent.KEYCODE_DPAD_UP, NativeKeyEvent.KEYCODE_DPAD_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT)) {
                press("重试", key)
                retry.assertIsFocused()
            }
            press("重试", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
            back.assertIsFocused()
            for (key in listOf(NativeKeyEvent.KEYCODE_DPAD_UP, NativeKeyEvent.KEYCODE_DPAD_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT)) {
                press("返回", key)
                back.assertIsFocused()
            }
            press("返回", NativeKeyEvent.KEYCODE_DPAD_LEFT)
            retry.assertIsFocused()
            composeRule.onAllNodesWithText("设备不支持该编码", substring = true).assertCountEquals(0)
            composeRule.onAllNodesWithText("换线路重试").assertCountEquals(0)
            composeRule.runOnIdle {
                assertEquals(0, subtitleRecoveries)
                assertEquals(0, localEngineRecoveries)
                assertEquals(0, serverRecoveries)
                assertEquals(0, genericFailures)
                assertEquals(1, nativeFailures)
                assertEquals(92_000L, checkpoints.latest?.positionMs)
                assertNull(native.currentMediaItem)
            }
            retry.performSemanticsAction(SemanticsActions.OnClick)
            settle()
            composeRule.onAllNodesWithText("播放内核暂无法响应").assertCountEquals(0)
            composeRule.onAllNodesWithText("返回").assertCountEquals(0)
            composeRule.runOnIdle {
                assertEquals(1, media3Selections)
                assertEquals(92_000L, media3.mediaPositionMs())
                assertFalse(media3.playWhenReady)
                // A retired native callback can arrive after the new player is mounted.
                native.setMediaItem(buildMediaItem(plan, true), 92_000L)
                retiredListeners.forEach { it.onPlayerError(timeout) }
            }
            settle()
            composeRule.onAllNodesWithText("返回").assertCountEquals(0)
            composeRule.runOnIdle {
                assertEquals(1, nativeFailures)
                assertEquals(0, subtitleRecoveries + localEngineRecoveries + serverRecoveries)
                assertEquals(0, exits)
            }
        } finally {
            composeRule.runOnIdle { mounted.value = false }
            settle()
            native.release()
            media3.release()
        }
    }

    @Test
    fun genericFailureRetriesTheSavedPlanAndAttemptAndBackReturnsWithoutExitConfirmation() {
        val player = ErrorSource(ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build(), suppressPrepare = true)
        val plan = PlaybackPlan(
            url = "https://fixture.example/unsupported", method = PlayMethod.DirectPlay,
            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
            durationMs = 240_000, startPositionMs = 0,
            effectivePlaybackMode = PlaybackMode.LocalDirect,
        )
        player.setMediaItem(buildMediaItem(plan, true), 55_000L)
        val firstItem = player.currentMediaItem
        player.playWhenReady = false
        val attempt = mutableStateOf(0)
        val mounted = mutableStateOf(true)
        var retries = 0
        var exits = 0
        val failure = PlaybackException("unsupported", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player,
                        plan = plan,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        videoAspectRatio = null, title = "Unsupported stream", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null, onOpenEpisode = { _, _, _ -> }, onExit = { exits++ },
                        onMethodChanged = {}, onRequestTranscode = { error("Local-only failure requested transcode") },
                        audioPassthrough = false, onSetPassthrough = {},
                        playbackAttempt = attempt.value,
                        onRetryFailedPlayback = { savedPosition, savedPlan ->
                            retries++
                            assertEquals(55_000L, savedPosition)
                            assertEquals(plan, savedPlan)
                            // Same plan and URL still produce an explicit new media item
                            // and attempt, exactly as the screen's reload effect does.
                            player.setMediaItem(buildMediaItem(savedPlan, true), savedPosition)
                            player.prepare()
                            attempt.value++
                        },
                    )
                }
            }
            settle()
            composeRule.runOnIdle { player.fail(failure) }
            settle()
            composeRule.onNodeWithText("无法播放此片源").assertExists()
            composeRule.onNodeWithText("重试").assertIsFocused()
            composeRule.onNodeWithText("返回").assertExists()
            composeRule.onNodeWithText("重试").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            composeRule.runOnIdle {
                assertEquals(1, retries)
                assertEquals(1, player.prepareCalls)
                assertEquals(1, attempt.value)
                assertEquals(55_000L, player.currentPosition)
                assertFalse(player.playWhenReady)
                assertNotSame("A retry owns a new item identity", firstItem, player.currentMediaItem)
                assertEquals("Same URL and metadata may still compare equal", firstItem, player.currentMediaItem)
            }
            composeRule.onAllNodesWithText("无法播放此片源").assertCountEquals(0)
            composeRule.runOnIdle { player.fail(failure) }
            settle()
            press("重试", NativeKeyEvent.KEYCODE_BACK)
            composeRule.runOnIdle { assertEquals(1, exits) }
            composeRule.onAllNodesWithText("退出播放？").assertCountEquals(0)
        } finally {
            composeRule.runOnIdle { mounted.value = false }
            settle()
            player.release()
        }
    }

    @Test
    fun selectingTheCurrentEngineIsANoopAndUnrelatedEditsKeepSessionRecoveryPrivate() {
        val saved = AppSettings(playerEngine = PlayerEngineType.Mpv)
        val shown = saved.copy(playerEngine = PlayerEngineType.Media3)
        assertNull(playbackSettingsChange(saved, PlayerEngineType.Media3, shown))
        val modeEdit = playbackSettingsChange(saved, PlayerEngineType.Media3,
            shown.copy(playbackMode = PlaybackMode.ForceTranscode))!!
        assertFalse(modeEdit.engineChanged)
        assertEquals(PlayerEngineType.Mpv, modeEdit.persisted.playerEngine)
        assertEquals(PlaybackMode.ForceTranscode, modeEdit.persisted.playbackMode)
        val qualityEdit = playbackSettingsChange(saved, PlayerEngineType.Media3,
            shown.copy(mpvHighQuality = true))!!
        assertFalse(qualityEdit.engineChanged)
        assertEquals(PlayerEngineType.Mpv, qualityEdit.persisted.playerEngine)
        assertEquals(true, qualityEdit.persisted.mpvHighQuality)
        val engineEdit = playbackSettingsChange(saved, PlayerEngineType.Media3,
            shown.copy(playerEngine = PlayerEngineType.LibVlc))!!
        assertEquals(true, engineEdit.engineChanged)
        assertEquals(PlayerEngineType.LibVlc, engineEdit.persisted.playerEngine)
    }

    @Test
    fun automaticNextWaitsForPlaybackAndDrawerClosureAndRejectsAnOutroBeforeTheIntro() {
        val player = ErrorSource(ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build())
        val plan = PlaybackPlan(
            url = "https://fixture.example/episode", method = PlayMethod.DirectPlay,
            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
            durationMs = 240_000, startPositionMs = 110_000,
        )
        player.setMediaItem(buildMediaItem(plan, true), 110_000L)
        player.playWhenReady = false
        player.setState(Player.STATE_READY)
        val intro = mutableStateOf(120_000L)
        val mounted = mutableStateOf(true)
        var opened = 0
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player, plan = plan,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        videoAspectRatio = null, title = "Auto next", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = "next", onOpenEpisode = { _, _, finished -> assertEquals(true, finished); opened++ },
                        onExit = {}, onMethodChanged = {}, onRequestTranscode = {},
                        audioPassthrough = false, onSetPassthrough = {},
                        introEndMs = intro.value, outroStartMs = 100_000L,
                        playbackSettings = AppSettings(autoSkipIntro = false),
                    )
                }
            }
            settle()
            composeRule.runOnIdle { assertEquals(0, opened); player.play() }
            settle()
            composeRule.runOnIdle {
                assertEquals("An outro before the intro must not replace the episode", 0, opened)
                player.pause()
                player.setState(Player.STATE_ENDED)
                intro.value = 20_000L
            }
            settle()
            composeRule.runOnIdle {
                assertEquals("Paused playback must not advance, including an end reached by seeking", 0, opened)
                player.setState(Player.STATE_READY)
            }
            composeRule.onNodeWithContentDescription("播放设置").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            composeRule.runOnIdle { player.play() }
            settle()
            composeRule.runOnIdle { assertEquals("An open drawer must not be removed by auto next", 0, opened) }
            composeRule.onRoot().performKeyPress(ComposeKeyEvent(
                NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0),
            ))
            settle()
            composeRule.runOnIdle { assertEquals(1, opened) }
        } finally {
            composeRule.runOnIdle { mounted.value = false }
            settle()
            player.release()
        }
    }

    @Test
    fun markedOutroFinishesANonSeekableTranscodeWithoutRequestingAnEndStream() {
        val player = ErrorSource(ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build())
        val plan = PlaybackPlan(
            url = "https://fixture.example/transcode", method = PlayMethod.Transcode,
            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
            durationMs = 240_000, startPositionMs = 110_000,
        )
        player.setMediaItem(buildMediaItem(plan, true), 110_000L)
        player.playWhenReady = true
        player.setState(Player.STATE_READY)
        val mounted = mutableStateOf(true)
        var completed = 0
        var rebuilt = 0
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player, plan = plan,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        videoAspectRatio = null, title = "Transcoded outro", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        nextEpisodeId = null, onOpenEpisode = { _, _, _ -> error("No next episode exists") },
                        onExit = { error("Marked outro must report finished") },
                        onPlaybackCompleted = { completed++ },
                        onRebuildServerStream = { rebuilt++ },
                        onMethodChanged = {}, onRequestTranscode = {},
                        audioPassthrough = false, onSetPassthrough = {},
                        outroStartMs = 100_000L,
                    )
                }
            }
            settle()
            composeRule.runOnIdle { assertEquals(1, completed); assertEquals(0, rebuilt) }
            composeRule.mainClock.advanceTimeBy(2_000)
            composeRule.runOnIdle { assertEquals("Finish is one-shot", 1, completed); assertEquals(0, rebuilt) }
        } finally {
            composeRule.runOnIdle { mounted.value = false }
            settle()
            player.release()
        }
    }

    private fun press(label: String, key: Int) {
        val node = composeRule.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        node.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)))
        // Back may remove the dialog window on key-down. Its old semantic node
        // must not be fetched again merely to deliver the corresponding key-up.
        if (key != NativeKeyEvent.KEYCODE_BACK) {
            node.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)))
        }
        settle()
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitForIdle()
    }

    /** Real Player behavior with an injectable native error; no network or native decoder. */
    private class ErrorSource(player: ExoPlayer, private val suppressPrepare: Boolean = false) : ForwardingPlayer(player) {
        val listeners = mutableSetOf<Player.Listener>()
        private var forcedState: Int? = null
        override fun getPlaybackState(): Int = forcedState ?: super.getPlaybackState()
        fun setState(state: Int) {
            forcedState = state
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
        }
        var prepareCalls = 0
        override fun prepare() {
            prepareCalls++
            if (!suppressPrepare) super.prepare()
        }
        override fun addListener(listener: Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }
        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }
        fun fail(error: PlaybackException) = listeners.toList().forEach { it.onPlayerError(error) }
    }
}
