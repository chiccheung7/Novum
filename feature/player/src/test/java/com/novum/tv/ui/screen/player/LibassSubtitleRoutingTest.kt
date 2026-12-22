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
        assertEquals(0.7f, libassFontScale(0), 0f)
        assertEquals(0.85f, libassFontScale(1), 0f)
        assertEquals(1.23f, libassFontScale(3), 0f)
        assertEquals(1.54f, libassFontScale(4), 0f)
        assertEquals(0.7f, libassFontScale(Int.MIN_VALUE), 0f)
        assertEquals(1.54f, libassFontScale(Int.MAX_VALUE), 0f)
    }
}
