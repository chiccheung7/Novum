package com.novum.tv.ui.screen.player

import androidx.compose.runtime.BroadcastFrameClock
import androidx.media3.common.FlagSet
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmuPlaybackClockBindingTest {
    @Test
    fun everyVsyncAt90And144HzProducesContinuousPositionsFromCoarseSamples() = runTest {
        for (refreshRate in listOf(90, 144)) {
            val player = ClockPlayer().apply { positionMs = 10_000L }
            val frames = BroadcastFrameClock()
            val positions = mutableListOf<Long>()
            val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
            try {
                runCurrent()
                assertEquals(1, player.listeners.size)
                for (frame in 0..refreshRate * 2) {
                    val frameNanos = (frame * 1_000_000_000.0 / refreshRate).roundToLong()
                    val elapsedMs = frameNanos / 1_000_000L
                    player.positionMs = 10_000L + elapsedMs / 40L * 40L
                    frames.sendFrame(frameNanos)
                    runCurrent()
                    assertEquals("Each Vsync must reach the overlay callback", frame + 1, positions.size)
                    assertTrue(abs(positions.last() - (10_000L + elapsedMs)) <= 1L)
                    if (frame > 0) assertTrue("Coarse player samples must not freeze a display frame", positions[frame] > positions[frame - 1])
                }
            } finally {
                binding.cancelAndJoin()
            }
            assertEquals(1, player.removals)
            assertTrue(player.listeners.isEmpty())
        }
    }

    @Test
    fun positionAndMediaEventsResetEvenSmallDiscontinuitiesOnTheNextFrame() = runTest {
        val player = ClockPlayer().apply { positionMs = 1_000L }
        val frames = BroadcastFrameClock()
        val positions = mutableListOf<Long>()
        val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
        try {
            runCurrent()
            frames.sendFrame(0L)
            runCurrent()
            player.positionMs = 1_010L
            frames.sendFrame(ms(16))
            runCurrent()
            assertEquals(1_016L, positions.last())

            player.positionMs = 995L
            player.events(Player.EVENT_POSITION_DISCONTINUITY)
            frames.sendFrame(ms(32))
            runCurrent()
            assertEquals("A small seek cannot be hidden by the synchronization tolerance", 995L, positions.last())
            player.positionMs = 1_005L
            frames.sendFrame(ms(48))
            runCurrent()
            assertEquals(1_011L, positions.last())

            // Keep the new item close enough that the generic large-jump fallback
            // cannot make this pass if the media-transition listener is removed.
            player.positionMs = 1_000L
            player.events(Player.EVENT_MEDIA_ITEM_TRANSITION)
            frames.sendFrame(ms(64))
            runCurrent()
            assertEquals("The new item starts with its own media position", 1_000L, positions.last())
        } finally {
            binding.cancelAndJoin()
        }
    }

    @Test
    fun pauseAndBufferingFreezeAtTheRealPositionAndReadyResumesWithoutCatchup() = runTest {
        val player = ClockPlayer().apply { positionMs = 1_000L }
        val frames = BroadcastFrameClock()
        val positions = mutableListOf<Long>()
        val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
        try {
            runCurrent()
            frames.sendFrame(0L)
            runCurrent()
            player.positionMs = 1_010L
            frames.sendFrame(ms(16))
            runCurrent()
            assertEquals(1_016L, positions.last())

            player.playWhenReady = false
            player.events(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)
            for (time in listOf(32L, 48L)) {
                frames.sendFrame(ms(time))
                runCurrent()
                assertEquals(1_010L, positions.last())
            }
            player.playWhenReady = true
            player.playbackState = Player.STATE_BUFFERING
            player.events(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)
            for (time in listOf(64L, 80L)) {
                frames.sendFrame(ms(time))
                runCurrent()
                assertEquals(1_010L, positions.last())
            }

            player.playbackState = Player.STATE_READY
            player.positionMs = 1_015L
            player.events(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()
            frames.sendFrame(ms(96))
            runCurrent()
            assertEquals(1_015L, positions.last())
            player.positionMs = 1_025L
            frames.sendFrame(ms(112))
            runCurrent()
            assertEquals(1_031L, positions.last())
        } finally {
            binding.cancelAndJoin()
        }
    }

    @Test
    fun pausedTimelineSleepsUntilASeekOrPlaybackChangeAndDetachesCleanly() = runTest {
        val player = ClockPlayer().apply { playWhenReady = false }
        val frames = BroadcastFrameClock()
        val positions = mutableListOf<Long>()
        val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
        try {
            runCurrent()
            frames.sendFrame(0L)
            runCurrent()
            repeat(60) { frames.sendFrame(ms(16L * (it + 1))); runCurrent() }
            assertEquals(listOf(0L), positions)
            player.positionMs = 4_000L
            player.events(Player.EVENT_POSITION_DISCONTINUITY)
            runCurrent()
            frames.sendFrame(ms(1_000L))
            runCurrent()
            assertEquals(listOf(0L, 4_000L), positions)
            player.playWhenReady = true
            player.events(Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()
            frames.sendFrame(ms(1_016L))
            runCurrent()
            frames.sendFrame(ms(1_032L))
            runCurrent()
            assertEquals(4_016L, positions.last())
        } finally {
            binding.cancelAndJoin()
        }
        assertTrue(player.listeners.isEmpty())
    }

    @Test
    fun playbackParameterEventsChangeTheFollowingFrameSlopeWithoutResettingPosition() = runTest {
        val player = ClockPlayer().apply { positionMs = 1_000L }
        val frames = BroadcastFrameClock()
        val positions = mutableListOf<Long>()
        val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
        try {
            runCurrent()
            frames.sendFrame(0L)
            runCurrent()
            player.positionMs = 1_100L
            player.speed = 2f
            player.events(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)
            frames.sendFrame(ms(100))
            runCurrent()
            assertEquals(1_100L, positions.last())
            player.positionMs = 1_130L
            frames.sendFrame(ms(116))
            runCurrent()
            assertEquals(1_132L, positions.last())
            player.positionMs = 1_160L
            player.speed = 0.5f
            player.events(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)
            frames.sendFrame(ms(132))
            runCurrent()
            assertEquals(1_164L, positions.last())
            player.positionMs = 1_170L
            frames.sendFrame(ms(148))
            runCurrent()
            assertEquals(1_172L, positions.last())
        } finally {
            binding.cancelAndJoin()
        }
    }

    @Test
    fun cancellationRemovesItsListenerAndStopsAllFollowingFrameCallbacks() = runTest {
        val player = ClockPlayer().apply { positionMs = 1_000L }
        val frames = BroadcastFrameClock()
        val positions = mutableListOf<Long>()
        val binding = launch(frames) { trackDanmuPlaybackPosition(player.player, positions::add) }
        runCurrent()
        assertEquals(1, player.listeners.size)
        frames.sendFrame(0L)
        runCurrent()
        assertEquals(listOf(1_000L), positions)

        binding.cancelAndJoin()
        assertTrue(player.listeners.isEmpty())
        assertEquals(1, player.removals)
        player.positionMs = 30_000L
        player.events(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)
        frames.sendFrame(ms(16))
        frames.sendFrame(ms(32))
        runCurrent()
        assertEquals("No orphan frame callback may update the disposed overlay", listOf(1_000L), positions)
        assertEquals(1, player.removals)
    }

    private class ClockPlayer {
        var positionMs = 0L
        var playWhenReady = true
        var playbackState = Player.STATE_READY
        var speed = 1f
        var removals = 0
        val listeners = mutableSetOf<Player.Listener>()
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentPosition" -> positionMs
                "isPlaying" -> playWhenReady && playbackState == Player.STATE_READY
                "getPlaybackParameters" -> PlaybackParameters(speed)
                "addListener" -> { listeners += args!![0] as Player.Listener; null }
                "removeListener" -> {
                    check(listeners.remove(args!![0] as Player.Listener))
                    removals++
                    null
                }
                else -> error("Unexpected player access: ${method.name}")
            }
        } as Player

        fun events(vararg flags: Int) {
            val eventFlags = FlagSet.Builder().apply { flags.forEach { add(it) } }.build()
            val events = Player.Events(eventFlags)
            listeners.toList().forEach { it.onEvents(player, events) }
        }
    }

    private fun ms(value: Long): Long = value * 1_000_000L
}
