package com.novum.tv.ui.screen.player

import com.novum.tv.data.repository.uhd.WatchPartyMedia
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.core.error.NovumError
import org.junit.Assert.*
import org.junit.Test

class WatchPartyPlaybackTest {
    private val room = WatchPartyRoom("room", "04281736", "host", WatchPartyMedia("movie", "raw", "asset"),
        emptyList(), "playing", 120_000L, 100_000L, 1.25f, true, 1, 1, 2, false, 10)

    @Test fun aFailedVersionReadRetriesTheUnchangedRoomTargetAfterBackoff() {
        val retry = WatchPartyVersionRetry()
        assertTrue(retry.shouldRequest(room, false, null, 0L))
        assertFalse(retry.shouldRequest(room, true, null, 3_000L))
        assertFalse(retry.shouldRequest(room, false, NovumError.Network(), 1_999L))
        assertTrue(retry.shouldRequest(room, false, NovumError.Network(), 2_000L))
        assertFalse(retry.shouldRequest(room, false, NovumError.Network(), 5_999L))
        assertTrue(retry.shouldRequest(room, false, NovumError.Network(), 6_000L))
        retry.reset() // Successful alignment or a reconnection starts a fresh sync attempt.
        assertTrue(retry.shouldRequest(room, false, null, 6_001L))
    }

    @Test fun unauthorizedVersionReadsWaitForReconnectionOrANewMediaEpoch() {
        val retry = WatchPartyVersionRetry()
        assertTrue(retry.shouldRequest(room, false, null, 0L))
        assertFalse(retry.shouldRequest(room, false, NovumError.Unauthorized(), 60_000L))
        assertTrue(retry.shouldRequest(room.copy(epoch = room.epoch + 1), false, null, 60_001L))
    }

    @Test fun followerCompensatesClockAndRateWithoutRepeatedSmallSeeks() {
        val smallDrift = partyCorrection(room, 101_000L, 121_000L)
        assertNull(smallDrift.positionMs)
        assertTrue(smallDrift.playing)
        assertEquals(1.25f, smallDrift.rate)
        assertEquals(121_250L, partyCorrection(room, 101_000L, 100_000L).positionMs)
    }

    @Test fun aligningAndDisconnectedPhasesDoNotAdvanceTheTimeline() {
        for (phase in listOf("preparing", "loading", "aligning", "waiting", "paused", "buffering", "ended")) {
            val correction = partyCorrection(room.copy(phase = phase), 150_000L, 10_000L)
            assertFalse(correction.playing)
            assertEquals(120_000L, correction.positionMs)
        }
    }

    @Test fun rejectedStatusIsRetriedUntilTheSocketAcceptsIt() {
        val publisher = WatchPartyStatusPublisher()
        var attempts = 0
        val send: (String) -> Boolean = { attempts++; attempts > 1 }

        publisher.publish(room, "ready", send)
        publisher.publish(room, "ready", send)
        publisher.publish(room, "ready", send)

        assertEquals(2, attempts)
    }

    @Test fun aNewMediaEpochAndAReconnectionRepublishTheSameReadiness() {
        val publisher = WatchPartyStatusPublisher()
        val sent = mutableListOf<String>()
        val send: (String) -> Boolean = { sent += it; true }

        publisher.publish(room, "ready", send)
        publisher.publish(room.copy(revision = room.revision + 1), "ready", send)
        publisher.publish(room.copy(epoch = room.epoch + 1), "ready", send)
        publisher.reset()
        publisher.publish(room.copy(epoch = room.epoch + 1), "ready", send)

        assertEquals(listOf("ready", "ready", "ready"), sent)
    }
}
