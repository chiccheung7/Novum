package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.novum.tv.core.player.audioLabel
import com.novum.tv.core.player.subtitleLabel
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.PlayMethod
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerGroupedTracksTest {
    @Test
    fun audioOptionsUseEachFormatsMetadataAndKeepTheRuntimeGroupIndex() {
        val video = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        val tracks = Tracks(listOf(group("video", listOf(video)), group("audio", audioFormats, selected = 1)))

        val options = options(tracks, C.TRACK_TYPE_AUDIO)

        assertEquals(listOf("1:0", "1:1"), options.map { it.id })
        assertEquals(listOf("Stereo", "Surround"), options.map { it.rawLabel })
        assertEquals(listOf(2, 6), options.map { it.channels })
        assertEquals(listOf("MP4A-LATM", "AC-3"), options.map { it.codec })
        assertEquals(listOf(false, true), options.map { it.selected })
        assertEquals("Stereo", options[0].label)
        assertEquals("Surround · 6 channels", options[1].label)
    }

    @Test
    fun subtitleOptionsUseTheActualTrackFormat() {
        val tracks = Tracks(listOf(group("text", subtitleFormats, selected = 1)))

        val options = options(tracks, C.TRACK_TYPE_TEXT)

        assertEquals(listOf("普通字幕", "中英双语"), options.map { it.label })
        assertEquals(listOf("普通字幕", "中英双语"), options.map { it.rawLabel })
        assertEquals(listOf(false, true), options.map { it.selected })
        assertEquals(listOf(null, null), options.map { it.channels })
        assertEquals(listOf(null, null), options.map { it.codec })
        assertEquals(subtitleFormats.map { it.sampleMimeType }, options.map { it.sampleMimeType })
    }

    @Test
    fun bitmapSubtitleIdentificationUsesTheFormatRatherThanTheUserFacingTrackTitle() {
        val formats = listOf(
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_PGS).setLabel("SRT").build(),
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLabel("PGS").build(),
        )
        val tracks = Tracks(listOf(group("text", formats, selected = 0)))

        val options = options(tracks, C.TRACK_TYPE_TEXT)

        assertEquals(listOf("SRT", "PGS"), options.map { it.label })
        assertEquals(listOf(MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_SUBRIP), options.map { it.sampleMimeType })
    }

    @Test
    fun rememberingTheSecondAudioOptionRestoresItsActualIndex() {
        val audio = group("audio", audioFormats)
        val tracks = Tracks(listOf(audio))
        val option = options(tracks, C.TRACK_TYPE_AUDIO)[1]
        val player = FakePlayer(tracks)

        applyRememberedAudio(
            player.instance,
            ItemPlaybackPrefsStore.ItemPrefs(itemId = "episode", audioTrack = option.trackRef()),
        )

        assertEquals(listOf(1), player.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun rememberingTheSecondSubtitleRestoresItAndEnablesText() {
        val text = group("text", subtitleFormats)
        val tracks = Tracks(listOf(text))
        val option = options(tracks, C.TRACK_TYPE_TEXT)[1]
        val player = FakePlayer(tracks).apply {
            parameters = parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        }

        val restored = applyRememberedSubtitle(
            player.instance,
            ItemPlaybackPrefsStore.ItemPrefs(itemId = "episode", subtitleTrack = option.trackRef()),
        )

        assertTrue(restored)
        assertEquals(listOf(1), player.parameters.overrides[text.mediaTrackGroup]?.trackIndices)
        assertFalse(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
    }

    @Test
    fun dualSubtitlePreferenceCanFindASecondTrackInTheGroup() {
        val text = group("text", subtitleFormats)
        val player = FakePlayer(Tracks(listOf(text)))

        applySubtitleLanguagePreference(player.instance, "zhdual")

        assertEquals(listOf(1), player.parameters.overrides[text.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun alreadySelectedSecondTrackDoesNotCreateAnOverrideLoop() {
        val audio = group("audio", audioFormats, selected = 1)
        val tracks = Tracks(listOf(audio))
        val player = FakePlayer(tracks)
        val option = options(tracks, C.TRACK_TYPE_AUDIO)[1]

        applyRememberedAudio(
            player.instance,
            ItemPlaybackPrefsStore.ItemPrefs(itemId = "episode", audioTrack = option.trackRef()),
        )

        assertEquals(0, player.parameterWrites)
    }

    @Test
    fun staleTrackIndicesAndChangedGroupTypesAreIgnored() {
        val audio = group("audio", audioFormats)
        val text = group("text", subtitleFormats)
        val player = FakePlayer(Tracks(listOf(audio, text)))

        // fallback/换版本后轨道组可能缩短或重排，旧按钮不得构造越界 override 或钉错类型。
        listOf("0:2", "0:-1", "2:0", "1:0").forEach { id ->
            selectTrack(player.instance, TrackOption(id, "old option", selected = false), isText = false)
        }

        assertEquals(0, player.parameterWrites)
        selectTrack(player.instance, TrackOption("0:1", "Surround", selected = false), isText = false)
        assertEquals(listOf(1), player.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun currentLabelsUseTheSelectedIndexInsideEachGroup() {
        val player = FakePlayer(
            Tracks(
                listOf(
                    group("audio", audioFormats, selected = 1),
                    group("text", subtitleFormats, selected = 1),
                ),
            ),
        )

        assertEquals("Surround", player.instance.audioLabel())
        assertEquals("中英双语", player.instance.subtitleLabel())
    }

    @Test
    fun threeLetterSubtitlePreferencesSelectRegionalTracksAndIgnoreUnrelatedLanguages() {
        fun text(language: String) = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage(language).build()
        for ((preference, runtime) in listOf("eng" to "en-US", "jpn" to "ja", "kor" to "ko-KR")) {
            val target = group(runtime, listOf(text(runtime)), selected = -1)
            val other = group("other", listOf(text("de")), selected = 0)
            val player = FakePlayer(Tracks(listOf(other, target)))
            assertEquals(runtime.substringBefore('-'), subtitleLanguageTag(preference))
            assertEquals(0, subtitleLanguageScore(text("de"), preference))
            assertEquals(0, subtitleLanguageScore(text("und"), preference))
            applySubtitleLanguagePreference(player.instance, preference)
            assertEquals(listOf(0), player.parameters.overrides[target.mediaTrackGroup]?.trackIndices)
        }
    }

    @Test
    fun simplifiedPreferenceOverridesAnEarlierTraditionalTrackAndDoesNotLoop() {
        val formats = listOf(
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("chi").setLabel("繁體中文").build(),
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("chi").setLabel("简体中文").build(),
        )
        val group = group("text", formats)
        val player = FakePlayer(Tracks(listOf(group)))
        applySubtitleLanguagePreference(player.instance, "chi")
        assertEquals(listOf(1), player.parameters.overrides[group.mediaTrackGroup]?.trackIndices)
        val alreadySelected = FakePlayer(Tracks(listOf(group("text", formats, selected = 1))))
        applySubtitleLanguagePreference(alreadySelected.instance, "chi")
        assertEquals(0, alreadySelected.parameterWrites)
        assertTrue(subtitleLanguageScore(formats[0], "zht") > subtitleLanguageScore(formats[1], "zht"))
    }

    @Test
    fun equalLanguageLabellessTracksRestoreTheirSavedFormatId() {
        val formats = listOf("traditional", "simplified").map {
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("chi").setId(it).build()
        }
        val group = group("text", formats)
        val player = FakePlayer(Tracks(listOf(group)))
        assertTrue(applyRememberedSubtitle(player.instance,
            ItemPlaybackPrefsStore.ItemPrefs("movie", subtitleTrack = ItemPlaybackPrefsStore.TrackRef(
                "Chinese", language = formats[1].language, rawLabel = "", formatId = "simplified"))))
        assertEquals(listOf(1), player.parameters.overrides[group.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun applyingANewPlanResetsOnlyTheLocalSubtitleSelectionState() {
        val player = FakePlayer(Tracks(listOf(group("text", subtitleFormats))))
        player.instance.trackSelectionParameters = player.parameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        assertTrue(applySubtitleEnabledState(player.instance, null, true))
        assertFalse(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        val writes = player.parameterWrites
        applySubtitleEnabledState(player.instance, null, true)
        assertEquals(writes, player.parameterWrites)
    }

    @Test
    fun planResetPreservesManualOffAndHonorsDefaultAndExplicitOnMemory() {
        val player = FakePlayer(Tracks(listOf(group("text", subtitleFormats))))
        val closed = ItemPlaybackPrefsStore.ItemPrefs("movie", subtitleDisabled = true)
        assertFalse(applySubtitleEnabledState(player.instance, closed, true))
        assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        assertFalse(applySubtitleEnabledState(player.instance, null, false))
        val opened = ItemPlaybackPrefsStore.ItemPrefs("movie", subtitleTrack = ItemPlaybackPrefsStore.TrackRef("普通字幕", "eng"))
        assertTrue(applySubtitleEnabledState(player.instance, opened, false))
        assertFalse(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
    }

    @Test
    fun stalePlayerSubtitleMemoryDoesNotForceAnUnrelatedOrAmbiguousSubtitleOn() {
        val ref = ItemPlaybackPrefsStore.TrackRef("普通字幕", "eng", rawLabel = "普通字幕", formatId = "gone")
        val prefs = ItemPlaybackPrefsStore.ItemPrefs("movie", subtitleTrack = ref)
        val duplicate = subtitleFormats.first().buildUpon().setId("other").build()
        for (tracks in listOf(listOf(subtitleFormats.last()), listOf(subtitleFormats.first(), duplicate))) {
            val player = FakePlayer(Tracks(listOf(group("text", tracks))))
            prepareTrackSelection(player.instance, prefs, enabledByDefault = false)
            assertFalse(applySubtitleEnabledState(player.instance, prefs, enabledByDefault = false))
            assertFalse(applyRememberedSubtitle(player.instance, prefs))
            assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        }
    }

    private fun version(id: String?) = buildMediaItem(
        PlaybackPlan("https://example.test/movie", PlayMethod.DirectPlay,
            emptyList(), emptyList(), emptyList(), null, 0L, mediaSourceId = id), false,
    )

    @Test
    fun detailAudioMatchesTheVersionLanguageAndChannelsAfterReordering() {
        val formats = listOf(2, 6).map { channels ->
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).setLanguage("en")
                .setChannelCount(channels).setLabel("Original").build()
        }
        val audio = group("audio", formats)
        val player = FakePlayer(Tracks(listOf(audio)))
        val ref = ItemPlaybackPrefsStore.TrackRef("Original · eng · EAC3", "eng", "Original", 6, sourceId = "4k")
        val prefs = ItemPlaybackPrefsStore.ItemPrefs("episode", mediaSourceId = "4k", audioTrack = ref)
        player.mediaItem = version("4k")
        applyRememberedAudio(player.instance, prefs)
        assertEquals(listOf(1), player.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)

        prepareTrackSelection(player.instance, prefs, enabledByDefault = true)
        player.mediaItem = version("HD")
        applyRememberedAudio(player.instance, prefs)
        assertTrue(player.parameters.overrides.isEmpty())
        player.mediaItem = version(null)
        applyRememberedAudio(player.instance, prefs)
        assertTrue(player.parameters.overrides.isEmpty())
    }

    @Test
    fun detailSubtitleWaitsForItsOwnVersionAndMatchesAnUntitledExternalTrack() {
        val subtitle = Format.Builder().setId("sidecar").setLanguage("zh").setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build()
        val text = group("text", listOf(subtitle), selected = -1)
        val player = FakePlayer(Tracks(listOf(text)))
        val ref = ItemPlaybackPrefsStore.TrackRef("中文 · SRT", "chi", rawLabel = "", sourceId = "4k")
        val prefs = ItemPlaybackPrefsStore.ItemPrefs("episode", subtitleTrack = ref)
        player.mediaItem = version("4k")
        prepareTrackSelection(player.instance, prefs, enabledByDefault = false)
        assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        assertTrue(applySubtitleEnabledState(player.instance, prefs, false))
        assertTrue(applyRememberedSubtitle(player.instance, prefs))
        assertEquals(listOf(0), player.parameters.overrides[text.mediaTrackGroup]?.trackIndices)
        assertFalse(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)

        prepareTrackSelection(player.instance, prefs, enabledByDefault = false)
        player.mediaItem = version("HD")
        assertFalse(applySubtitleEnabledState(player.instance, prefs, false))
        assertFalse(applyRememberedSubtitle(player.instance, prefs))
        assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        assertTrue(player.parameters.overrides.isEmpty())
    }

    @Test
    fun missingUnsupportedAndAmbiguousDetailSubtitlesFollowTheGlobalSetting() {
        val first = subtitleFormats.first()
        val second = first.buildUpon().setId("duplicate").build()
        val ref = ItemPlaybackPrefsStore.TrackRef("English", "eng", first.label, sourceId = "4k")
        val prefs = ItemPlaybackPrefsStore.ItemPrefs("episode", subtitleTrack = ref)
        for (groups in listOf(
            listOf(group("text", listOf(subtitleFormats.last()))),
            listOf(group("text", listOf(first), supported = false)),
            listOf(group("text", listOf(first, second))),
            listOf(group("embedded", listOf(first)), group("external", listOf(second))),
        )) {
            val player = FakePlayer(Tracks(groups)).apply { mediaItem = version("4k") }
            assertFalse(applySubtitleEnabledState(player.instance, prefs, false))
            assertFalse(applyRememberedSubtitle(player.instance, prefs))
            assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
            assertTrue(applySubtitleEnabledState(player.instance, prefs, true))
            assertFalse(applyRememberedSubtitle(player.instance, prefs))
            assertTrue(player.parameters.overrides.isEmpty())
        }
    }

    @Test
    fun unsupportedOrStaleManualAudioSelectionNeverOverwritesTrackMemory() {
        val unsupported = group("audio", audioFormats, supported = false)
        val player = FakePlayer(Tracks(listOf(unsupported)))
        var remembered = 0
        val option = options(player.instance.currentTracks, C.TRACK_TYPE_AUDIO)[1]
        assertFalse(option.supported)
        assertFalse(selectManualTrack(player.instance, option, false) { remembered++ })
        // A previously composed row may still claim support; validate the current runtime group.
        assertFalse(selectManualTrack(player.instance, option.copy(supported = true), false) { remembered++ })
        assertFalse(selectManualTrack(player.instance, option.copy(id = "9:1", supported = true), false) { remembered++ })
        assertEquals(0, remembered)
        assertEquals(0, player.parameterWrites)
    }

    @Test
    fun subtitleSummaryReadsTheSelectedMedia3Track() {
        val player = FakePlayer(Tracks(listOf(group("text", subtitleFormats, selected = 1))))
        val plan = PlaybackPlan("https://example.test/a", PlayMethod.DirectPlay,
            emptyList(), emptyList(), emptyList(), null, 0L)
        player.mediaItem = buildMediaItem(plan, true)
        assertEquals("中英双语", currentSubtitleLabel(player.instance))
    }

    @Test
    fun staleRowCannotSelectAnotherTrackAtTheSameIndexAfterPlanReplacement() {
        val original = Tracks(listOf(group("audio-old", audioFormats)))
        val stale = options(original, C.TRACK_TYPE_AUDIO)[1]
        val current = Tracks(listOf(group("audio-new", audioFormats.reversed())))
        val player = FakePlayer(current)
        var remembered = false

        assertFalse(selectManualTrack(player.instance, stale, false) { remembered = true })
        assertFalse(remembered)
        assertEquals(0, player.parameterWrites)
        assertTrue(selectManualTrack(player.instance, options(current, C.TRACK_TYPE_AUDIO)[1], false) { remembered = true })
        assertTrue(remembered)
    }

    @Test
    fun repeatedAudioAndSubtitleSwitchesKeepOnlyTheLatestChoiceOfEachType() {
        val audio = group("audio", audioFormats)
        val text = group("text", subtitleFormats)
        val tracks = Tracks(listOf(audio, text))
        val player = FakePlayer(tracks)
        repeat(6) { attempt ->
            val index = attempt % 2
            selectTrack(player.instance, options(tracks, C.TRACK_TYPE_AUDIO)[index], false)
            selectTrack(player.instance, options(tracks, C.TRACK_TYPE_TEXT)[index], true)
            assertEquals(listOf(index), player.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
            assertEquals(listOf(index), player.parameters.overrides[text.mediaTrackGroup]?.trackIndices)
            assertEquals(2, player.parameters.overrides.size)
        }
        selectTrack(player.instance, TrackOption(TEXT_OFF_ID, "off", false), true)
        assertEquals(null, player.parameters.overrides[text.mediaTrackGroup])
        assertTrue(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        assertEquals(listOf(1), player.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
        selectTrack(player.instance, options(tracks, C.TRACK_TYPE_TEXT)[0], true)
        assertFalse(C.TRACK_TYPE_TEXT in player.parameters.disabledTrackTypes)
        assertEquals(listOf(0), player.parameters.overrides[text.mediaTrackGroup]?.trackIndices)
    }

    private fun options(tracks: Tracks, type: Int) = buildTrackOptions(tracks, type, "Audio", "Text", "%d channels")

    private fun TrackOption.trackRef() = ItemPlaybackPrefsStore.TrackRef(
        label = label,
        language = language,
        rawLabel = rawLabel,
        channels = channels,
    )

    private fun group(id: String, formats: List<Format>, selected: Int = 0, supported: Boolean = true) = Tracks.Group(
        TrackGroup(id, *formats.toTypedArray()),
        false,
        IntArray(formats.size) { if (supported) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE },
        BooleanArray(formats.size) { it == selected },
    )

    private val audioFormats = listOf(
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setLanguage("en").setLabel("Stereo").setChannelCount(2).build(),
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setLanguage("en").setLabel("Surround").setChannelCount(6).build(),
    )

    private val subtitleFormats = listOf(
        Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage("en").setLabel("普通字幕").build(),
        Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage("en").setLabel("中英双语").build(),
    )

    /** 使用真实 Tracks/参数对象，只替身 Player 访问，不连接媒体地址或启动解码器。 */
    private class FakePlayer(tracks: Tracks) {
        var mediaItem: MediaItem? = null
        var parameters = TrackSelectionParameters.Builder().build()
        var parameterWrites = 0
        val instance: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, arguments ->
            when (method.name) {
                "getCurrentTracks" -> tracks
                "getCurrentMediaItem" -> mediaItem
                "getTrackSelectionParameters" -> parameters
                "setTrackSelectionParameters" -> {
                    parameterWrites++
                    parameters = arguments!![0] as TrackSelectionParameters
                    null
                }

                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player
    }
}
