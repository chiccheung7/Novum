package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import java.lang.reflect.Proxy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerTimelineTest {
    @Test
    fun directPlaybackUsesOneTimelineForPositionBufferAndDuration() {
        val plan = plan()
        val player = player(plan, position = 62_000, buffered = 72_000, localDuration = 3_600_000)
        assertEquals(62_000L, player.mediaPositionMs())
        assertEquals(72_000L, player.mediaBufferedPositionMs())
        assertEquals(3_600_000L, player.mediaDurationMs())
    }

    @Test
    fun playbackClockClampsUnknownPositionsAndKeepsTheKnownPlanDuration() {
        val loading = player(plan(), position = -1L, buffered = C.TIME_UNSET, localDuration = C.TIME_UNSET)
        assertEquals(0L, loading.mediaPositionMs())
        assertEquals(0L, loading.mediaBufferedPositionMs())
        assertEquals(3_600_000L, loading.mediaDurationMs())
        assertEquals(3_600_000L, player(plan(), localDuration = 4_200_500L).mediaDurationMs())
    }

    @Test
    fun seekableDirectPlaybackSeeksLocallyAndClampsNegativeTargets() {
        val seeks = mutableListOf<Long>()
        val player = player(plan(), onSeek = seeks::add)
        player.seekToMediaPosition(70_000)
        player.seekToMediaPosition(-10_000)
        assertEquals(listOf(70_000L, 0L), seeks)
    }

    @Test
    fun unseekableDirectPlaybackDoesNotRequestAReplacementServerStream() {
        val seeks = mutableListOf<Long>()
        val player = player(plan(), seekable = false, onSeek = seeks::add)
        player.seekToMediaPosition(70_000)
        assertEquals(emptyList<Long>(), seeks)
    }

    @Test
    fun repeatedKeysAccumulateAgainstThePendingTargetAndRespectBothEnds() {
        var target: Long? = null
        repeat(3) { target = playbackSeekTarget(60_000, target, 10_000, 95_000) }
        assertEquals(90_000L, target)
        target = playbackSeekTarget(60_000, target, 30_000, 95_000)
        assertEquals(95_000L, target)
        assertEquals(0L, playbackSeekTarget(60_000, target, -120_000, 95_000))
        assertEquals(70_000L, playbackSeekTarget(60_000, null, 10_000, 0))
        // The duration arrived after a burst. Reverse from the actual end immediately.
        assertEquals(55_000L, playbackSeekTarget(0, 70_000, -5_000, 60_000))
    }

    @Test
    fun thumbMovesOnEveryStepNearBothEndsOfALongVideo() {
        for (radius in listOf(4f, 7f)) {
            fun x(seconds: Int) = playbackThumbX(700f, radius, seconds / 6_000f)
            assertEquals(radius, x(0), 0.001f)
            assertEquals(350f, x(3000), 0.001f)
            assertEquals(700f - radius, x(6000), 0.001f)
            for (seconds in 0..55 step 5) {
                assertTrue(x(seconds + 5) > x(seconds))
                assertTrue(x(6000 - seconds - 5) < x(6000 - seconds))
            }
        }
    }

    @Test
    fun localSeekMustReachTheTargetBeforeTheOptimisticThumbCanBeCleared() {
        assertEquals(true, playbackSeekReached(66_000, 65_000))
        assertEquals(false, playbackSeekReached(61_000, 65_000))
        assertEquals(true, playbackSeekReached(57_000, 55_000))
        assertEquals(false, playbackSeekReached(60_000, 55_000))
    }

    @Test
    fun anIdlePlayerDoesNotAcceptSeeksAgainstItsOldTimelineOrKeepThePreviewPending() = runTest {
        val stopped = player(plan(), state = { Player.STATE_IDLE }, onSeek = { error("Unexpected seek") })
        val reached = withTimeout(2_000L) { stopped.confirmLocalSeek(15_000L) { true } }
        assertEquals(false, reached)
    }

    @Test
    fun aLongBufferAfterDispatchDoesNotSpendTheRetryOrRejectTheSeek() = runTest {
        var state = Player.STATE_READY
        var position = 0L
        val seeks = mutableListOf<Long>()
        val stream = player(plan(), state = { state }, currentPosition = { position }, onSeek = { target ->
            seeks += target
            state = Player.STATE_BUFFERING
            launch {
                delay(3_000L)
                position = target
                state = Player.STATE_READY
            }
        })
        val reached = withTimeout(4_000L) { stream.confirmLocalSeek(15_000L) { true } }
        assertEquals(true, reached)
        assertEquals(listOf(15_000L), seeks)
    }

    @Test
    fun smallReversalsAreNotConfirmedByTheUnchangedClock() = runTest {
        for (target in listOf(7_000L, 12_000L)) {
            var position = 10_000L
            val seeks = mutableListOf<Long>()
            val stream = player(plan(), currentPosition = { position }, onSeek = {
                seeks += it
                if (seeks.size == 2) position = it
            })
            assertEquals(true, withTimeout(2_000L) { stream.confirmLocalSeek(target) { true } })
            assertEquals(listOf(target, target), seeks)
            assertEquals(target, position)
        }
    }

    @Test
    fun aPlayerIgnoringEverySeekGetsOnlyOneRetryAndReleasesThePreview() = runTest {
        val seeks = mutableListOf<Long>()
        val stream = player(plan(), onSeek = seeks::add)
        val reached = withTimeout(2_000L) { stream.confirmLocalSeek(15_000L) { true } }
        assertEquals(false, reached)
        assertEquals(listOf(15_000L, 15_000L), seeks)
    }

    @Test
    fun unknownDurationDoesNotInventACompleteRuntime() {
        assertEquals(0L, player(plan().copy(durationMs = null), localDuration = C.TIME_UNSET).mediaDurationMs())
        assertEquals(30_000L, player(plan().copy(durationMs = null), localDuration = 30_000).mediaDurationMs())
    }

    private fun plan() = PlaybackPlan(
        "https://example.test/stream", PlayMethod.DirectPlay, emptyList(), emptyList(), emptyList(),
        3_600_000, 0,
    )

    private fun player(
        plan: PlaybackPlan, position: Long = 0, buffered: Long = 0, localDuration: Long = 0,
        seekable: Boolean = true, onSeek: (Long) -> Unit = {},
        state: () -> Int = { Player.STATE_READY }, currentPosition: () -> Long = { position },
    ): Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getCurrentMediaItem" -> MediaItem.Builder().setUri(plan.url).setTag(plan).build()
            "getCurrentPosition" -> currentPosition()
            "getPlaybackState" -> state()
            "getPlayerError" -> null
            "getBufferedPosition" -> buffered
            "getDuration" -> localDuration
            "isCurrentMediaItemSeekable" -> seekable
            "seekTo" -> { onSeek(args!![0] as Long); null }
            else -> error("Unexpected Player call: ${method.name}")
        }
    } as Player
}
