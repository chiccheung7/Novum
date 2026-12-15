package io.github.peerless2012.ass.media

import androidx.media3.common.Format
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssTexType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibassNativeSmokeTest {
    @Test fun rendersNativeAlphaFramesAndChangesFontScale() {
        val ass = Ass()
        val track = ass.createTrack()
        val renderer = ass.createRender()
        try {
            track.readBuffer(SAMPLE.toByteArray())
            renderer.setStorageSize(1280, 720)
            renderer.setFrameSize(1280, 720)
            renderer.setTrack(track)
            assertNull(renderer.renderFrame(0, AssTexType.BITMAP_ALPHA))
            val normal = renderer.renderFrame(1500, AssTexType.BITMAP_ALPHA)
            assertNotNull(normal)
            val glyphs = normal!!.images.orEmpty().filter { it.w > 0 && it.h > 0 }
            assertFalse(glyphs.isEmpty())
            assertTrue(glyphs.all { it.bitmap != null && it.x >= 0 && it.y >= 0 })
            val normalWidth = glyphs.maxOf { it.x + it.w } - glyphs.minOf { it.x }
            renderer.setFontScale(1.5f)
            val large = renderer.renderFrame(2000, AssTexType.BITMAP_ALPHA)!!.images.orEmpty().filter { it.w > 0 && it.h > 0 }
            assertTrue(large.maxOf { it.x + it.w } - large.minOf { it.x } > normalWidth)
            assertNull(renderer.renderFrame(5000, AssTexType.BITMAP_ALPHA))
        } finally {
            renderer.release()
            track.release()
            ass.release()
        }
        // Explicit release is idempotent, and released objects reject further rendering.
        renderer.release()
        track.release()
        ass.release()
        assertNull(renderer.renderFrame(1500, AssTexType.BITMAP_ALPHA))
    }

    @Test fun mediaTransitionReleasesTracksAndLateParsersCannotReuseThem() {
        val handler = AssHandler()
        val format = Format.Builder().setId("ass-1").setSampleMimeType(MimeTypes.TEXT_SSA).build()
        val old = handler.createTrack(format)
        handler.readFullTrack(old, SAMPLE.toByteArray(), 0, SAMPLE.toByteArray().size)
        assertTrue(handler.hasTracks())
        handler.onMediaItemTransition(null, 0)
        assertTrue(old.released)
        assertFalse(handler.hasTracks())
        assertNull(handler.render)
        handler.readFullTrack(old, SAMPLE.toByteArray(), 0, SAMPLE.toByteArray().size)
        val next = handler.createTrack(format)
        assertFalse(next.released)
        handler.release()
        assertTrue(next.released)
        handler.release()
    }

    @Test fun discardedFrameResetsNativeChangeCacheSoTheNextFrameContainsImages() {
        val handler = AssHandler()
        try {
            val format = Format.Builder().setId("ass-cache").setSampleMimeType(MimeTypes.TEXT_SSA).build()
            val track = handler.createTrack(format)
            val data = SAMPLE.toByteArray()
            handler.readFullTrack(track, data, 0, data.size)
            handler.setVideoSize(1280, 720)
            handler.setOverlaySize(1280, 720)
            handler.onTracksChanged(Tracks(listOf(Tracks.Group(TrackGroup(format), false,
                intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)))))
            handler.setClockEnabled(true)
            handler.resetClock(1_500_000)
            val snapshot = handler.frameRevision()
            assertFalse(handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA)!!.images.isNullOrEmpty())
            assertEquals(0, handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA)!!.changed)
            handler.subtitleDelayUs = 100_000
            assertFalse(handler.isFrameCurrent(snapshot))
            handler.invalidateRenderCache()
            // A stale GL draw discarded its images. The next draw must get complete data again,
            // even when the subtitle is visually identical at the newly selected timestamp.
            assertFalse(handler.renderFrame(1_400_000, AssTexType.BITMAP_ALPHA)!!.images.isNullOrEmpty())
        } finally {
            handler.release()
        }
    }

    @Test fun lateSubtitleAtPausedPositionRequestsANewFrame() {
        val handler = AssHandler()
        try {
            prepareSelectedTrack(handler, "ass-late-cue")
            val track = requireNotNull(handler.track)
            val requests = mutableListOf<Long>()
            handler.frameCallback = requests::add
            handler.videoTime = 1_500_000L
            assertTrue(requests.isEmpty())
            handler.readTrackDialogue(track, 1_000, 2_000, "42,0,Default,,0,0,0,,Late".toByteArray())
            assertEquals(listOf(1_500_000L), requests)
            val data = SAMPLE.toByteArray()
            handler.readFullTrack(track, data, 0, data.size)
            assertEquals(listOf(1_500_000L, 1_500_000L), requests)
        } finally {
            handler.release()
        }
    }

    @Test fun pausedAssCanBeDisabledAndReselectedAtTheSameTimestamp() {
        val handler = AssHandler()
        try {
            val selected = prepareSelectedTrack(handler, "ass-reselect")
            val originalTrack = handler.track
            val originalRenderer = requireNotNull(handler.render)
            val bounds = currentNativeBounds(handler)
            assertEquals(0, handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA)!!.changed)

            handler.onTracksChanged(Tracks.EMPTY)
            assertNull(handler.track)
            assertTrue(originalRenderer.released)
            assertNull(handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA))

            // No clock tick or seek occurs: selecting the same native track must repaint it.
            handler.onTracksChanged(selected)
            assertSame(originalTrack, handler.track)
            assertFalse(requireNotNull(handler.track).released)
            assertEquals(1_500_000L, handler.videoTime)
            assertArrayEquals(bounds, currentNativeBounds(handler))
        } finally {
            handler.release()
        }
    }

    @Test fun restartingClockAtTheSameTimestampRestoresPixelsAndFontScale() {
        val handler = AssHandler()
        try {
            prepareSelectedTrack(handler, "ass-clock-restart")
            val originalTrack = handler.track
            val originalRenderer = requireNotNull(handler.render)
            val bounds = currentNativeBounds(handler)
            assertEquals(0, handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA)!!.changed)

            handler.setClockEnabled(false)
            assertNull(handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA))
            handler.setClockEnabled(true)
            assertTrue(originalRenderer.released)
            assertSame(originalTrack, handler.track)
            assertEquals(1_500_000L, handler.videoTime)
            assertArrayEquals(bounds, currentNativeBounds(handler))
        } finally {
            handler.release()
        }
    }

    private fun prepareSelectedTrack(handler: AssHandler, id: String): Tracks {
        val format = Format.Builder().setId(id).setSampleMimeType(MimeTypes.TEXT_SSA).build()
        val track = handler.createTrack(format)
        val data = SAMPLE.toByteArray()
        handler.readFullTrack(track, data, 0, data.size)
        handler.setVideoSize(1280, 720)
        handler.setOverlaySize(1280, 720)
        handler.setFontScale(1.25f)
        val selected = Tracks(listOf(Tracks.Group(TrackGroup(format), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        handler.onTracksChanged(selected)
        handler.setClockEnabled(true)
        handler.resetClock(1_500_000)
        return selected
    }

    private fun currentNativeBounds(handler: AssHandler): IntArray {
        val frame = requireNotNull(handler.renderFrame(1_500_000, AssTexType.BITMAP_ALPHA))
        assertTrue("A restored frame must contain complete images", frame.changed != 0)
        val images = frame.images.orEmpty().filter { it.w > 0 && it.h > 0 }
        assertFalse(images.isEmpty())
        assertTrue(images.all { it.bitmap != null })
        return intArrayOf(images.minOf { it.x }, images.minOf { it.y },
            images.maxOf { it.x + it.w }, images.maxOf { it.y + it.h })
    }

    private companion object {
        val SAMPLE = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 1280
            PlayResY: 720
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,sans-serif,40,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,30,30,30,1
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,Novum native subtitle
        """.trimIndent()
    }
}
