package com.novum.tv.ui.screen.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBackdropGeometryTest {
    @Test
    fun returningToAScrolledHeroRecoversGeometryWithoutReachingTheTop() {
        val bounds = recoverHeroRestBounds(
            heroOffset = -40,
            heroHeight = 444,
            firstVisibleIndex = 1,
            firstVisibleScrollOffset = 40,
            savedRestTop = Float.NaN,
            defaultRestTop = 139f,
        )

        val progress = visibleHeroBackdropProgress(-40f, bounds.first, bounds.second, 16f)
        assertEquals(139f, bounds.first, 0.001f)
        assertEquals(583f, bounds.second, 0.001f)
        assertTrue("可见 Hero 的背景不能因尚未回到绝对顶部而全黑", progress.second < 1f)
    }

    @Test
    fun partlyScrolledTopRowStillReconstructsTheExactRestPosition() {
        val bounds = recoverHeroRestBounds(100, 444, 0, 39, Float.NaN, 0f)

        assertEquals(139f, bounds.first, 0.001f)
        assertEquals(583f, bounds.second, 0.001f)
    }

    @Test
    fun savedGeometryRemainsStableWhileTheHeroIsAtTheViewportStart() {
        val bounds = recoverHeroRestBounds(-60, 444, 1, 60, 139f, 120f)
        val topProgress = visibleHeroBackdropProgress(139f, bounds.first, bounds.second, 16f)

        assertEquals(139f, bounds.first, 0.001f)
        assertEquals(0f to 0f, topProgress)
    }

    @Test
    fun backgroundHandoffReachesItsExitValueIndependentOfHeaderInset() {
        val progress = visibleHeroBackdropProgress(-444f, 139f, 583f, 16f)
        assertEquals(1f, progress.first, 0.001f)
        assertEquals(HERO_EXIT_DISSOLVE, progress.second, 0.001f)
    }

    @Test
    fun scrollingAndReversingUseTheSameContinuousPositionCurve() {
        val forward = (0..444).map { offset ->
            visibleHeroBackdropProgress(139f - offset, 139f, 583f, 16f)
        }
        val backward = (444 downTo 0).map { offset ->
            visibleHeroBackdropProgress(139f - offset, 139f, 583f, 16f)
        }
        assertEquals(forward, backward.reversed())
        assertEquals(1f to HERO_EXIT_DISSOLVE, forward.last())
        forward.zipWithNext().forEach { (a, b) ->
            assertTrue(b.first >= a.first && b.second >= a.second)
            assertTrue("No frame may jump more than 1%", b.first - a.first < 0.01f)
        }
        assertEquals(0f, forward[16].first, 0.001f)
    }
}
