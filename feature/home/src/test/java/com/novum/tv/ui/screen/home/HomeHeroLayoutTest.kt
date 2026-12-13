package com.novum.tv.ui.screen.home

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeHeroLayoutTest {

    @Test
    fun heroScalesWithinUsableHeights() {
        assertEquals(284.dp, adaptiveHeroInfoZoneHeight(400.dp))
        assertEquals(297f, adaptiveHeroInfoZoneHeight(540.dp).value, 0.1f)
        assertEquals(594.dp, adaptiveHeroInfoZoneHeight(1080.dp))
        assertEquals(600.dp, adaptiveHeroInfoZoneHeight(1200.dp))
    }

    @Test
    fun fourCardsAndTheirGapsFitTheSafeArea() {
        assertEquals(199.dp, homeResumeCardWidth(844.dp))
        assertEquals(3, homeResumeColumns(600.dp))
        assertEquals(2, homeResumeColumns(480.dp))
        assertEquals(1, homeResumeColumns(280.dp))
    }
}
