package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerMarkerAutoSkipTest {
    private val duration = 1_200_000L

    @Test
    fun skipsAnIntroOnceAndLetsAManualRewindReplayIt() {
        val session = PlayerMarkerAutoSkip()
        assertEquals(MarkerSkipAction.Intro(80_000L), session.next(0L))
        assertNull(session.next(1_000L))
        assertNull(session.next(80_000L))
        assertNull(session.next(10_000L))
    }

    @Test
    fun resumingAfterTheIntroDoesNotMakeALaterRewindJumpForward() {
        val session = PlayerMarkerAutoSkip()
        assertNull(session.next(180_000L))
        assertNull(session.next(10_000L))
    }

    @Test
    fun switchesApplyIndependentlyAndCanBeEnabledInTheCurrentSession() {
        val session = PlayerMarkerAutoSkip()
        assertNull(session.next(10_000L, introEnabled = false))
        assertEquals(MarkerSkipAction.Intro(80_000L), session.next(10_000L))
        assertNull(session.next(1_100_000L, outroEnabled = false))
        assertEquals(MarkerSkipAction.Outro(duration), session.next(1_100_000L))
        assertNull(session.next(1_100_500L))
    }

    @Test
    fun aNewSessionAppliesTheSameSharedMarkersAgain() {
        assertEquals(MarkerSkipAction.Intro(80_000L), PlayerMarkerAutoSkip().next(0L))
        assertEquals(MarkerSkipAction.Intro(80_000L), PlayerMarkerAutoSkip().next(0L))
    }

    @Test
    fun removingAndRemarkingAnIntroAppliesTheNewMarker() {
        val session = PlayerMarkerAutoSkip()
        assertEquals(MarkerSkipAction.Intro(80_000L), session.next(0L))
        assertNull(session.nextAction(0L, duration, null, null, true, true))
        assertEquals(MarkerSkipAction.Intro(80_000L), session.next(0L))
        assertEquals(MarkerSkipAction.Intro(90_000L), session.nextAction(0L, duration, 90_000L, null, true, true))
    }

    @Test
    fun theOutroTriggersOnlyAtTheSavedPointAndNeverRepeatedly() {
        val session = PlayerMarkerAutoSkip()
        assertNull(session.next(1_099_999L))
        assertEquals(MarkerSkipAction.Outro(duration), session.next(1_100_000L))
        assertNull(session.next(1_150_000L))
        assertNull(session.next(1_100_000L))
    }

    @Test
    fun unknownDurationOrInvalidPositionsDoNotConsumeTheMarker() {
        val session = PlayerMarkerAutoSkip()
        for (invalidDuration in listOf(0L, -1L)) {
            assertNull(session.nextAction(0L, invalidDuration, 80_000L, null, true, true))
        }
        assertNull(session.next(-1L))
        assertNull(session.next(duration))
        assertEquals(MarkerSkipAction.Intro(80_000L), session.next(0L))
    }

    @Test
    fun zeroNegativeOrOutOfBoundsMarkersCannotSkipTheMovie() {
        for (invalid in listOf(null, -1L, 0L, duration, duration + 1)) {
            assertNull(PlayerMarkerAutoSkip().nextAction(0L, duration, invalid, invalid, true, true))
            assertNull(PlayerMarkerAutoSkip().nextAction(duration - 1, duration, invalid, invalid, true, true))
        }
    }

    @Test
    fun reversedMarkersCannotTreatTheMainFeatureAsAnOutro() {
        assertNull(PlayerMarkerAutoSkip().nextAction(90_000L, duration, 80_000L, 50_000L, true, true))
    }

    private fun PlayerMarkerAutoSkip.next(
        position: Long,
        introEnabled: Boolean = true,
        outroEnabled: Boolean = true,
    ) = nextAction(position, duration, 80_000L, 1_100_000L, introEnabled, outroEnabled)
}
