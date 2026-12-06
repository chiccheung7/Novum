package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerAutoNextTest {
    @Test
    fun switchesFiveSecondsBeforeEnd() {
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L))
    }

    @Test
    fun rememberedOutroMarkerOverridesTheFallbackSwitchPoint() {
        assertEquals(1_100_000L, computeAutoNextSwitchAt(1_200_000L, 1_100_000L))
    }

    @Test
    fun invalidOutroMarkerUsesTheFallbackSwitchPoint() {
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L, 1_300_000L))
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L, 0L))
    }

    @Test
    fun anOutroBeforeOrAtTheIntroCannotSkipTheMainFeature() {
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L, 50_000L, introEndMs = 80_000L))
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L, 80_000L, introEndMs = 80_000L))
        assertEquals(1_100_000L, computeAutoNextSwitchAt(1_200_000L, 1_100_000L, introEndMs = 80_000L))
    }

    @Test
    fun disablingMarkerSkippingKeepsNormalEndOfEpisodeAutoplay() {
        assertEquals(1_195_000L, computeAutoNextSwitchAt(1_200_000L, 1_100_000L, autoSkipMarkers = false))
    }

    @Test
    fun unknownDurationDisablesAutoNext() {
        assertNull(computeAutoNextSwitchAt(0L))
        assertNull(computeAutoNextSwitchAt(-1L))
    }

    @Test
    fun shortClipsDoNotSwitchImmediatelyAtStart() {
        assertNull(computeAutoNextSwitchAt(5_000L))
        assertNull(computeAutoNextSwitchAt(1_000L))
        assertEquals(1L, computeAutoNextSwitchAt(5_001L))
    }
}
