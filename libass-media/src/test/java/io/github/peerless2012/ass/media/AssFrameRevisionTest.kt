package io.github.peerless2012.ass.media

import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import io.github.peerless2012.ass.media.widget.AssDrawQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AssFrameRevisionTest {
    @Test fun repeatedTicksAreSkippedButPausedRefreshDelayAndClockResetStillDraw() {
        val handler = AssHandler()
        try {
            handler.setClockEnabled(true)
            val requests = mutableListOf<Long>()
            handler.frameCallback = requests::add
            repeat(100) { handler.videoTime = 1_000_000L }
            assertEquals(listOf(1_000_000L), requests)
            handler.requestRender()
            handler.resetClock(1_000_000L)
            handler.subtitleDelayUs = 100_000L
            handler.videoTime = 1_000_000L
            handler.videoTime = 1_000_001L
            assertEquals(listOf(1_000_000L, 1_000_000L, 1_000_000L, 900_000L, 900_001L), requests)
        } finally {
            handler.release()
        }
    }

    @Test fun drawQueueKeepsOnePendingMessageAndAllowsRefreshWhileDrawing() {
        var messages = 0
        val queue = AssDrawQueue { messages++ }
        repeat(100) { queue.request(it.toLong()) }
        assertEquals(1, messages)
        assertEquals(99L, queue.beginDraw())
        // A newly arrived cue at the same time still needs to reach the display.
        queue.request(99L)
        assertEquals(2, messages)
        queue.request(0L)
        assertEquals(2, messages)
        assertEquals(0L, queue.beginDraw())
    }

    @Test fun ordinaryPlaybackTicksDoNotInvalidateAnInFlightFrame() {
        val handler = AssHandler()
        handler.setClockEnabled(true)
        val frame = handler.frameRevision()
        handler.videoTime = 1_000_000
        handler.videoTime = 1_010_000
        assertTrue(handler.isFrameCurrent(frame))
        handler.release()
    }

    @Test fun seekInvalidatesOldFrameButSamePausedPositionDoesNot() {
        val handler = AssHandler()
        handler.videoTime = 1_000_000
        val old = handler.frameRevision()
        handler.resetClock(2_000_000)
        assertFalse(handler.isFrameCurrent(old))
        val current = handler.frameRevision()
        handler.resetClock(2_000_000)
        assertTrue(handler.isFrameCurrent(current))
        handler.release()
    }

    @Test fun fontScaleAndDelayChangesInvalidatePreviouslyDrawnImages() {
        val handler = AssHandler()
        val initial = handler.frameRevision()
        handler.setFontScale(1.25f)
        assertFalse(handler.isFrameCurrent(initial))
        val scaled = handler.frameRevision()
        handler.subtitleDelayUs = 200_000
        assertFalse(handler.isFrameCurrent(scaled))
        val delayed = handler.frameRevision()
        handler.subtitleDelayUs = 200_000
        handler.setFontScale(1.25f)
        assertTrue(handler.isFrameCurrent(delayed))
        handler.release()
    }

    @Test fun trackClearClockDisableAndReleaseEachRejectPreviouslyQueuedFrames() {
        val handler = AssHandler()
        handler.setClockEnabled(true)
        val selected = handler.frameRevision()
        handler.onTracksChanged(Tracks.EMPTY)
        assertFalse(handler.isFrameCurrent(selected))
        val cleared = handler.frameRevision()
        handler.setClockEnabled(false)
        assertFalse(handler.isFrameCurrent(cleared))
        val disabled = handler.frameRevision()
        handler.release()
        assertFalse(handler.isFrameCurrent(disabled))
    }

    @Test fun refreshUsesCurrentClockAndDelayEvenWhenPreviousRequestsRemainQueued() {
        val handler = AssHandler()
        val requests = mutableListOf<Long>()
        handler.frameCallback = requests::add
        handler.setClockEnabled(true)
        handler.resetClock(1_000_000)
        handler.subtitleDelayUs = 250_000
        assertEquals(750_000L, requests.last())
        handler.resetClock(3_000_000)
        assertEquals(2_750_000L, requests.last())
        handler.release()
    }
}
