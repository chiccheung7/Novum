package com.novum.tv.data.repository

import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomePreviewTest {
    @Test
    fun slowRecommendationFirstReservesItsPlaceThenPublishesWithoutWaitingForOtherLibraries() = runTest {
        val emissions = mutableListOf<HomeFeed>()
        val resume = HomeFeed(emptyList(), HomeRow("resume", listOf(HomeEntry("r", "Watching"))),
            nextUp = null, latest = emptyList())
        val preview = HomePreview(this, publish = { emissions += it }) { resume }
        testScheduler.advanceTimeBy(500)
        assertEquals(1, emissions.size)
        assertTrue(emissions.single().heroPending)
        val hero = resume.copy(hero = listOf(HomeEntry("h", "Ready")))
        preview.show { hero }
        assertEquals(listOf(emissions.first(), hero), emissions)
        assertFalse(emissions.last().heroPending)
    }

    @Test
    fun aFastRecommendationDoesNotEmitALoadingPlaceholder() = runTest {
        val emissions = mutableListOf<HomeFeed>()
        val hero = HomeFeed(listOf(HomeEntry("h", "Ready")), null, nextUp = null, latest = emptyList())
        val preview = HomePreview(this, publish = { emissions += it }) { error("must not load resume") }
        testScheduler.advanceTimeBy(100)
        preview.show { hero }
        assertEquals(listOf(hero), emissions)
        assertEquals(100, testScheduler.currentTime.toInt())
    }
}
