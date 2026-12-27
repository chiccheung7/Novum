package com.novum.tv.ui.screen.player

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.novum.tv.core.error.NovumError
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerNetworkRecoveryTest {
    @Test
    fun networkAndHttpErrorsRemainDistinctFromDecoderErrors() {
        assertEquals(NovumError.Server(502), playbackNetworkError(gatewayFailure(502)))
        val timeout = PlaybackException("timeout", SocketTimeoutException(),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        assertTrue(playbackNetworkError(timeout) is NovumError.Network)
        val decoder = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertNull(playbackNetworkError(decoder))
    }

    @Test
    fun onlyTransientNetworkErrorsGetOneLocalPlaybackRefresh() {
        for (code in listOf(500, 502, 503, 504)) {
            assertEquals(PlaybackRecoveryAction.RetryPlayback,
                resolvePlaybackRecovery(playbackNetworkError(gatewayFailure(code))))
            assertEquals(PlaybackRecoveryAction.ShowFailure,
                resolvePlaybackRecovery(playbackNetworkError(gatewayFailure(code)), networkRetryUsed = true))
        }
        for (code in listOf(401, 403, 404)) {
            assertEquals(PlaybackRecoveryAction.ShowFailure,
                resolvePlaybackRecovery(playbackNetworkError(gatewayFailure(code))))
        }
        val network = NovumError.Network(SocketTimeoutException())
        assertEquals(PlaybackRecoveryAction.RetryPlayback, resolvePlaybackRecovery(network))
        assertEquals(PlaybackRecoveryAction.ShowFailure, resolvePlaybackRecovery(network, networkRetryUsed = true))
        assertEquals(PlaybackRecoveryAction.ShowFailure, resolvePlaybackRecovery())
    }

    @Test
    fun localPlaybackPreparationKeepsTheRequestedPositionAndPausedIntent() {
        for (playing in listOf(false, true)) {
            val fake = FakePlayer(playing)
            fake.player.preparePlayback(plan(), subtitlesEnabled = true)
            assertEquals(playing, fake.playWhenReady)
            assertEquals(120_000L, fake.positionMs)
            assertEquals(plan(), fake.mediaItem?.localConfiguration?.tag)
            assertEquals(listOf("setMediaItem", "prepare"), fake.operations)

            val continuity = PlaybackContinuity()
            continuity.replace(fake.player)
            val active = continuity.playbackPlan(requireNotNull(fake.player.activePlaybackPlan()))
            continuity.onPlaybackIntent(fake.player, playing)
            fake.positionMs = 187_000L
            fake.volume = 0f
            continuity.prepareReplacement()
            val replacement = FakePlayer(!playing)
            continuity.replace(replacement.player)
            val inherited = continuity.playbackPlan(active)
            replacement.player.preparePlayback(inherited, true, continuity.startPosition(inherited))
            assertEquals(187_000L, replacement.positionMs)
            assertEquals(playing, replacement.playWhenReady)
            assertEquals(0f, replacement.volume, 0f)
            // A deferred player error can outlive the original clock. Preserve its snapshot once.
            replacement.positionMs = 0L
            continuity.prepareReplacement(positionMs = 192_000L)
            assertEquals(192_000L, continuity.startPosition(inherited))
            assertEquals(inherited.startPositionMs, continuity.startPosition(inherited))
        }
    }

    @Test
    fun failedPlaybackCheckpointPreservesLocalPositionAndStopsOnlyOnce() {
        val fake = FakePlayer(false)
        fake.player.preparePlayback(plan(), subtitlesEnabled = false)
        val checkpoints = PlaybackCheckpoints()
        checkpoints.attach(fake.player)
        // The user sought from 120s to 131s. ExoPlayer still exposes the old position,
        // then clears its clock before fetching the replacement plan also fails.
        checkpoints.holdFailedPosition(fake.player, 131_000L)
        assertEquals(131_000L, checkpoints.captureActive()?.positionMs)
        fake.positionMs = 0L
        // Another key press during the retry changes the checkpoint, even if the next line fails.
        checkpoints.holdFailedPosition(fake.player, 141_000L)
        val snapshot = requireNotNull(checkpoints.capture(fake.player))
        fake.player.stopFailedPlayback()
        assertEquals(141_000L, snapshot.positionMs)
        assertEquals(240_000L, snapshot.durationMs)
        assertNull(fake.mediaItem)

        val stopped = mutableListOf<Long>()
        checkpoints.reportStopped(report = stopped::add)
        checkpoints.reportStopped(report = stopped::add)
        assertEquals(listOf(141_000L), stopped)

        fake.player.preparePlayback(snapshot.plan.copy(startPositionMs = snapshot.positionMs), false)
        assertFalse(fake.playWhenReady)
        assertEquals(141_000L, fake.positionMs)
        fake.positionMs = 135_000L
        assertEquals(135_000L, checkpoints.captureActive()?.positionMs)
        // A successful retry on the same player and plan must use the new clock.
        val samePlan = requireNotNull(fake.player.activePlaybackPlan())
        checkpoints.holdFailedPosition(fake.player, 145_000L)
        fake.player.preparePlayback(samePlan, false, 145_000L)
        fake.positionMs = 148_000L
        checkpoints.detach(fake.player)
        fake.player.release()
        assertEquals(148_000L, checkpoints.captureActive()?.positionMs)
    }

    @Test
    fun aNewVersionCannotInheritThePreviousPlansClockOrPreview() {
        val fake = FakePlayer(false)
        val previous = plan()
        val checkpoints = PlaybackCheckpoints()
        checkpoints.attach(fake.player)
        fake.player.preparePlayback(previous, false)
        checkpoints.trackSeek(previous, androidx.compose.runtime.mutableStateOf(130_000L))
        assertEquals(130_000L, checkpoints.positionFor(previous))
        checkpoints.holdFailedPosition(fake.player, 120_000L)
        val replacement = previous.copy(mediaSourceId = "new", startPositionMs = 131_000L)
        fake.player.preparePlayback(replacement, false)
        assertNull(checkpoints.failedPositionFor(fake.player))
        assertNull(checkpoints.positionFor(previous))
        assertEquals(131_000L, checkpoints.positionFor(replacement))
    }

    @Test
    fun checkpointsKeepCompletionRulesAndIgnoreAnUnstartedPlayer() {
        val checkpoints = PlaybackCheckpoints()
        val stopped = mutableListOf<Long>()
        checkpoints.capture(FakePlayer(true).player)
        checkpoints.reportStopped(report = stopped::add)
        assertTrue(stopped.isEmpty())

        checkpoints.save(PlaybackCheckpoint(plan(), 229_000L, 240_000L))
        checkpoints.reportFinished(report = stopped::add)
        assertEquals(listOf(240_000L), stopped)
        assertEquals(240_000L, PlaybackCheckpoint(plan(), 229_000L, 240_000L).stopPosition(false))
    }

    private fun gatewayFailure(status: Int) = PlaybackException("HTTP request failed",
        HttpDataSource.InvalidResponseCodeException(status, "gateway", null, emptyMap(),
            DataSpec.Builder().setUri("https://media.example/stream").build(), byteArrayOf()),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)

    private fun plan() = PlaybackPlan(
        url = "https://media.example/stream", method = PlayMethod.DirectPlay,
        audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
        durationMs = 240_000, startPositionMs = 120_000, mediaSourceId = "actual-source",
    )

    private class FakePlayer(initialIntent: Boolean) {
        var playWhenReady = initialIntent
        var isPlaying = initialIntent
        var mediaItem: MediaItem? = null
        var positionMs = 0L
        var volume = 1f
        var released = false
        val operations = mutableListOf<String>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            check(!released || method.name !in setOf("getCurrentMediaItem", "getCurrentPosition", "getDuration"))
            when (method.name) {
                "getPlayWhenReady" -> playWhenReady
                "getCurrentMediaItem" -> mediaItem
                "getCurrentPosition" -> positionMs
                "getVolume" -> volume
                "setVolume" -> { volume = args!![0] as Float; null }
                "getDuration" -> 240_000L
                "setPlayWhenReady" -> { playWhenReady = args!![0] as Boolean; null }
                "setMediaItem" -> {
                    operations += "setMediaItem"
                    mediaItem = args!![0] as MediaItem
                    positionMs = args[1] as Long
                    null
                }
                "prepare" -> { operations += "prepare"; playWhenReady = true; null }
                "stop" -> { operations += "stop"; isPlaying = false; null }
                "clearMediaItems" -> { operations += "clearMediaItems"; mediaItem = null; positionMs = 0L; null }
                "release" -> { released = true; positionMs = 0L; operations += "release"; null }
                "equals" -> false
                "hashCode" -> 1
                "toString" -> "FakePlayer"
                else -> null
            }
        } as Player
    }
}
