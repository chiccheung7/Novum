package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibassSubtitleRoutingTest {
    @Test
    fun missingLibassSessionLeavesSubtitleRenderingToMedia3() {
        assertFalse(usesLibassSubtitles(sessionAvailable = false, assSelected = true))
        assertTrue(usesLibassSubtitles(sessionAvailable = true, assSelected = true))
    }

    @Test
    fun switchingAwayFromAssRemovesItsIndependentLayer() {
        assertFalse(usesLibassSubtitles(sessionAvailable = true, assSelected = false))
    }

    @Test
    fun selectedAssUsesTheLocalLibassRenderingLayer() {
        assertTrue(usesLibassSubtitles(true, true))
    }

    @Test
    fun standardSizePreservesAuthorsScaleAndOtherSizesScaleBothLanguagesTogether() {
        assertEquals(1f, libassFontScale(2), 0f)
        assertEquals(0.8f, libassFontScale(1), 0f)
        assertEquals(1.25f, libassFontScale(3), 0f)
        assertEquals(1.5f, libassFontScale(4), 0f)
        assertEquals(0.8f, libassFontScale(Int.MIN_VALUE), 0f)
        assertEquals(1.5f, libassFontScale(Int.MAX_VALUE), 0f)
    }
}
