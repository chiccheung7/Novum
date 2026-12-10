package com.novum.tv.ui.screen.home

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeHeroLayoutTest {

    @Test
    fun heroUsesOfficialCanvasGeometry() {
        assertEquals(380.dp, adaptiveHeroInfoZoneHeight(500.dp))
        assertEquals(380.dp, adaptiveHeroInfoZoneHeight(700.dp))
        assertEquals(380.dp, adaptiveHeroInfoZoneHeight(900.dp))
    }

    @Test
    fun overviewIsLimitedToTwoLines() {
        assertEquals(2, adaptiveHeroOverviewLines(360.dp))
        assertEquals(2, adaptiveHeroOverviewLines(400.dp))
        assertEquals(2, adaptiveHeroOverviewLines(420.dp))
    }
}
