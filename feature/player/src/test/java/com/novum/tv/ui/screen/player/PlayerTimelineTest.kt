package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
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
        assertEquals(62_000L, absolutePlaybackPosition(plan, 62_000))
        assertEquals(62_000L, localPlaybackPosition(plan, 62_000))
        assertEquals(62_000L, player.mediaPositionMs())
        assertEquals(72_000L, player.mediaBufferedPositionMs())
        assertEquals(3_600_000L, player.mediaDurationMs())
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
    }

    @Test
    fun localSeekMustReachTheTargetBeforeTheOptimisticThumbCanBeCleared() {
        assertEquals(true, playbackSeekReached(66_000, 65_000))
        assertEquals(false, playbackSeekReached(61_000, 65_000))
        assertEquals(true, playbackSeekReached(57_000, 55_000))
        assertEquals(false, playbackSeekReached(60_000, 55_000))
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
    ): Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getCurrentMediaItem" -> MediaItem.Builder().setUri(plan.url).setTag(plan).build()
            "getCurrentPosition" -> position
            "getBufferedPosition" -> buffered
            "getDuration" -> localDuration
            "isCurrentMediaItemSeekable" -> seekable
            "seekTo" -> { onSeek(args!![0] as Long); null }
            else -> error("Unexpected Player call: ${method.name}")
        }
    } as Player
}
