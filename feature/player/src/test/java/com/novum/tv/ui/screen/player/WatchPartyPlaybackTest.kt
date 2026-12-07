package com.novum.tv.ui.screen.player

import com.novum.tv.data.repository.uhd.WatchPartyMedia
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import org.junit.Assert.*
import org.junit.Test

class WatchPartyPlaybackTest {
    private val room = WatchPartyRoom("room", "04281736", "host", WatchPartyMedia("movie", "raw", "asset"),
        emptyList(), "playing", 120_000L, 100_000L, 1.25f, true, 1, 1, 2, false, 10)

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
}
