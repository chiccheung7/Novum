package com.novum.tv.ui.screen.player

import android.graphics.Typeface
import androidx.compose.ui.unit.dp
import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubtitleTextLayoutTest {
    @Test fun croppedNarrowVideoKeepsBottomDialogueAtTheScreenPlacement() {
        val original = row("Bottom dialogue", .95f)
        for (aspect in listOf(4f / 3f, 9f / 16f)) {
            val viewport = videoViewport(960f, 540f, aspect, VideoScaleMode.Crop)
            assertTrue(viewport.height > 540f)
            val height = measureSubtitleCueHeight(original, 26f, typeface, viewport.width.toInt())
            val placed = position(listOf(original), viewport).single()
            val screenTop = (540f - viewport.height) / 2f + placed.line * viewport.height
            val expected = subtitlePlacement(540.dp, 0.dp, height.dp)

            assertEquals("$aspect must compensate for the negative view origin",
                expected.top.value, screenTop, .001f)
            assertTrue(screenTop >= 6f)
            assertTrue(screenTop + height <= 534f)
            assertEquals(Cue.ANCHOR_TYPE_START, placed.lineAnchor)
        }
    }

    @Test fun distinctRowsKeepTheirSeparationAcrossFitAndCropPositions() {
        val original = listOf(row("First row", .85f), row("Second row", .95f))
        for (mode in listOf(VideoScaleMode.Fit, VideoScaleMode.Crop)) {
            for (aspect in listOf(4f / 3f, 9f / 16f, 2.39f)) {
                val viewport = videoViewport(960f, 540f, aspect, mode)
                val heights = original.map { measureSubtitleCueHeight(it, 26f, typeface, viewport.width.toInt()) }
                val originalTops = original.mapIndexed { index, cue -> cue.line * viewport.height - heights[index] }
                val groupHeight = original.maxOf { it.line * viewport.height } - originalTops.min()
                val bar = viewport.bottomLetterboxHeight(540f)
                for (level in 0..4) {
                    for (controls in listOf(false, true)) {
                        val placed = position(original, viewport, level, controls)
                        val top = (540f - viewport.height) / 2f
                        val screenTops = placed.map { top + it.line * viewport.height }
                        val expected = subtitlePlacement(540.dp, bar.dp, groupHeight.dp, level, controls)
                        val label = "$mode / $aspect / $level / $controls"

                        assertEquals(label, expected.top.value, screenTops.min(), .001f)
                        assertEquals(label, originalTops[1] - originalTops[0],
                            screenTops[1] - screenTops[0], .001f)
                        assertTrue(label, screenTops.min() >= 6f - .001f)
                        assertTrue(label, screenTops.max() + heights.last() <= 534f + .001f)
                    }
                }
            }
        }
    }

    private fun row(text: String, line: Float): Cue = Cue.Builder().setText(text)
        .setPosition(.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setLine(line, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()

    private fun position(cues: List<Cue>, viewport: VideoViewport, level: Int = 0, controls: Boolean = false): List<Cue> =
        positionBottomSubtitleCues(cues, viewportWidthPx = viewport.width.toInt(), screenHeightPx = 540,
            fontPx = 26f, typeface = typeface, viewportHeightPx = viewport.height,
            letterboxPx = viewport.bottomLetterboxHeight(540f), offsetLevel = level,
            controlsShown = controls, density = 1f, primaryLanguage = "")

    private val typeface = Typeface.create("sans-serif", Typeface.NORMAL)
}
