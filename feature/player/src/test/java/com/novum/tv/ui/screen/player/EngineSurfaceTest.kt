package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineSurfaceTest {
    @Test fun disabledMatchingClearsPreviousHint() {
        assertEquals(0f, matchingFrameRate(false, 23.976f))
    }

    @Test fun invalidAndMissingRatesNeverReachTheSurface() {
        listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f, 300f).forEach {
            assertEquals(0f, matchingFrameRate(true, it))
        }
    }

    @Test fun filmAndTelevisionRatesKeepTheirExactCadence() {
        listOf(23.976f, 24f, 25f, 29.97f, 50f, 59.94f, 60f).forEach {
            assertEquals(it, matchingFrameRate(true, it))
        }
    }
}
