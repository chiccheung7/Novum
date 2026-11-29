package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.testing.FakeMediaStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 格式徽章口径：动态范围标签必须与流的真实规格一致。
 *
 * 回归背景：HLG 是 HDR 的一种，旧实现落到 else 分支把它标成「SDR」，
 * Hero/详情/版本选项上出现「4K · HLG 片源 · SDR 徽章」的自相矛盾。
 */
class MediaMappersFormatTest {

    @Test
    fun versionDetailsKeepRawVideoFileAndTrackMetadata() {
        val source = MediaSourceDto(Id = "source", Container = "mkv", Size = 123456789,
            RunTimeTicks = 56_789_000L, MediaStreams = listOf(
                MediaStreamDto(Type = "Video", Width = 3840, Height = 2160, Codec = "hevc",
                    AverageFrameRate = 23.976f, BitDepth = 10, BitRate = 24_000_000L, VideoRangeType = "HDR10"),
                MediaStreamDto(Type = "Audio", DisplayTitle = "English DTS-HD MA 5.1"),
                MediaStreamDto(Type = "Subtitle", Language = "zh", Codec = "subrip"),
            ))
        val detail = ItemDto(Id = "movie", Name = "Fixture", Type = "Movie", MediaSources = listOf(source))
            .toDetail("https://server.example", "movie", FakeMediaStrings)
        val version = detail.versions.single()
        assertEquals(3840, version.width)
        assertEquals(2160, version.height)
        assertEquals("hevc", version.codec)
        assertEquals("mkv", version.container)
        assertEquals(23.976f, requireNotNull(version.frameRate), 0.001f)
        assertEquals(123456789L, version.sizeBytes)
        assertEquals(5678L, version.durationMs)
        assertEquals(10, version.bitDepth)
        assertEquals(listOf("English DTS-HD MA 5.1"), version.audioDetails)
        assertEquals(listOf("zh · subrip"), version.subtitleDetails)
        assertEquals(listOf("4K", "HDR10", "24.0 Mbps"), version.specs)
    }

    @Test
    fun invalidOptionalVersionMetadataStaysUnknown() {
        val source = MediaSourceDto(Id = "source", Container = " ", Size = -1, RunTimeTicks = -1,
            MediaStreams = listOf(MediaStreamDto(Type = "Video", Width = 0, Height = -1,
                FrameRate = Float.NaN, RealFrameRate = 0f, BitDepth = 0, Codec = "")))
        val version = ItemDto(Id = "movie", Type = "Movie", MediaSources = listOf(source))
            .toDetail("https://server.example", "movie", FakeMediaStrings).versions.single()
        assertNull(version.width)
        assertNull(version.height)
        assertNull(version.codec)
        assertNull(version.container)
        assertNull(version.frameRate)
        assertNull(version.sizeBytes)
        assertNull(version.durationMs)
        assertNull(version.bitDepth)
    }

    private fun entry(streams: List<MediaStreamDto>) =
        ItemDto(Id = "m-1", Name = "片名", Type = "Movie", MediaStreams = streams)
            .toHomeEntry("https://smart.uhdnow.com", FakeMediaStrings)!!

    @Test
    fun hlgStreamIsLabeledHlg() {
        val e = entry(listOf(MediaStreamDto(Type = "Video", Codec = "hevc", VideoRangeType = "HLG", Height = 2160)))
        assertEquals(listOf("HLG"), e.videoFormats)
    }

    @Test
    fun legacyVideoRangeHlgIsLabeledHlg() {
        val e = entry(listOf(MediaStreamDto(Type = "Video", Codec = "hevc", VideoRange = "HLG")))
        assertEquals(listOf("HLG"), e.videoFormats)
    }

    @Test
    fun dolbyVisionAndHdr10Unchanged() {
        val dv = entry(listOf(MediaStreamDto(Type = "Video", VideoRangeType = "DOVIWithHDR10")))
        assertEquals(listOf("Dolby Vision"), dv.videoFormats)
        val hdr = entry(listOf(MediaStreamDto(Type = "Video", VideoRange = "HDR")))
        assertEquals(listOf("HDR10"), hdr.videoFormats)
    }

    @Test
    fun plainStreamIsSdrAndNoStreamProducesNoBadge() {
        val sdr = entry(listOf(MediaStreamDto(Type = "Video", VideoRange = "SDR")))
        assertEquals(listOf("SDR"), sdr.videoFormats)
        val none = entry(emptyList())
        assertEquals(emptyList<String>(), none.videoFormats)
    }

    @Test
    fun watchedItemIgnoresStalePlaybackPositionOnHome() {
        val watched = ItemDto(
            Id = "m-1",
            Name = "片名",
            Type = "Movie",
            RunTimeTicks = 10_000_000L,
            UserData = UserDataDto(Played = true, PlaybackPositionTicks = 5_000_000L),
        ).toHomeEntry("https://smart.uhdnow.com", FakeMediaStrings)!!

        assertNull(watched.progress)
        assertNull(watched.remainingMinutes)
    }
}
