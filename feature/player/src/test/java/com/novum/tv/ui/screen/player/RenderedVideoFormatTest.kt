package com.novum.tv.ui.screen.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RenderedVideoFormatTest {
    private val video = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
        .setColorInfo(ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build()

    private fun output(transfer: Int) = MediaFormat().apply { setInteger(MediaFormat.KEY_COLOR_TRANSFER, transfer) }

    @Test fun fallbackAndSoftwareRenderingCannotInheritTheDolbyBadge() {
        val observer = RenderedVideoFormat()
        val pq = output(C.COLOR_TRANSFER_ST2084)
        fun render(output: MediaFormat?) = observer.onVideoFrameAboutToBeRendered(0, 0, video, output)
        render(pq)
        assertNull(observer.badge)
        observer.onDecoderConfigured(MimeTypes.VIDEO_DOLBY_VISION)
        assertNull(observer.badge)
        render(pq)
        assertEquals(VideoBadge.DolbyVision, observer.badge)
        render(null)
        assertNull(observer.badge)
        observer.onDecoderConfigured(MimeTypes.VIDEO_H265)
        render(pq)
        assertEquals(VideoBadge.Hdr10, observer.badge)
        observer.reset()
        assertNull(observer.badge)
        render(pq)
        assertEquals(VideoBadge.Hdr10, observer.badge)
        render(MediaFormat())
        assertNull(observer.badge)
        render(output(C.COLOR_TRANSFER_SDR))
        assertNull(observer.badge)
    }

    @Test fun switchingRenditionsUsesTheSelectedFormatAndClearsThePreviousBadge() {
        val original = video.buildUpon().setId("a").setHeight(2160).setCodecs("dvhe.05.06").build()
        val next = Format.Builder().setId("b").setSampleMimeType(MimeTypes.VIDEO_H264).setHeight(1080)
            .setFrameRate(29.97f).setAverageBitrate(8_200_000).setPeakBitrate(16_000_000).build()
        val observer = RenderedVideoFormat()
        observer.onDecoderConfigured(MimeTypes.VIDEO_DOLBY_VISION)
        observer.onVideoFrameAboutToBeRendered(0, 0, original, output(C.COLOR_TRANSFER_ST2084))
        assertEquals(VideoBadge.DolbyVision, observer.badgeFor(original))
        val group = TrackGroup("video", original, next)
        fun tracks(vararg flags: Boolean) = Tracks(listOf(Tracks.Group(group, true,
            IntArray(2) { C.FORMAT_HANDLED }, flags)))
        val selected = tracks(false, true).selectedVideoFormat(original)
        assertEquals(next, selected)
        assertNull(observer.badgeFor(selected))
        assertNull(observer.badgeFor(null))
        assertEquals(listOf("AVC", "1080p", "29.97fps", "8.2Mbps"), playbackInfoFields(null, selected, 2160))
        assertEquals(original, tracks(true, true).selectedVideoFormat(original))
        assertNull(tracks(true, true).selectedVideoFormat(null))
        assertNull(tracks(false, false).selectedVideoFormat(next))
    }

    @Test fun plusNeedsSpecificMetadataOrAnUnambiguousDecoderProfile() {
        val observer = RenderedVideoFormat()
        observer.onDecoderConfigured(MimeTypes.VIDEO_H265)
        fun render(transfer: Int, size: Int): VideoBadge? {
            val format = output(transfer).apply { setByteBuffer(MediaFormat.KEY_HDR10_PLUS_INFO, ByteBuffer.allocate(size)) }
            observer.onVideoFrameAboutToBeRendered(0, 0, video, format)
            return observer.badge
        }
        assertEquals(VideoBadge.Hdr10, render(C.COLOR_TRANSFER_ST2084, 0))
        assertEquals(VideoBadge.Hdr10Plus, render(C.COLOR_TRANSFER_ST2084, 8))
        assertNull(render(C.COLOR_TRANSFER_SDR, 8))
        assertEquals(VideoBadge.Hlg, render(C.COLOR_TRANSFER_HLG, 8))
        for ((mime, profile) in listOf(
            MimeTypes.VIDEO_H265 to CodecProfileLevel.HEVCProfileMain10HDR10Plus,
            MimeTypes.VIDEO_AV1 to CodecProfileLevel.AV1ProfileMain10HDR10Plus,
            MimeTypes.VIDEO_VP9 to CodecProfileLevel.VP9Profile2HDR10Plus,
        )) {
            assertEquals(VideoBadge.Hdr10Plus, decodedVideoBadge(mime, C.COLOR_TRANSFER_ST2084, false, profile))
            assertNull(decodedVideoBadge(mime, C.COLOR_TRANSFER_SDR, false, profile))
        }
    }

    private fun audio(mime: String, label: String) = Format.Builder().setSampleMimeType(mime).setLabel(label).build()

    @Test fun ordinarySurroundAndUnrelatedLabelsDoNotImplyAtmos() {
        assertTrue(audio(MimeTypes.AUDIO_E_AC3_JOC, "中文").isAtmosTrack())
        assertTrue(audio(MimeTypes.AUDIO_TRUEHD, "英文_Atmos_7.1").isAtmosTrack())
        assertTrue(audio(MimeTypes.AUDIO_E_AC3, "国语杜比全景声").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_TRUEHD, "No Dolby Atmos").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_E_AC3, "English_Not_Atmos").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_E_AC3, "原声非杜比全景声").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_TRUEHD, "Atmosphere").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_E_AC3, "5.1").isAtmosTrack())
        assertFalse(audio(MimeTypes.AUDIO_AAC, "Atmos").isAtmosTrack())
    }

    @Test fun jocIsAnExplicitCodecOnAnEac3TrackOnly() {
        fun withCodecs(codecs: String, mime: String = MimeTypes.AUDIO_E_AC3) =
            audio(mime, "原声").buildUpon().setCodecs(codecs).build().isAtmosTrack()

        assertTrue(withCodecs("ec+3"))
        assertTrue(withCodecs("hvc1.2.4.L153.B0, EC+3 "))
        assertFalse(withCodecs("ec-3"))
        assertFalse(withCodecs("ec-3,ec+3"))
        assertFalse(withCodecs("ec+30"))
        assertFalse(withCodecs("ec+3", MimeTypes.AUDIO_TRUEHD))
        assertFalse(withCodecs("ec+3", MimeTypes.AUDIO_AAC))
        assertFalse(audio(MimeTypes.AUDIO_E_AC3, "ec+3").isAtmosTrack())
    }

    private fun audioTracks(vararg tracks: Pair<Format, Boolean>): Tracks = Tracks(tracks.mapIndexed { index, (format, selected) ->
        Tracks.Group(TrackGroup("audio-$index", format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))
    })

    @Test fun externalSubtitleMergeKeepsBothBadgesForTheOriginalDecoderTracks() {
        val frame = video.buildUpon().setId("1").setCodecs("dvhe.08.06").setWidth(3840).setHeight(1740).build()
        val sound = audio(MimeTypes.AUDIO_E_AC3, "English [Dolby Digital Plus with Dolby Atmos 5.1]")
            .buildUpon().setId("2").setLanguage("en").setChannelCount(6).build()
        fun group(format: Format, prefix: String) = Tracks.Group(
            TrackGroup(prefix + "group", format.buildUpon().setId(prefix + format.id).build()),
            false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true),
        )
        val observer = RenderedVideoFormat().apply {
            onDecoderConfigured(MimeTypes.VIDEO_DOLBY_VISION)
            onVideoFrameAboutToBeRendered(0, 0, frame, output(2))
        }
        val tracks = Tracks(listOf(group(frame, "0:"), group(sound, "0:")))
        assertEquals(VideoBadge.DolbyVision, observer.badgeFor(tracks.selectedVideoFormat(frame)))
        assertTrue(tracks.hasSelectedAtmos(sound))
        assertFalse(tracks.hasSelectedAtmos(sound.buildUpon().setId("3").build()))
        val other = Tracks(listOf(group(frame, "1:"), group(sound, "1:")))
        assertNull(observer.badgeFor(other.selectedVideoFormat(frame)))
        assertFalse(other.hasSelectedAtmos(sound))
        val changed = Tracks(listOf(group(frame.buildUpon().setId("6").build(), "0:")))
        assertNull(observer.badgeFor(changed.selectedVideoFormat(frame)))
    }

    @Test fun activeMetadataIdentifiesOnlyTheMatchingSelectedTrack() {
        val first = audio(MimeTypes.AUDIO_E_AC3, "原声").buildUpon().setId("a").build()
        val second = first.buildUpon().setId("b").build()
        val active = first.buildUpon().setCodecs("ec+3").build()
        val playingFirst = audioTracks(first to true, second to false)
        assertTrue(playingFirst.hasSelectedAtmos(active))
        assertTrue(playingFirst.hasSelectedAtmos(audio(MimeTypes.AUDIO_E_AC3_JOC, "原声").buildUpon().setId("a").build()))
        assertTrue(playingFirst.hasSelectedAtmos(audio(MimeTypes.AUDIO_E_AC3, "原声 Dolby Atmos").buildUpon().setId("a").build()))
        assertFalse(playingFirst.hasSelectedAtmos(audio(MimeTypes.AUDIO_TRUEHD, "Dolby Atmos").buildUpon().setId("a").build()))
        assertFalse(playingFirst.hasSelectedAtmos(first))
        assertFalse(audioTracks(first to false, second to true).hasSelectedAtmos(active))
        assertFalse(audioTracks(first to false, second to false).hasSelectedAtmos(active))
        assertTrue(audioTracks(first to true, second to true).hasSelectedAtmos(active))
    }

    @Test fun ambiguousOrConflictingActiveFormatsCannotSupplyAtmos() {
        val unnamed = audio(MimeTypes.AUDIO_E_AC3, "原声")
        val selected = unnamed.buildUpon().setId("1").setLanguage("en").setChannelCount(6).build()
        val active = selected.buildUpon().setCodecs("ec+3").build()
        val playing = audioTracks(selected to true)
        assertFalse(playing.hasSelectedAtmos(active.buildUpon().setLanguage("zh").build()))
        assertFalse(playing.hasSelectedAtmos(active.buildUpon().setChannelCount(2).build()))
        assertFalse(audioTracks(selected to true, active to false).hasSelectedAtmos(active))
        assertFalse(audioTracks(unnamed to true).hasSelectedAtmos(unnamed.buildUpon().setCodecs("ec+3").build()))
        assertFalse(audioTracks(unnamed to true).hasSelectedAtmos(audio(MimeTypes.AUDIO_E_AC3_JOC, "原声")))
    }

    @Test fun deselectingAtmosHidesTheLogoEvenBeforeTheDecoderUpdates() {
        val atmos = audio(MimeTypes.AUDIO_E_AC3_JOC, "原声")
        val aac = audio(MimeTypes.AUDIO_AAC, "配音")
        val group = TrackGroup("audio", atmos, aac)
        fun tracks(vararg flags: Boolean) = Tracks(listOf(Tracks.Group(group, true,
            IntArray(2) { C.FORMAT_HANDLED }, flags)))
        assertTrue(tracks(true, false).hasSelectedAtmos(atmos))
        assertFalse(tracks(false, true).hasSelectedAtmos(atmos))
        assertFalse(tracks(false, false).hasSelectedAtmos(atmos))
        assertFalse(tracks(true, true).hasSelectedAtmos(null))
        assertTrue(tracks(true, true).hasSelectedAtmos(atmos))
        assertFalse(tracks(true, true).hasSelectedAtmos(aac))
    }
}
