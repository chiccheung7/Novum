package io.github.peerless2012.ass.media.extractor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssFontBudgetTest {
    @Test fun validatesMetadataBeforeAllocation() {
        val budget = AssFontBudget()
        assertFalse(budget.reserve(null, "font/ttf", 100))
        assertFalse(budget.reserve("", "font/ttf", 100))
        assertFalse(budget.reserve("font.ttf", null, 100))
        assertFalse(budget.reserve("font.ttf", "image/png", 100))
        assertFalse(budget.reserve("font.ttf", "font/ttf", -1))
        assertFalse(budget.reserve("font.ttf", "font/ttf", 0))
        assertTrue(budget.reserve("font.ttf", "FONT/TTF; charset=binary", 100))
    }

    @Test fun boundsIndividualAndCombinedAttachments() {
        val budget = AssFontBudget()
        val max = AssFontBudget.MAX_FONT_BYTES
        assertFalse(budget.reserve("oversize.ttf", "font/ttf", max + 1))
        assertTrue(budget.reserve("one.ttf", "font/ttf", max))
        assertTrue(budget.reserve("two.ttf", "font/ttf", max))
        assertFalse(budget.reserve("three.ttf", "font/ttf", 1))
    }

    @Test fun repeatedAttachmentsAfterSeekAreNotAllocatedTwice() {
        val budget = AssFontBudget()
        assertTrue(budget.reserve("same.ttf", "font/ttf", 1024))
        assertFalse(budget.reserve("same.ttf", "font/ttf", 1024))
    }
}
