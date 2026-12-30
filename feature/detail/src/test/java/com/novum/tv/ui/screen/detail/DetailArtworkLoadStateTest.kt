package com.novum.tv.ui.screen.detail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailArtworkLoadStateTest {
    @Test
    fun newArtworkWaitsForTheLastEpisodeNavigation() = runTest {
        val state = DetailArtworkLoadState(backgroundScope) {}
        assertTrue(state.imageLoadEnabled)
        state.onNavigation()
        runCurrent()
        assertFalse(state.imageLoadEnabled)
        advanceTimeBy(300)
        state.onNavigation()
        runCurrent()
        advanceTimeBy(449)
        runCurrent()
        assertFalse(state.imageLoadEnabled)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(state.imageLoadEnabled)
    }

    @Test
    fun aHeldKeyAtTheEndOfARowStillDefersImages() = runTest {
        val state = DetailArtworkLoadState(backgroundScope) {}
        repeat(8) {
            state.onNavigation()
            runCurrent()
            advanceTimeBy(120)
            assertFalse(state.imageLoadEnabled)
        }
        advanceTimeBy(450)
        runCurrent()
        assertTrue(state.imageLoadEnabled)
    }

    @Test
    fun theGlobalNavigationWindowCanExtendTheWait() = runTest {
        val navigationIdle = CompletableDeferred<Unit>()
        val state = DetailArtworkLoadState(backgroundScope) { navigationIdle.await() }
        state.onNavigation()
        advanceTimeBy(450)
        runCurrent()
        assertFalse(state.imageLoadEnabled)
        navigationIdle.complete(Unit)
        runCurrent()
        assertTrue(state.imageLoadEnabled)
    }

    @Test
    fun disposalCancelsPendingEnable() = runTest {
        val state = DetailArtworkLoadState(backgroundScope) {}
        state.onNavigation()
        runCurrent()
        state.cancel()
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(state.imageLoadEnabled)
    }
}
