package com.novum.tv.ui.screen.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleGeometryTest {
    @Test fun defaultSubtitleTopSitsJustInsideABlackBarThatFitsTheWholeGroup() {
        for (height in listOf(26.dp, 48.dp, 57.dp)) {
            val placement = subtitlePlacement(540.dp, 70.dp, height)
            assertTrue(placement.inLetterbox)
            assertEquals(476.dp, placement.top)
            assertEquals(476.dp + height, placement.bottom)
            assertTrue(placement.bottom <= 534.dp)
        }
    }

    @Test fun tooShallowBlackBarsAndLargeGroupsReturnTheWholeSubtitleToThePicture() {
        for ((bar, group) in listOf(20.dp to 30.dp, 70.dp to 60.dp, 70.dp to 120.dp)) {
            val placement = subtitlePlacement(540.dp, bar, group)
            val visibleHeight = 540.dp - bar * 2
            val margin = (visibleHeight * .075f).coerceIn(12.dp, 40.dp)
            assertFalse(placement.inLetterbox)
            assertEquals(540.dp - bar - margin, placement.bottom)
            assertEquals(group, placement.bottom - placement.top)
            assertTrue(placement.bottom <= 540.dp - bar - 6.dp)
        }
    }

    @Test fun manualPositionStepsNeverLeaveATextGroupOnThePictureBlackBarBoundary() {
        val normal = subtitlePlacement(540.dp, 70.dp, 40.dp)
        val higher = subtitlePlacement(540.dp, 70.dp, 40.dp, offsetLevel = 1)
        val highest = subtitlePlacement(540.dp, 70.dp, 40.dp, offsetLevel = 2)
        val lower = subtitlePlacement(540.dp, 70.dp, 40.dp, offsetLevel = 3)
        val lowest = subtitlePlacement(540.dp, 70.dp, 40.dp, offsetLevel = 4)
        assertTrue(higher.top < normal.top)
        assertTrue(highest.top <= higher.top)
        assertTrue(lower.top >= normal.top)
        assertTrue(lowest.top >= lower.top)
        for (placement in listOf(normal, higher, highest, lower, lowest)) {
            assertEquals(40.dp, placement.bottom - placement.top)
            assertTrue(placement.top >= 0.dp)
            assertTrue(placement.bottom <= 534.dp)
            assertTrue("The entire group must be on one side of the boundary",
                placement.bottom <= 464.dp || placement.top >= 476.dp)
        }
    }

    @Test fun allUserSizesAndPositionsAvoidTheBoundaryAcrossVideoScaleModes() {
        for (mode in VideoScaleMode.entries) {
            for (ratio in listOf(null, 4f / 3f, 16f / 9f, 1.85f, 2.39f, 2.76f, 4f)) {
                val bar = bottomLetterboxHeight(960f, 540f, ratio, mode).dp
                for (group in listOf(24.dp, 48.dp, 80.dp, 120.dp)) {
                    for (level in 0..4) {
                        for (controls in listOf(false, true)) {
                            val placement = subtitlePlacement(540.dp, bar, group, level, controls)
                            val label = "$mode / $ratio / $group / $level / $controls"
                            assertEquals(label, group.value, (placement.bottom - placement.top).value, .001f)
                            assertTrue(label, placement.top >= 0.dp)
                            assertTrue(label, placement.bottom <= 534.dp)
                            if (bar > 0.dp) assertTrue(label,
                                placement.bottom <= 540.dp - bar - 6.dp || placement.top >= 540.dp - bar + 6.dp)
                            if (controls) assertTrue(label, placement.bottom <= 540.dp - SUBTITLE_BOTTOM_WITH_CONTROLS)
                        }
                    }
                }
            }
        }
    }

    @Test fun fullScreenDialogueKeepsTheExistingIdleMarginAndControlsReturnIsStable() {
        val original = subtitlePlacement(540.dp, 0.dp, 48.dp)
        assertFalse(original.inLetterbox)
        assertEquals(500.dp, original.bottom)
        val withControls = subtitlePlacement(540.dp, 0.dp, 48.dp, controlsShown = true)
        assertTrue(withControls.bottom <= 344.dp)
        assertEquals(original, subtitlePlacement(540.dp, 0.dp, 48.dp))
    }

    @Test fun defaultBottomStaysInsideTheVisiblePictureAcrossScalingModes() {
        for (mode in VideoScaleMode.entries) {
            for (ratio in listOf(null, 4f / 3f, 16f / 9f, 1.85f, 2f, 2.35f, 2.39f, 2.76f, 4f)) {
                val bar = bottomLetterboxHeight(960f, 540f, ratio, mode).dp
                val bottom = subtitleIdleBottom(540.dp, bar)
                assertTrue("$mode $ratio", bottom >= bar + 12.dp)
                assertTrue("$mode $ratio", bottom < 270.dp)
                assertEquals(0.dp, subtitleLift(bottom, 0, controlsShown = false))
                assertTrue(bottom + subtitleLift(bottom, 0, controlsShown = true) >= SUBTITLE_BOTTOM_WITH_CONTROLS)
                if (bar == 0.dp) assertEquals(40.dp, bottom)
            }
        }
    }

    @Test fun manualHeightRetainsBothDirectionsAndAvoidsControls() {
        val idle = subtitleIdleBottom(540.dp, 70.dp)
        val levels = listOf(4, 3, 0, 1, 2)
        assertEquals(listOf(-80.dp, -40.dp, 0.dp, 40.dp, 80.dp), levels.map { subtitleLift(idle, it, false) })
        assertEquals(listOf(196.dp, 196.dp, 196.dp, 236.dp, 276.dp), levels.map { idle + subtitleLift(idle, it, true) })
        assertEquals(12.dp, 40.dp + subtitleLift(40.dp, 4, false))
    }

    @Test fun libassHeightStepsAndControlsAvoidanceCombine() {
        val levels = listOf(4, 3, 0, 1, 2)
        assertEquals(listOf(-80.dp, -40.dp, 0.dp, 40.dp, 80.dp), levels.map { libassSubtitleLift(it, false) })
        assertEquals(listOf(156.dp, 156.dp, 156.dp, 196.dp, 236.dp), levels.map { libassSubtitleLift(it, true) })
        assertEquals(156.dp, libassSubtitleLift(99, true))
        assertEquals(0.dp, libassSubtitleLift(-1, false))
    }

    @Test fun widescreenLetterboxUsesContainerWidth() {
        assertEquals(92.2176f, bottomLetterboxHeight(1280f, 720f, 2.39f, VideoScaleMode.Fit), 0.01f)
    }

    @Test fun fullScreenAndSideBarsHaveNoBottomLetterbox() {
        assertEquals(0f, bottomLetterboxHeight(1280f, 720f, 16f / 9f, VideoScaleMode.Fit), 0.001f)
        assertEquals(0f, bottomLetterboxHeight(1280f, 720f, 4f / 3f, VideoScaleMode.Fit), 0.001f)
    }

    @Test fun stretchCropAndUnknownAspectNeverInventBlackBars() {
        listOf(VideoScaleMode.Stretch, VideoScaleMode.Crop).forEach {
            assertEquals(0f, bottomLetterboxHeight(1280f, 720f, 2.39f, it), 0.001f)
        }
        assertEquals(0f, bottomLetterboxHeight(1280f, 720f, null, VideoScaleMode.Fit), 0.001f)
        assertEquals(0f, bottomLetterboxHeight(1280f, 720f, Float.NaN, VideoScaleMode.Fit), 0.001f)
    }

    @Test fun positionedSubtitlesFollowTheActualFitAndCropRectangle() {
        val fit = videoViewport(1280f, 720f, 2.39f, VideoScaleMode.Fit)
        assertEquals(1280f, fit.width, 0.001f)
        assertEquals(1280f / 2.39f, fit.height, 0.001f)
        val crop = videoViewport(1280f, 720f, 2.39f, VideoScaleMode.Crop)
        assertEquals(720f, crop.height, 0.001f)
        assertEquals(720f * 2.39f, crop.width, 0.001f)
    }
}
