package com.novum.tv.ui.screen.player

import android.content.Context
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class PlayerModalCompletionTest {
    @get:Rule val compose = createComposeRule()

    private val season = listOf(
        Episode("current", "启程", 1, 1, false, 0L, 1, null, overview = null),
        Episode("next", "重逢", 1, 2, false, 0L, 1, null, overview = null, versions = listOf(
            MediaVersionOption("hd", resolution = "1080p"),
            MediaVersionOption("uhd", resolution = "4K"),
        )),
        Episode("manual", "远航", 1, 3, false, 0L, 1, null, overview = null),
    )
    private val seasonWithoutVersions = season.map { it.copy(versions = emptyList()) }

    @Test fun onlyTheCurrentItemMayRequestOneOutputReplacementBeforeShowingRetry() {
        val error = PlaybackException("audio", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
        val attempts = mutableListOf<Pair<PlaybackException, Long>>()
        withStage(onTryLocalFallback = { failure, position -> attempts += failure to position; true }) { player, _, _ ->
            compose.runOnIdle {
                player.fail(error)
                player.setMediaItem(buildMediaItem(requireNotNull(player.activePlaybackPlan()), subtitlesEnabled = true))
            }
            settle()
            assertTrue(attempts.isEmpty())
            compose.runOnIdle {
                player.positionMs = 23_456L
                player.fail(error)
                player.positionMs = 0L
            }
            settle()
            compose.runOnIdle { player.fail(error) }
            settle()
            assertEquals(listOf(error to 23_456L), attempts)
            compose.onNodeWithText("无法播放此片源").assertDoesNotExist()
            compose.runOnIdle { assertTrue(player.currentMediaItem != null) }
        }
    }

    @Test fun unrecoveredFailureShowsOnlyThePublicErrorCodeAndStopsTheStream() = withStage { player, _, _ ->
        val error = PlaybackException("private-url", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
        compose.runOnIdle {
            player.positionMs = 235_800L
            player.fail(error)
        }
        settle()
        val diagnostic = ShadowLog.getLogsForTag("NovumPlayer").last().msg
        assertEquals("player error ${error.errorCodeName}(${error.errorCode}) positionMs=235800", diagnostic)
        compose.onNodeWithText("错误码 ${error.errorCode}", substring = true).assertIsDisplayed()
        compose.onNodeWithText("private-url", substring = true).assertDoesNotExist()
        compose.runOnIdle { assertTrue(player.currentMediaItem == null) }
    }

    @Test fun repeatedPressesSurviveBufferingAndSeekOnceToTheLatestTarget() = withStage { player, _, _ ->
        compose.runOnIdle { player.positionMs = 10_000L; player.state = Player.STATE_BUFFERING }
        val forward = compose.onNodeWithContentDescription("快进10秒")
        val back = compose.onNodeWithContentDescription("后退5秒")
        forward.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertProgressAt(20)
        forward.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertProgressAt(30)
        back.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertTrue(player.seeks.isEmpty())
        assertProgressAt(25)
        compose.runOnIdle { player.seekable = true; player.state = Player.STATE_READY }
        settle()
        assertEquals(listOf(25_000L), player.seeks)
        assertEquals(25_000L, player.positionMs)
        assertProgressAt(25)
    }

    @Test fun ignoredFirstSeekIsRetriedOnceAndAnOldTargetCannotWin() = withStage { player, _, _ ->
        compose.runOnIdle { player.seekable = true; player.ignoreSeeks = 1 }
        val forward = compose.onNodeWithContentDescription("快进10秒")
        forward.performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(320L)
        compose.waitForIdle()
        assertEquals(listOf(11_000L), player.seeks)
        forward.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf(11_000L, 21_000L), player.seeks)
        assertEquals(21_000L, player.positionMs)
        compose.runOnIdle { player.ignoreSeeks = 1 }
        forward.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        settle()
        assertEquals(listOf(11_000L, 21_000L, 31_000L, 31_000L), player.seeks)
        assertEquals(31_000L, player.positionMs)
    }

    @Test fun consecutiveRemoteKeyBurstsApplyEveryStepAndCoalesceWithinOneFrame() = withStage { player, _, _ ->
        compose.runOnIdle { player.seekable = true }
        for (seconds in listOf(16, 31)) {
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            compose.mainClock.advanceTimeBy(48L)
            assertProgressAt(seconds)
            settle()
            assertProgressAt(seconds)
        }
        assertEquals(listOf(16_000L, 31_000L), player.seeks)
        assertEquals(31_000L, player.positionMs)
    }

    @Test fun longPressAndReversalShowTheLatestTargetOnTheFocusedTimeline() = withStage { player, _, _ ->
        compose.runOnIdle { player.state = Player.STATE_BUFFERING }
        compose.onNodeWithContentDescription("播放进度").performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        compose.onNodeWithContentDescription("播放进度").assertIsFocused()
        // Four normal steps and a doubled repeat reach the end of this minute-long video.
        for (repeat in 0..4) pressRemote(NativeKeyEvent.KEYCODE_DPAD_RIGHT, repeat)
        settle()
        assertProgressAt(60)
        pressRemote(NativeKeyEvent.KEYCODE_DPAD_LEFT)
        pressRemote(NativeKeyEvent.KEYCODE_DPAD_LEFT)
        settle()
        assertProgressAt(50)
        assertTrue(player.seeks.isEmpty())
        compose.runOnIdle { player.seekable = true; player.state = Player.STATE_READY }
        settle()
        assertEquals(listOf(50_000L), player.seeks)
        assertProgressAt(50)
    }

    @Test fun aDurationReportedBetweenSeekBurstKeysBoundsTheNextReversal() = withStage(
        planDurationMs = null, reportedDurationMs = C.TIME_UNSET,
    ) { player, _, _ ->
        compose.runOnIdle {
            player.positionMs = 51_000L
            player.state = Player.STATE_BUFFERING
        }
        pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        settle()
        compose.onNodeWithText(formatTime(71_000L)).assertExists()
        compose.runOnIdle { player.reportedDurationMs = 60_000L }
        // Reverse before the next 500 ms sampler tick. The new limit is 60 s and rewind is 5 s.
        pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
        settle()
        assertProgressAt(55)
        compose.runOnIdle { player.seekable = true; player.state = Player.STATE_READY }
        settle()
        assertEquals(listOf(55_000L), player.seeks)
    }

    @Test fun floatingNextKeyShowsThePreviewUntilTheBufferedSeekFinishes() = withStage(nextEpisodeId = "next") { player, _, advanced ->
        showFloatingNextButton(player)
        compose.runOnIdle { player.state = Player.STATE_BUFFERING }
        // The controls remain composed at alpha zero. The speed label exists only while shown.
        val visibleLabel = compose.onNodeWithText("0.00MB/s")
        visibleLabel.assertDoesNotExist()
        pressRemote(NativeKeyEvent.KEYCODE_DPAD_LEFT)
        settle()
        visibleLabel.assertIsDisplayed()
        assertProgressAt(46)
        compose.mainClock.advanceTimeBy(3_000L)
        visibleLabel.assertIsDisplayed()
        pressRemote(NativeKeyEvent.KEYCODE_DPAD_LEFT, 4)
        pressRemote(NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        settle()
        assertProgressAt(41)
        compose.runOnIdle { player.seekable = true; player.state = Player.STATE_READY }
        settle()
        assertEquals(listOf(41_000L), player.seeks)
        assertProgressAt(41)
        compose.mainClock.advanceTimeBy(3_000L)
        visibleLabel.assertDoesNotExist()
        assertTrue(advanced.isEmpty())
    }

    @Test fun lineRecoveryTakesOverThePendingTargetWithoutReplayingTheSeek() {
        val attempt = mutableStateOf(0)
        val retries = mutableListOf<Long>()
        withStage(playbackAttempt = { attempt.value }, onRetryPlayback = { position, _ -> retries += position }) { player, _, _ ->
            compose.runOnIdle { player.state = Player.STATE_BUFFERING }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            assertProgressAt(21)
            compose.runOnIdle {
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
                player.positionMs = 0L
            }
            settle()
            assertEquals(listOf(21_000L), retries)
            assertProgressAt(21)
            compose.runOnIdle {
                player.positionMs = retries.single()
                player.seekable = true
                player.state = Player.STATE_READY
                attempt.value++
            }
            settle()
            assertTrue(player.seeks.isEmpty())
            assertProgressAt(21)
        }
    }

    @Test fun pcmRecoveryStartsAtThePendingTargetWithoutSeekingTwice() {
        val attempt = mutableStateOf(0)
        val checkpoints = PlaybackCheckpoints()
        val starts = mutableListOf<Long>()
        withStage(playbackAttempt = { attempt.value }, checkpoints = checkpoints,
            onTryLocalFallback = { _, position -> starts += position; true },
        ) { player, _, _ ->
            compose.runOnIdle { player.state = Player.STATE_BUFFERING; player.positionMs = 17_000L }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            settle()
            assertProgressAt(22)
            compose.runOnIdle {
                player.fail(PlaybackException("audio", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
                player.positionMs = 0L
            }
            settle()
            assertEquals(listOf(22_000L), starts)
            assertProgressAt(22)
            compose.runOnIdle {
                assertEquals(22_000L, checkpoints.captureActive()?.positionMs)
                player.setMediaItem(buildMediaItem(requireNotNull(player.activePlaybackPlan()), subtitlesEnabled = true))
                player.positionMs = starts.single()
                player.seekable = true
                player.state = Player.STATE_READY
                attempt.value++
            }
            settle()
            assertTrue(player.seeks.isEmpty())
            assertProgressAt(22)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            assertEquals(listOf(32_000L), player.seeks)
        }
    }

    @Test fun aNewSeekDuringOutputReplacementSurvivesTheHandoff() {
        val attempt = mutableStateOf(0)
        val checkpoints = PlaybackCheckpoints()
        val starts = mutableListOf<Long>()
        withStage(playbackAttempt = { attempt.value }, checkpoints = checkpoints,
            onTryLocalFallback = { _, position -> starts += position; true },
        ) { player, _, _ ->
            compose.runOnIdle { player.state = Player.STATE_BUFFERING; player.positionMs = 17_000L }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            compose.runOnIdle {
                player.fail(PlaybackException("video", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
                player.positionMs = 0L
            }
            settle()
            assertEquals(listOf(27_000L), starts)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            settle()
            assertProgressAt(22)
            assertTrue(player.seeks.isEmpty())
            compose.runOnIdle {
                assertEquals(22_000L, checkpoints.captureActive()?.positionMs)
                player.setMediaItem(buildMediaItem(requireNotNull(player.activePlaybackPlan()), subtitlesEnabled = true))
                player.positionMs = starts.single()
                player.seekable = true
                player.state = Player.STATE_READY
                attempt.value++
            }
            settle()
            assertEquals(listOf(22_000L), player.seeks)
            assertProgressAt(22)
        }
    }

    @Test fun ignoredSeekNearTheEndCannotAdvanceTheEpisode() = withStage(nextEpisodeId = "next") { player, completed, advanced ->
        compose.runOnIdle { player.positionMs = 46_000L }
        // No position poll at 46s yet, so the normal 45s cancellation window is not active.
        // The unseekable player ignores the 56s target, past the 55s auto-next threshold.
        compose.onNodeWithContentDescription("快进10秒").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithText("00:56").assertExists()
        settle()
        compose.onNodeWithText("00:46").assertExists()
        assertTrue(advanced.isEmpty())
        assertEquals(0, completed())
    }

    @Test fun naturalCompletionWaitsUntilTheExitAlertIsDismissed() = withStage { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.finish() }
        settle()
        assertEquals(0, completed())
        assertTrue(advanced.isEmpty())
        dismissExitAlert()
        assertEquals(1, completed())
        assertTrue(advanced.isEmpty())
    }

    @Test fun outroMarkerWaitsUntilTheExitAlertIsDismissed() = withStage(outroStartMs = 50_000L) { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.positionMs = 51_000L }
        settle()
        assertEquals(0, completed())
        assertTrue(advanced.isEmpty())
        dismissExitAlert()
        assertEquals(1, completed())
    }

    @Test fun automaticNextEpisodeCannotReplaceTheOpenExitAlert() = withStage(nextEpisodeId = "next") { player, completed, advanced ->
        openExitAlert()
        compose.runOnIdle { player.positionMs = 56_000L }
        settle()
        assertEquals(0, completed())
        assertTrue(advanced.isEmpty())
        dismissExitAlert()
        assertEquals(listOf("next"), advanced)
    }

    @Test fun visibleOsdOffersNextEpisodeInTheCenteredTransportRowDuringSilentAutoNext() = withStage(nextEpisodeId = "next") { player, _, advanced ->
        compose.runOnIdle { player.positionMs = 48_000L }
        settle()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val progress = compose.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot
        val pause = compose.onNodeWithContentDescription("暂停").fetchSemanticsNode().boundsInRoot
        val next = compose.onNodeWithContentDescription("下一集").assertIsDisplayed()
        val button = next.fetchSemanticsNode().boundsInRoot
        assertTrue("Play/pause stays near the center of the transport row",
            kotlin.math.abs(pause.center.x - root.center.x) < root.width * .05f)
        assertTrue("Next episode stays beside play/pause below the timeline",
            button.top >= progress.bottom && button.left > pause.right && button.center.y in pause.top..pause.bottom)
        compose.onNodeWithText("下一集").assertDoesNotExist()
        compose.onNodeWithText("秒后自动播放", substring = true).assertDoesNotExist()
        assertTrue(advanced.isEmpty())
        next.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf("next"), advanced)
    }

    @Test fun hiddenOsdRetainsTheFloatingNextActionAndAdvancesWithoutACountdown() = withStage(nextEpisodeId = "next") { player, _, advanced ->
        showFloatingNextButton(player)
        compose.onNodeWithText("秒后自动播放", substring = true).assertDoesNotExist()
        assertTrue(advanced.isEmpty())
        compose.runOnIdle { player.positionMs = 56_000L }
        settle()
        assertEquals(listOf("next"), advanced)
    }

    @Test fun switchingVersionsUsesTheVisiblePreviewThenReturnsToTheConfirmedClock() {
        val checkpoints = PlaybackCheckpoints()
        withStage(versionSwitching = { true }, checkpoints = checkpoints) { player, _, _ ->
            val outgoing = compose.runOnIdle {
                player.positionMs = 17_000L
                player.state = Player.STATE_BUFFERING
                requireNotNull(player.activePlaybackPlan())
            }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            compose.runOnIdle { assertEquals(22_000L, checkpoints.positionFor(outgoing)) }
            settle()
            assertProgressAt(22)
            assertTrue(player.seeks.isEmpty())
            compose.runOnIdle {
                player.setMediaItem(buildMediaItem(outgoing, subtitlesEnabled = false))
                assertEquals(22_000L, checkpoints.positionFor(outgoing))
            }
            compose.runOnIdle { player.seekable = true; player.state = Player.STATE_READY }
            settle()
            assertEquals(listOf(22_000L), player.seeks)
            compose.runOnIdle {
                player.positionMs = 23_000L
                assertEquals(23_000L, checkpoints.positionFor(outgoing))
                player.seekable = false
            }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            compose.runOnIdle { assertEquals(18_000L, checkpoints.positionFor(outgoing)) }
            settle()
            settle()
            compose.runOnIdle { assertEquals(23_000L, checkpoints.positionFor(outgoing)) }
        }
    }

    @Test fun anUnconfirmedPreviewNearTheEndDoesNotMarkTheTitleWatchedOnExit() {
        val checkpoints = PlaybackCheckpoints()
        val stopped = mutableListOf<Long>()
        withStage(checkpoints = checkpoints, onExit = {
            checkpoints.captureActive()
            checkpoints.reportStopped(stopped::add)
        }) { player, _, _ ->
            compose.runOnIdle { player.state = Player.STATE_BUFFERING; player.positionMs = 48_000L }
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            assertProgressAt(58)
            assertTrue(player.seeks.isEmpty())
            openExitAlert()
            compose.onNodeWithText("退出").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf(48_000L), stopped)
        }
    }

    @Test fun exitingDuringAVersionChangeAfterAnErrorKeepsTheLatestTarget() {
        val checkpoints = PlaybackCheckpoints()
        val stopped = mutableListOf<Long>()
        withStage(versionSwitching = { true }, checkpoints = checkpoints, onExit = {
            checkpoints.captureActive()
            checkpoints.reportStopped(stopped::add)
        }, onRetryPlayback = { _, _ -> error("The version request is still pending") }) { player, _, _ ->
            compose.runOnIdle {
                player.positionMs = 17_000L
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
                player.positionMs = 0L
                // A cast can cover this screen before the posted error callback runs.
                assertEquals(17_000L, checkpoints.captureActive()?.positionMs)
            }
            // The first key arrives before Compose can publish the pending error.
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            assertProgressAt(27)
            assertTrue(player.seeks.isEmpty())
            openExitAlert()
            compose.onNodeWithText("退出").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            checkpoints.reportStopped(stopped::add)
            assertEquals(listOf(27_000L), stopped)
        }
    }

    @Test fun outgoingNetworkErrorWaitsForTheVersionChoiceBeforeRetrying() {
        val switching = mutableStateOf(true)
        val attempt = mutableStateOf(0)
        val retries = mutableListOf<Long>()
        val timeout = PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        withStage(versionSwitching = { switching.value }, playbackAttempt = { attempt.value },
            onRetryPlayback = { position, _ -> retries += position },
        ) { player, _, _ ->
            compose.runOnIdle { player.fail(timeout) }
            settle()
            assertTrue(retries.isEmpty())
            // A successful version change supersedes the fault, even before the new item is attached.
            compose.runOnIdle { attempt.value++; switching.value = false }
            settle()
            assertTrue(retries.isEmpty())
            compose.runOnIdle { switching.value = true }
            settle()
            compose.runOnIdle {
                player.positionMs = 17_000L
                player.fail(timeout)
                player.positionMs = 0L
            }
            settle()
            assertTrue(retries.isEmpty())
            // An unsuccessful change leaves the same broken stream, which still needs its retry.
            compose.runOnIdle { switching.value = false }
            settle()
            assertEquals(listOf(17_000L), retries)
        }
    }

    @Test fun seekingDuringLineRecoveryUpdatesTheStartPositionWithoutSeekingTwice() {
        val attempt = mutableStateOf(0)
        val retryPosition = mutableStateOf<Long?>(null)
        val savedTargets = mutableListOf<Long>()
        withStage(playbackAttempt = { attempt.value }, lineRetryPositionMs = { retryPosition.value },
            onRetryPlayback = { position, _ -> retryPosition.value = position },
            onLineRetrySeek = { target ->
                savedTargets += target
                retryPosition.value = target
                true
            },
        ) { player, _, _ ->
            compose.runOnIdle {
                player.seekable = true
                player.positionMs = 17_000L
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
                player.positionMs = 0L
            }
            settle()
            assertEquals(17_000L, retryPosition.value)
            compose.onNodeWithContentDescription("快进10秒").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onNodeWithText("00:27").assertExists()
            compose.onNodeWithContentDescription("后退5秒").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf(27_000L, 22_000L), savedTargets)
            assertEquals(22_000L, retryPosition.value)
            compose.onNodeWithText("00:22").assertExists()
            assertTrue(player.seeks.isEmpty())
            compose.runOnIdle {
                player.positionMs = requireNotNull(retryPosition.value)
                retryPosition.value = null
                attempt.value++
            }
            settle()
            assertTrue(player.seeks.isEmpty())
            compose.onNodeWithText("00:22").assertExists()
            compose.onNodeWithContentDescription("快进10秒").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf(32_000L), player.seeks)
        }
    }

    @Test fun lineRecoveryKeepsTheLastKnownDurationWhenTheFailedPlayerLosesItsClock() {
        val retryPosition = mutableStateOf<Long?>(null)
        val attempt = mutableStateOf(0)
        withStage(planDurationMs = null, reportedDurationMs = 60_000L,
            playbackAttempt = { attempt.value },
            lineRetryPositionMs = { retryPosition.value },
            onRetryPlayback = { position, _ -> retryPosition.value = position },
            onLineRetrySeek = { target -> retryPosition.value = target; true },
        ) { player, _, _ ->
            compose.runOnIdle {
                player.positionMs = 51_000L
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
                player.positionMs = 0L
                player.reportedDurationMs = C.TIME_UNSET
            }
            settle()
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            settle()
            assertEquals(55_000L, retryPosition.value)
            assertProgressAt(55)
            assertTrue(player.seeks.isEmpty())
            // 新尝试没有上报片长，不能沿用旧时间轴限制快进。
            compose.runOnIdle {
                retryPosition.value = null
                player.positionMs = 55_000L
                player.state = Player.STATE_BUFFERING
                attempt.value++
            }
            settle()
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            compose.onNodeWithText(formatTime(65_000L)).assertExists()
        }
    }

    @Test fun lateDurationBoundsTheLineRetryBeforeAnotherKeyIsPressed() {
        val retryPosition = mutableStateOf<Long?>(null)
        val targets = mutableListOf<Long>()
        withStage(planDurationMs = null,
            lineRetryPositionMs = { retryPosition.value },
            onRetryPlayback = { position, _ -> retryPosition.value = position },
            onLineRetrySeek = { target -> targets += target; retryPosition.value = target; true },
        ) { player, _, _ ->
            compose.runOnIdle {
                player.positionMs = 51_000L
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
                player.positionMs = 0L
            }
            settle()
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            settle()
            assertEquals(61_000L, retryPosition.value)
            compose.runOnIdle { player.reportedDurationMs = 60_000L }
            settle()
            settle()
            assertEquals(60_000L, retryPosition.value)
            assertProgressAt(60)
            pressRemote(NativeKeyEvent.KEYCODE_MEDIA_REWIND)
            settle()
            assertEquals(listOf(61_000L, 60_000L, 55_000L), targets)
            assertProgressAt(55)
            assertTrue(player.seeks.isEmpty())
        }
    }

    @Test fun openVersionMenuWaitsForLineRecoveryEvenWhenThePlanDoesNotChange() {
        val attempt = mutableStateOf(0)
        withStage(versions = season[1].versions, playbackAttempt = { attempt.value }) { player, _, _ ->
            compose.onNodeWithContentDescription("版本").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            val version = compose.onNodeWithText("Modal completion · 4K")
            version.assertIsEnabled()
            compose.runOnIdle {
                player.fail(PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
            }
            settle()
            version.assertIsNotEnabled()
            compose.runOnIdle { attempt.value++ }
            settle()
            version.assertIsEnabled()
        }
    }

    @Test fun theOldTimelineCannotAdvanceWhileChangingVersionOrRetryingTheLine() {
        val switching = mutableStateOf(false)
        val attempt = mutableStateOf(0)
        val retries = mutableListOf<Long>()
        val timeout = PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        withStage(nextEpisodeId = "next", versionSwitching = { switching.value },
            playbackAttempt = { attempt.value }, onRetryPlayback = { position, _ -> retries += position },
        ) { player, completed, advanced ->
            showFloatingNextButton(player)
            compose.runOnIdle { switching.value = true }
            // Flush the snapshot from the test thread before examining the outgoing animation.
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithText("下一集").assertIsNotEnabled().assertIsNotFocused()
            settle()
            compose.onNodeWithText("下一集").assertDoesNotExist()
            compose.runOnIdle { player.positionMs = 56_000L }
            settle()
            assertTrue(advanced.isEmpty())
            compose.runOnIdle { player.positionMs = 51_000L }
            settle()
            compose.runOnIdle { switching.value = false }
            settle()
            compose.onNodeWithText("下一集").assertIsFocused()

            compose.runOnIdle { player.fail(timeout) }
            settle()
            assertEquals(listOf(51_000L), retries)
            // The posted error callback may start the fade only after the first clock advance.
            compose.runOnIdle { player.positionMs = 56_000L }
            settle()
            compose.onNodeWithText("下一集").assertDoesNotExist()
            assertTrue(advanced.isEmpty())
            assertEquals(0, completed())
            compose.runOnIdle { player.positionMs = 51_000L }
            settle()
            compose.runOnIdle { attempt.value++ }
            settle()
            compose.onNodeWithText("下一集").assertIsFocused()
            compose.runOnIdle { player.fail(timeout) }
            settle()
            assertEquals(listOf(51_000L), retries)
            compose.runOnIdle { assertTrue(player.currentMediaItem == null) }
        }
    }

    @Test fun floatingNextEpisodeIsFocusableAcrossItsWindowAndRegainsFocusAfterControlsHide() =
        withStage(nextEpisodeId = "next") { player, _, advanced ->
            // Dismiss the controls with 30 seconds remaining, outside the autoplay countdown.
            compose.runOnIdle { player.positionMs = 30_000L }
            settle()
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0)))
            compose.mainClock.advanceTimeBy(64L)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(192L)

            // During the fade, the alpha layer clips any part of the focused pill outside its bounds.
            val next = compose.onNodeWithText("下一集").assertIsDisplayed().assertIsFocused().assertHasClickAction()
            val button = next.fetchSemanticsNode().boundsInRoot
            val fade = compose.onNodeWithTag("player-next-episode-fade").fetchSemanticsNode().boundsInRoot
            val halfSize = Offset(button.width, button.height) * (NovumFocusTokens.ButtonScale / 2f)
            assertTrue("The fade layer must fit the focused next-episode button",
                fade.contains(button.center - halfSize) && fade.contains(button.center + halfSize))
            settle()
            assertEquals(button, next.fetchSemanticsNode().boundsInRoot)
            assertTrue("The 10-second autoplay countdown must not advance at 30 seconds", advanced.isEmpty())

            // Moving up reveals controls. When they auto-hide, focus should return
            // to the still-visible floating action rather than the player root.
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP, 0)))
            settle()
            compose.onNodeWithContentDescription("暂停").assertIsFocused()
            compose.mainClock.advanceTimeBy(5_100L)
            compose.waitForIdle()
            settle()
            next.assertIsDisplayed().assertIsFocused()
            assertTrue(advanced.isEmpty())
        }

    @Test fun choosingAnotherEpisodeAfterPlaybackEndsSuppressesAutomaticNext() = withStage(
        nextEpisodeId = "next", episodes = season,
    ) { player, completed, advanced ->
        openOsdEpisodes()
        val manual = compose.onNodeWithText("远航", substring = true).assertIsDisplayed()
        compose.runOnIdle { player.finish() }
        settle()
        assertTrue(advanced.isEmpty())
        assertEquals(0, completed())
        manual.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        // Keep the old stage mounted through another poll after closing the menu.
        settle()
        assertEquals(listOf("manual"), advanced)
        assertEquals(0, completed())
    }

    @Test fun episodeVersionPromptAndDetailsReturnToTheInvokingRowsInTheSamePopup() = withStage(
        nextEpisodeId = "next", episodes = season, versionStrategy = "ask", rememberedEpisodeVersions = mapOf("next" to "gone"),
    ) { _, completed, advanced ->
        openOsdEpisodes()
        val episode = compose.onNodeWithText("重逢", substring = true)
        episode.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        val firstVersion = compose.onNodeWithText("Modal completion · 1080p")
        firstVersion.assertIsFocused().assertIsSelected().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT)))
        settle()
        compose.onNodeWithText("版本参数").assertIsDisplayed()
        compose.onNodeWithTag("player-osd-list").performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
        settle()
        firstVersion.assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
        settle()
        episode.assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithText("Modal completion · 4K").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf("next"), advanced)
        assertEquals(0, completed())
    }

    @Test fun episodeMenuFocusesTheRememberedVersionAndSavesOnlyTheConfirmedReplacement() {
        val choices = mutableListOf<Pair<String, String>>()
        withStage(nextEpisodeId = "next", episodes = season, versionStrategy = "ask",
            rememberedEpisodeVersions = mapOf("next" to "uhd"),
            onRememberEpisodeVersion = { id, source -> choices += id to source },
        ) { _, _, advanced ->
            openOsdEpisodes()
            compose.onNodeWithText("重逢", substring = true).performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onNodeWithText("Modal completion · 4K").assertIsFocused().assertIsSelected()
                .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP)))
            settle()
            assertTrue(choices.isEmpty())
            compose.onNodeWithText("Modal completion · 1080p").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next" to "hd"), choices)
            assertEquals(listOf("next"), advanced)
        }
    }

    @Test fun nextButtonFocusesAndConfirmsTheRememberedVersionForTheTargetEpisode() {
        val choices = mutableListOf<Pair<String, String>>()
        withStage(nextEpisodeId = "next", episodes = season, versionStrategy = "ask",
            rememberedEpisodeVersions = mapOf("current" to "hd", "next" to "uhd"),
            onRememberEpisodeVersion = { id, source -> choices += id to source },
        ) { _, _, advanced ->
            compose.onNodeWithContentDescription("下一集").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertTrue(choices.isEmpty())
            compose.onNodeWithText("Modal completion · 4K").assertIsFocused().assertIsSelected()
                .performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next" to "uhd"), choices)
            assertEquals(listOf("next"), advanced)
        }
    }

    @Test fun nextEpisodeWaitsForMissingVersionsEvenWhenTheCurrentEpisodeEnds() {
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        val choices = mutableListOf<Pair<String, String>>()
        val opened = mutableListOf<Pair<String?, Boolean>>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id -> requests += id; response.await() },
            onRememberEpisodeVersion = { id, source -> choices += id to source },
            onOpenEpisode = { _, source, finished -> opened += source to finished },
        ) { player, completed, advanced ->
            showFloatingNextButton(player)
            compose.onNodeWithText("下一集").performSemanticsAction(SemanticsActions.OnClick)
            // The player can report ENDED before the first frame showing the pending request.
            compose.runOnIdle { player.finish() }
            settle()
            assertEquals(listOf("next"), requests)
            assertTrue(advanced.isEmpty())
            assertEquals(0, completed())

            compose.runOnIdle { response.complete(EpisodeVersionChoice(season[1], "uhd")) }
            settle()
            val remembered = compose.onNodeWithText("Modal completion · 4K").assertIsFocused().assertIsSelected()
            assertTrue(choices.isEmpty())
            assertTrue(advanced.isEmpty())
            remembered.performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next" to "uhd"), choices)
            assertEquals(listOf("next"), advanced)
            assertEquals(listOf("uhd" to true), opened)
            assertEquals(0, completed())
        }
    }

    @Test fun episodeMenuUsesFetchedVersionsAndOnlyOpensTheConfirmedReplacement() {
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        val choices = mutableListOf<Pair<String, String>>()
        val opened = mutableListOf<Pair<String?, Boolean>>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id -> requests += id; response.await() },
            onRememberEpisodeVersion = { id, source -> choices += id to source },
            onOpenEpisode = { _, source, finished -> opened += source to finished },
        ) { _, _, advanced ->
            openOsdEpisodes()
            compose.onNodeWithText("远航", substring = true).performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("manual"), requests)
            compose.onNodeWithText("正在加载版本", substring = true).assertIsDisplayed()
            assertTrue(advanced.isEmpty())
            // The season list still has no versions when the targeted response arrives.
            val episode = season.last().copy(versions = season[1].versions)
            compose.runOnIdle { response.complete(EpisodeVersionChoice(episode, "uhd")) }
            settle()
            val inPopup = hasAnyAncestor(hasTestTag("player-osd-list"))
            compose.onNode(hasText("Modal completion · 4K") and inPopup).assertIsFocused().assertIsSelected()
                .performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP)))
            settle()
            assertTrue(choices.isEmpty())
            assertTrue(advanced.isEmpty())
            compose.onNode(hasText("Modal completion · 1080p") and inPopup).assertIsFocused()
                .performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("manual" to "hd"), choices)
            assertEquals(listOf("manual"), advanced)
            assertEquals(listOf("hd" to false), opened)
        }
    }

    @Test fun moreCannotOpenAnotherPopupWhileNextEpisodeVersionsAreLoading() {
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id -> requests += id; response.await() },
        ) { _, _, advanced ->
            compose.onNodeWithContentDescription("下一集").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            // Accessibility clicks bypass the remote's preview-key handler.
            compose.onNodeWithContentDescription("更多").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onNodeWithTag("player-osd-list").assertDoesNotExist()
            compose.runOnIdle { response.complete(EpisodeVersionChoice(season[1], "uhd")) }
            settle()
            assertEquals(listOf("next"), requests)
            compose.onNodeWithText("Modal completion · 4K").assertIsFocused().assertIsSelected()
            assertTrue(advanced.isEmpty())
        }
    }

    @Test fun backInTheSameFrameAsNextKeepsTheOriginalControlFocused() = withStage(
        nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
        onLoadEpisodeVersionChoice = { EpisodeVersionChoice(seasonWithoutVersions[1], null) },
    ) { _, _, advanced ->
        val next = compose.onNodeWithContentDescription("下一集")
        next.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        next.assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        pressRemote(NativeKeyEvent.KEYCODE_BACK)
        settle()
        next.assertIsDisplayed().assertIsFocused()
        assertTrue(advanced.isEmpty())
    }

    @Test fun cancellingAndRetryingTheSameEpisodeBetweenFramesStartsANewLookup() {
        val first = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id ->
                requests += id
                if (requests.size == 1) withContext(NonCancellable) { first.await() }
                else EpisodeVersionChoice(season[1], "uhd")
            },
        ) { _, _, advanced ->
            val next = compose.onNodeWithContentDescription("下一集")
            next.performSemanticsAction(SemanticsActions.OnClick)
            settle()
            pressRemote(NativeKeyEvent.KEYCODE_BACK)
            next.performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.runOnIdle { first.complete(EpisodeVersionChoice(seasonWithoutVersions[1], null)) }
            settle()
            assertEquals(listOf("next", "next"), requests)
            compose.onNodeWithText("Modal completion · 4K").assertIsFocused().assertIsSelected()
            assertTrue(advanced.isEmpty())
        }
    }

    @Test fun pausingAndResumingBetweenFramesInvalidatesThePendingEpisodeLookup() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            lifecycleOwner = owner,
            onLoadEpisodeVersionChoice = { id ->
                requests += id
                withContext(NonCancellable) { response.await() }
            },
        ) { _, _, advanced ->
            compose.onNodeWithContentDescription("下一集").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.runOnIdle {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
                response.complete(EpisodeVersionChoice(seasonWithoutVersions[1], null))
            }
            settle()
            assertEquals(listOf("next"), requests)
            compose.onNodeWithText("正在加载版本", substring = true).assertDoesNotExist()
            assertTrue(advanced.isEmpty())
        }
    }

    @Test fun backCancelsTheLookupAndALateSingleVersionCannotAdvancePlayback() {
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id ->
                requests += id
                // Simulate a server response already in flight when the remote Back key is pressed.
                withContext(NonCancellable) { response.await() }
            },
            onRememberEpisodeVersion = { _, _ -> error("Cancelled lookup must not save a version") },
        ) { _, completed, advanced ->
            val next = compose.onNodeWithContentDescription("下一集")
            next.performSemanticsAction(SemanticsActions.RequestFocus)
            settle()
            next.assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next"), requests)
            pressRemote(NativeKeyEvent.KEYCODE_BACK)
            settle()
            val single = season[1].copy(versions = season[1].versions.take(1))
            compose.runOnIdle { response.complete(EpisodeVersionChoice(single, null)) }
            settle()
            next.assertIsDisplayed().assertIsFocused()
            compose.onNodeWithText("Modal completion · 1080p").assertDoesNotExist()
            assertTrue(advanced.isEmpty())
            assertEquals(0, completed())
        }
    }

    @Test fun backFromLoadingVersionsReturnsToTheInvokingEpisodeAndIgnoresALateMenu() {
        val response = CompletableDeferred<EpisodeVersionChoice>()
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id ->
                requests += id
                withContext(NonCancellable) { response.await() }
            },
        ) { _, _, advanced ->
            openOsdEpisodes()
            val next = compose.onNodeWithText("重逢", substring = true)
            next.performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next"), requests)
            compose.onNodeWithText("正在加载版本", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("player-osd-list").performKeyPress(KeyEvent(NativeKeyEvent(
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
            settle()
            next.assertIsFocused()
            compose.runOnIdle { response.complete(EpisodeVersionChoice(season[1], "uhd")) }
            settle()
            next.assertIsDisplayed().assertIsFocused()
            compose.onNodeWithText("Modal completion · 4K").assertDoesNotExist()
            assertTrue(advanced.isEmpty())
        }
    }

    @Test fun aSingleFetchedVersionOpensDirectlyWithoutCreatingAManualPreference() =
        verifyDirectEpisodeOpen(EpisodeVersionChoice(season[1].copy(versions = season[1].versions.take(1)), null))

    @Test fun anEmptyVersionListDoesNotBlockManualNext() =
        verifyDirectEpisodeOpen(EpisodeVersionChoice(seasonWithoutVersions[1], null))

    @Test fun invalidatedVersionLookupCannotOpenTheNextEpisode() {
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id -> requests += id; null },
            onRememberEpisodeVersion = { _, _ -> error("An invalidated request must not save a version") },
        ) { _, completed, advanced ->
            compose.onNodeWithContentDescription("下一集").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next"), requests)
            assertTrue(advanced.isEmpty())
            assertEquals(0, completed())
            compose.onNodeWithText("Modal completion · 1080p").assertDoesNotExist()
        }
    }

    private fun verifyDirectEpisodeOpen(result: EpisodeVersionChoice) {
        val requests = mutableListOf<String>()
        withStage(nextEpisodeId = "next", episodes = seasonWithoutVersions, versionStrategy = "ask",
            onLoadEpisodeVersionChoice = { id -> requests += id; result },
            onRememberEpisodeVersion = { _, _ -> error("No version was manually selected") },
        ) { _, _, advanced ->
            compose.onNodeWithContentDescription("下一集").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf("next"), requests)
            assertEquals(listOf("next"), advanced)
            compose.onNodeWithText("Modal completion · 1080p").assertDoesNotExist()
        }
    }

    @Test fun everyToolRegainsRemoteFocusAfterItsPopupOutlivesTheAutoHideTimeout() = withStage { _, _, _ ->
        for (label in listOf("字幕", "音轨", "弹幕", "版本", "更多")) {
            val tool = compose.onNodeWithContentDescription(label)
            tool.performSemanticsAction(SemanticsActions.RequestFocus)
            settle()
            tool.assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP)))
            settle()
            compose.mainClock.advanceTimeBy(6_000L)
            compose.waitForIdle()
            focusedPopupRow().assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
            settle()
            compose.onNodeWithTag("player-osd-list").assertDoesNotExist()
            tool.assertIsDisplayed().assertIsFocused()
        }
    }

    @Test fun nestedMenuReturnsToItsInvokingParentRowAndThenToTheOriginalTool() = withStage { _, _, _ ->
        val tool = compose.onNodeWithContentDescription("更多")
        tool.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        tool.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithText("播放倍速").assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        settle()
        val parentRow = compose.onNodeWithText("画面比例")
        parentRow.assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT)))
        settle()
        compose.mainClock.advanceTimeBy(6_000L)
        compose.waitForIdle()
        focusedPopupRow().assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
        settle()
        parentRow.assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT)))
        settle()
        compose.onNodeWithTag("player-osd-list").assertDoesNotExist()
        tool.assertIsFocused()
    }

    @Test fun choosingAnOptionInANestedMenuRestoresTheOriginalTool() = withStage { _, _, _ ->
        val tool = compose.onNodeWithContentDescription("更多")
        tool.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        tool.performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithText("播放倍速").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        focusedPopupRow().assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        compose.onNodeWithTag("player-osd-list").assertDoesNotExist()
        tool.assertIsFocused()
    }

    // Popup has its own Android window. The activity retains a focused node in its
    // own semantics tree while the popup window receives the remote key events.
    private fun focusedPopupRow() = compose.onNode(
        isFocused() and hasAnyAncestor(hasTestTag("player-osd-list")),
    )

    private fun openOsdEpisodes() {
        compose.onNodeWithContentDescription("更多").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        // On a 540dp TV the last menu rows are composed only after scrolling to them.
        for (label in listOf("播放倍速", "画面比例", "快退步长", "快进步长")) {
            compose.onNodeWithText(label).assertIsFocused().performKeyPress(
                KeyEvent(NativeKeyEvent(0, 0, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0)),
            )
            settle()
        }
        compose.onNodeWithText("选集").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    @Test fun cancellingVersionDialogAfterTimeoutRestoresOsdNextButton() = withStage(
        nextEpisodeId = "next", episodes = season, versionStrategy = "ask",
    ) { player, completed, advanced ->
        compose.runOnIdle { player.positionMs = 51_000L }
        settle()
        val next = compose.onNodeWithContentDescription("下一集")
        next.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        next.assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        cancelVersionDialogAfterTimeout()
        next.assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("下一集").assertDoesNotExist()
        assertTrue(advanced.isEmpty())
        assertEquals(0, completed())
    }

    @Test fun cancellingVersionDialogAfterTimeoutRestoresFloatingNextButton() = withStage(
        nextEpisodeId = "next", episodes = season, versionStrategy = "ask",
    ) { player, completed, advanced ->
        showFloatingNextButton(player)
        compose.onNodeWithText("下一集").performSemanticsAction(SemanticsActions.OnClick)
        cancelVersionDialogAfterTimeout()
        compose.onNodeWithText("下一集").assertIsDisplayed().assertIsFocused()
        assertTrue(advanced.isEmpty())
        assertEquals(0, completed())
    }

    private fun cancelVersionDialogAfterTimeout() {
        settle()
        val firstVersion = compose.onNodeWithText("Modal completion · 1080p")
        firstVersion.assertIsDisplayed().assertIsFocused()
        compose.mainClock.advanceTimeBy(6_000L)
        compose.waitForIdle()
        firstVersion.assertIsFocused()
        compose.runOnIdle {
            // Compose DialogWrapper.cancel() is a no-op. Dispatch Back to the dialog window.
            val dialog = checkNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog)
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        settle()
        firstVersion.assertDoesNotExist()
    }

    private fun pressRemote(code: Int, repeats: Int = 0) {
        for (action in listOf(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.ACTION_UP)) {
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0, action, code, repeats)))
        }
    }

    private fun assertProgressAt(seconds: Int) {
        compose.onNodeWithText(formatTime(seconds * 1_000L)).assertExists()
        compose.onNodeWithText(formatRemaining(seconds * 1_000L, 60_000L)).assertExists()
        val progress = compose.onNodeWithContentDescription("播放进度").fetchSemanticsNode()
        assertEquals(seconds / 60f, progress.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.0001f)
    }

    private fun showFloatingNextButton(player: ClockPlayer) {
        // Hide before the auto-next window so the Back key does not cancel auto-play.
        compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0)))
        settle()
        compose.runOnIdle { player.positionMs = 51_000L }
        settle()
        compose.onNodeWithText("下一集").assertIsDisplayed().assertIsFocused().assertHasClickAction()
    }

    private fun withStage(
        outroStartMs: Long? = null,
        planDurationMs: Long? = 60_000L,
        reportedDurationMs: Long = C.TIME_UNSET,
        nextEpisodeId: String? = null,
        episodes: List<Episode> = emptyList(),
        rememberedEpisodeVersions: Map<String, String> = emptyMap(),
        onRememberEpisodeVersion: (String, String) -> Unit = { _, _ -> },
        onLoadEpisodeVersionChoice: suspend (String) -> EpisodeVersionChoice? = { null },
        onOpenEpisode: (String, String?, Boolean) -> Unit = { _, _, _ -> },
        lifecycleOwner: LifecycleOwner? = null,
        versions: List<MediaVersionOption> = emptyList(),
        versionStrategy: String = "",
        versionSwitching: () -> Boolean = { false },
        checkpoints: PlaybackCheckpoints? = null,
        onExit: () -> Unit = {},
        lineRetryPositionMs: () -> Long? = { null },
        onLineRetrySeek: (Long) -> Boolean = { false },
        playbackAttempt: () -> Int = { 0 },
        onRetryPlayback: (Long, PlaybackPlan) -> Unit = { _, _ -> },
        onTryLocalFallback: (PlaybackException, Long) -> Boolean = { _, _ -> false },
        test: (ClockPlayer, () -> Int, List<String>) -> Unit,
    ) {
        val base = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        val plan = PlaybackPlan("https://fixture.example/video", PlayMethod.DirectPlay,
            emptyList(), emptyList(), emptyList(), planDurationMs, 0L)
        base.setMediaItem(buildMediaItem(plan, subtitlesEnabled = true))
        val player = ClockPlayer(base)
        player.reportedDurationMs = reportedDurationMs
        checkpoints?.attach(player)
        val mounted = mutableStateOf(true)
        var completions = 0
        val advances = mutableListOf<String>()
        compose.mainClock.autoAdvance = false
        try {
            val content: @Composable () -> Unit = {
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = player,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        plan = plan, videoAspectRatio = null, title = "Modal completion", logoUrl = null,
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true,
                        outroStartMs = outroStartMs, nextEpisodeId = nextEpisodeId,
                        episodes = episodes, currentEpisodeId = episodes.firstOrNull()?.id, versions = versions,
                        rememberedEpisodeVersions = rememberedEpisodeVersions, onRememberEpisodeVersion = onRememberEpisodeVersion,
                        onLoadEpisodeVersionChoice = onLoadEpisodeVersionChoice,
                        versionStrategy = versionStrategy,
                        versionSwitching = versionSwitching(), playbackAttempt = playbackAttempt(),
                        lineRetryPositionMs = lineRetryPositionMs(), onLineRetrySeek = onLineRetrySeek,
                        onRetryPlayback = onRetryPlayback,
                        onOpenEpisode = { id, source, finished ->
                            advances += id
                            onOpenEpisode(id, source, finished)
                        },
                        onExit = onExit, checkpoints = checkpoints,
                        onPlaybackCompleted = { completions++ },
                        onTryLocalFallback = onTryLocalFallback,
                        audioPassthrough = false, onSetPassthrough = {},
                    )
                }
            }
            compose.setContent {
                if (lifecycleOwner == null) content()
                else CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner, content = content)
            }
            settle()
            test(player, { completions }, advances)
        } finally {
            compose.runOnIdle { mounted.value = false }
            settle()
            checkpoints?.detach(player)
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
        var reportedDurationMs = C.TIME_UNSET
        var state = Player.STATE_READY
        var seekable = false
        var ignoreSeeks = 0
        val seeks = mutableListOf<Long>()
        private val listeners = mutableSetOf<Player.Listener>()
        override fun getCurrentPosition(): Long = positionMs
        override fun getDuration(): Long = reportedDurationMs
        override fun isCurrentMediaItemSeekable(): Boolean = seekable
        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            if (ignoreSeeks > 0) ignoreSeeks-- else this.positionMs = positionMs
        }
        override fun getBufferedPosition(): Long = positionMs
        override fun getPlaybackState(): Int = state
        override fun getPlayWhenReady(): Boolean = true
        override fun isPlaying(): Boolean = state == Player.STATE_READY
        override fun addListener(listener: Player.Listener) { listeners += listener; super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { listeners -= listener; super.removeListener(listener) }
        fun fail(error: PlaybackException) { listeners.toList().forEach { it.onPlayerError(error) } }
        fun finish() {
            positionMs = 60_000L
            state = Player.STATE_ENDED
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
        }
    }
}
