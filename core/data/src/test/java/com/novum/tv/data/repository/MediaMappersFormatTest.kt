package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.preferredVersion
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
    fun episodeAndDetailKeepTrackChoicesOnTheirOwnSource() {
        val sourceA = MediaSourceDto(Id = "sd", MediaStreams = listOf(
            MediaStreamDto(Type = "Audio", DisplayTitle = "English", Language = "eng", Channels = 2),
        ))
        val sourceB = MediaSourceDto(Id = "4k", MediaStreams = listOf(
            MediaStreamDto(Type = "Audio", DisplayTitle = "原声 5.1", Title = "Original", Language = "eng",
                Channels = 6, IsDefault = true),
            MediaStreamDto(Type = "Audio", Language = "chi", Channels = 0),
            MediaStreamDto(Type = "Subtitle", DisplayTitle = "中文字幕", Title = "简体", Language = "zh"),
            MediaStreamDto(Type = "Subtitle", IsExternal = true, Language = "en", DisplayTitle = "English (SRT)",
                Title = "Sidecar", Codec = "srt", DeliveryUrl = "/external/subtitle.srt"),
        ))
        val item = ItemDto(Id = "episode", Type = "Episode", MediaSources = listOf(sourceA, sourceB),
            MediaStreams = listOf(MediaStreamDto(Type = "Audio", Title = "Other source")))
        val versions = item.toDetail("https://server.example", "episode", FakeMediaStrings).versions
        assertEquals(versions, item.toEpisode("https://server.example", 0, FakeMediaStrings)?.versions)
        assertEquals(listOf(MediaTrackOption("English", "eng", rawLabel = "", channels = 2)), versions[0].audioTracks)
        assertEquals(emptyList<MediaTrackOption>(), versions[0].subtitleTracks)
        assertEquals(listOf(
            MediaTrackOption("原声 5.1", "eng", default = true, rawLabel = "Original", channels = 6),
            MediaTrackOption("chi", "chi", rawLabel = ""),
        ), versions[1].audioTracks)
        assertEquals(listOf(
            MediaTrackOption("中文字幕", "zh", rawLabel = "简体"),
            MediaTrackOption("English (SRT)", "en", rawLabel = "English (SRT)"),
        ), versions[1].subtitleTracks)
    }

    @Test
    fun onlyPlayableSidecarsAreOfferedAlongsideEmbeddedSubtitles() {
        val tracks = listOf(
            MediaStreamDto(Type = "Subtitle", IsExternal = true, Codec = "vobsub", Title = "Skipped"),
            MediaStreamDto(Type = "Subtitle", IsExternal = true, Title = "Missing codec"),
            MediaStreamDto(Type = "Subtitle", Codec = "dvbsub", DeliveryUrl = "/sub/2.dvb"),
            MediaStreamDto(Type = "Subtitle", Codec = "dvbsub", DisplayTitle = "Embedded", Title = "Original",
                DeliveryUrl = "ftp://server.example/sub.dvb"),
            MediaStreamDto(Type = "Subtitle", Codec = "SRT", DeliveryUrl = "/sub/4.srt", DisplayTitle = "Delivered"),
            MediaStreamDto(Type = "Subtitle", Codec = "ass", IsExternal = true, DisplayTitle = "Constructed"),
        )
        val item = ItemDto(Id = "episode", Type = "Episode", MediaStreams = tracks,
            MediaSources = listOf(MediaSourceDto(Id = "source", MediaStreams = tracks)))
        val detail = item.toDetail("https://server.example", "episode", FakeMediaStrings)
        val expected = listOf(
            MediaTrackOption("Embedded", null, rawLabel = "Original"),
            MediaTrackOption("Delivered", null, rawLabel = "Delivered"),
            MediaTrackOption("Constructed", null, rawLabel = "Constructed"),
        )
        assertEquals(expected, detail.subtitleTracks)
        assertEquals(expected, detail.versions.single().subtitleTracks)
        assertEquals(expected, item.toEpisode("https://server.example", 0, FakeMediaStrings)?.versions?.single()?.subtitleTracks)
    }

    @Test
    fun preselectionHonorsRememberedIdsAndSupportsDisplayOnlyVersions() {
        val hd = MediaVersionOption("hd", dynamicRange = "SDR", bitrate = "900 kbps")
        val hdr = MediaVersionOption("hdr", dynamicRange = "HDR10", bitrate = "8.3 Mbps")
        val dv = MediaVersionOption("dv", dynamicRange = "Dolby Vision", bitrate = "8 Mbps")
        val versions = listOf(hd, hdr, dv)
        assertNull(emptyList<MediaVersionOption>().preferredVersion("hdr", null))
        assertEquals(hd, versions.preferredVersion("", null))
        assertEquals(hd, versions.preferredVersion("ask", "gone"))
        assertEquals(dv, versions.preferredVersion("dolby", "gone"))
        assertEquals(hdr, versions.preferredVersion("hdr", null))
        assertEquals(hd, versions.reversed().preferredVersion("sdr", null))
        assertEquals(hdr, versions.preferredVersion("bitrate", null))
        assertEquals(dv, versions.preferredVersion("ask", "dv"))
        assertEquals(hd, versions.preferredVersion("dolby", "hd"))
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
