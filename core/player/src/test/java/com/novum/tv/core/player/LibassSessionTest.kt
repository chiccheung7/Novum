package com.novum.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibassSessionTest {
    @Test
    fun selectedAssUsesNativeBranchButAnUnselectedAssTrackDoesNot() {
        assertTrue(LibassSession.isAssSelected(tracks(MimeTypes.TEXT_SSA, true)))
        assertFalse(LibassSession.isAssSelected(tracks(MimeTypes.TEXT_SSA, false)))
    }

    @Test
    fun regularTextBitmapAndDisabledSubtitlesStayOnMedia3Path() {
        assertFalse(LibassSession.isAssSelected(Tracks.EMPTY))
        for (mime in listOf(MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_PGS)) {
            assertFalse(LibassSession.isAssSelected(tracks(mime, true)))
        }
    }

    @Test
    fun mergedTracksUseTheActuallySelectedFormatRatherThanTheFirstFormat() {
        val group = TrackGroup(
            Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build(),
            Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build(),
        )
        assertTrue(LibassSession.isAssSelected(Tracks(listOf(
            Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED), booleanArrayOf(false, true)),
        ))))
    }

    private fun tracks(mime: String, selected: Boolean): Tracks = Tracks(listOf(
        Tracks.Group(
            TrackGroup(Format.Builder().setSampleMimeType(mime).build()),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(selected),
        ),
    ))
}
