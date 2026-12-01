package com.novum.tv.ui.screen.player

import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibassSubtitleRoutingTest {
    private val directPlan = PlaybackPlan(
        url = "https://example.test/video",
        method = PlayMethod.DirectPlay,
        audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
        durationMs = null, startPositionMs = 0L,
    )

    @Test
    fun missingNativeSessionKeepsSelectedAssOnTheExistingMedia3Path() {
        assertFalse(usesLibassSubtitles(sessionAvailable = false, assSelected = true, plan = directPlan))
        assertTrue(usesLibassSubtitles(sessionAvailable = true, assSelected = true, plan = directPlan))
    }

    @Test
    fun switchingAwayFromAssRemovesItsIndependentLayer() {
        assertFalse(usesLibassSubtitles(sessionAvailable = true, assSelected = false, plan = directPlan))
    }

    @Test
    fun confirmedServerSubtitleModeAndLegacyBurnedLabelBothPreventDoubleRendering() {
        assertFalse(usesLibassSubtitles(true, true, directPlan.copy(serverSubtitleSelection = true)))
        assertFalse(usesLibassSubtitles(true, true, directPlan.copy(burnedInSubtitleLabel = "ASS")))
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
