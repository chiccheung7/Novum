package com.novum.tv.ui.screen.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleGeometryTest {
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
