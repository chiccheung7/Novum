package com.novum.tv.ui.screen.home

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeHeroLayoutTest {

    @Test
    fun heroScalesWithinUsableHeights() {
        assertEquals(300.dp, adaptiveHeroInfoZoneHeight(400.dp))
        assertEquals(334.8f, adaptiveHeroInfoZoneHeight(540.dp).value, 0.1f)
        assertEquals(669.6f, adaptiveHeroInfoZoneHeight(1080.dp).value, 0.1f)
        assertEquals(680.dp, adaptiveHeroInfoZoneHeight(1200.dp))
    }

    @Test
    fun resumeCardsKeepTheSharedLandscapeWidthAndAllowATrailingPeek() {
        assertEquals(280.dp, homeResumeCardWidth(844.dp))
        assertEquals(280.dp, homeResumeCardWidth(600.dp))
        assertEquals(200.dp, homeResumeCardWidth(200.dp))
        assertEquals(3, homeResumeColumns(844.dp))
        assertEquals(3, homeResumeColumns(600.dp))
        assertEquals(2, homeResumeColumns(480.dp))
        assertEquals(1, homeResumeColumns(280.dp))
    }
}
