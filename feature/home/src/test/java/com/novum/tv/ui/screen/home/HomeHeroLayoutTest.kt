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
    fun resumeCardsRestoreVersion030SizingAcrossInterfaceSizes() {
        assertEquals(199.dp, homeResumeCardWidth(844.dp))
        assertEquals(568f / 3f, homeResumeCardWidth(600.dp).value, 0.001f)
        assertEquals(200.dp, homeResumeCardWidth(200.dp))
        assertEquals(232.dp, homeResumeCardWidth(480.dp))
        assertEquals(16.dp, HOME_RESUME_CARD_GAP)
        assertEquals(4, homeResumeColumns(844.dp))
        assertEquals(3, homeResumeColumns(600.dp))
        assertEquals(2, homeResumeColumns(480.dp))
        assertEquals(1, homeResumeColumns(280.dp))
    }
}
