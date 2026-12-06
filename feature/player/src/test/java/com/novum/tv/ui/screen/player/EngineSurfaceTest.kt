package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineSurfaceTest {
    @Test fun nativeScaleModesMatchTheFlutterBridgeContract() {
        assertEquals("fit", VideoScaleMode.Fit.nativeAspectMode())
        assertEquals("fill", VideoScaleMode.Stretch.nativeAspectMode())
        assertEquals("zoom", VideoScaleMode.Crop.nativeAspectMode())
    }

    @Test fun disabledMatchingClearsPreviousHint() {
        assertEquals(0f, matchingFrameRate(false, 23.976f))
    }

    @Test fun invalidAndMissingRatesNeverReachTheSurface() {
        listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f, 300f).forEach {
            assertEquals(0f, matchingFrameRate(true, it))
        }
    }

    @Test fun matchingUsesPlaybackCadenceAndRejectsInvalidSpeed() {
        assertEquals(47.952f, matchingFrameRate(true, 23.976f, 2f))
        assertEquals(0f, matchingFrameRate(false, 23.976f, 2f))
        listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f, 20f).forEach {
            assertEquals(0f, matchingFrameRate(true, 24f, it))
        }
    }

    @Test fun filmAndTelevisionRatesKeepTheirExactCadence() {
        listOf(23.976f, 24f, 25f, 29.97f, 50f, 59.94f, 60f).forEach {
            assertEquals(it, matchingFrameRate(true, it))
        }
    }
}
