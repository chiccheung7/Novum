package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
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
class EngineTrackContinuityTest {
    @Test
    fun semanticMatchNormalizesLanguagesAndFindsReorderedTracksBeforeOrdinal() {
        val commentary = audio("Commentary", "eng", 6).buildUpon().setId("2").build()
        val renamedMain = audio("Main", "eng", 2).buildUpon().setId("2").build()
        val old = FakePlayer(Tracks(listOf(
            group("old", listOf(audio("Main", "en", 2), commentary), 1),
            group("text", listOf(text("简体中文", "zh"), text("中英双语", "zh")), 1),
        )))
        val replacement = group("native", listOf(audio("  COMMENTARY  ", "en", 6), renamedMain), 1)
        val subtitles = group("new-text", listOf(text("中英双语", "zh"), text("简体中文", "zh")), 1)
        val next = FakePlayer(Tracks(listOf(replacement, subtitles)))
        val continuity = EngineTrackContinuity()

        continuity.capture(old.player)
        assertTrue(continuity.restore(next.player))

        assertEquals(listOf(0), next.parameters.overrides[replacement.mediaTrackGroup]?.trackIndices)
        assertEquals(listOf(0), next.parameters.overrides[subtitles.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun manualChoicesSurviveReorderingOfOtherwiseIdenticalAudioAndSubtitleTracks() {
        val aac = audio("", "en", 6).buildUpon().setId("aac").build()
        val ac3 = aac.buildUpon().setId("ac3").setSampleMimeType(MimeTypes.AUDIO_AC3).build()
        val first = text("Chinese", "zh").buildUpon().setId("traditional").build()
        val second = first.buildUpon().setId("simplified").build()
        val old = FakePlayer(Tracks(listOf(
            group("audio", listOf(aac, ac3), 0),
            group("subtitles", listOf(first, second), 0),
        )))
        val continuity = EngineTrackContinuity()
        for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            val option = buildTrackOptions(old.tracks, type, "Audio", "Subtitle", "%d channels")[1]
            val isText = type == C.TRACK_TYPE_TEXT
            assertTrue(selectManualTrack(old.player, option, isText) { continuity.onManualSelection(old.player, isText) })
        }
        // The UI has switched both tracks, while the engine still reports the original selection.
        continuity.capture(old.player)
        val replacementAudio = group("new-audio", listOf(ac3, aac), 1)
        val replacementText = group("new-text", listOf(second, first), 1)
        val next = FakePlayer(Tracks(listOf(replacementAudio, replacementText)))
        assertTrue(continuity.restore(next.player))
        assertEquals(listOf(0), next.parameters.overrides[replacementAudio.mediaTrackGroup]?.trackIndices)
        assertEquals(listOf(0), next.parameters.overrides[replacementText.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun duplicateOrBlankFormatIdsKeepTheOrdinalFallback() {
        for (id in listOf("same", " ")) {
            val chosen = text("Chinese", "zh").buildUpon().setId(id).build()
            val other = chosen.buildUpon().setId("other").build()
            val old = FakePlayer(Tracks(listOf(group("old", listOf(other, chosen), 1))))
            val replacement = group("new", listOf(chosen, if (id.isBlank()) other else chosen), 0)
            val next = FakePlayer(Tracks(listOf(replacement)))
            val continuity = EngineTrackContinuity()
            continuity.capture(old.player)
            assertTrue(continuity.restore(next.player))
            assertEquals(listOf(1), next.parameters.overrides[replacement.mediaTrackGroup]?.trackIndices)
        }
    }

    @Test
    fun emptyTracksWaitAndEachTypeRestoresOnlyOnceWithoutUndoingManualChanges() {
        val old = FakePlayer(Tracks(listOf(
            group("old-audio", listOf(audio("", "en", 2), audio("", "ja", 2)), 1),
            group("old-text", listOf(text("English", "en")), 0),
        )))
        val next = FakePlayer(Tracks.EMPTY)
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertFalse(continuity.restore(old.player))
        assertTrue(continuity.restore(next.player))
        assertEquals(0, next.writes)
        val audio = group("new-audio", listOf(audio("A", "eng", 2), audio("B", "jpn", 2)), 0)
        next.tracks = Tracks(listOf(audio))
        // A synchronous nested track callback must observe that audio is already handled.
        next.onWrite = { assertTrue(continuity.restore(next.player)) }
        assertTrue(continuity.restore(next.player))
        assertEquals(1, next.writes)
        next.parameters = next.parameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(audio.mediaTrackGroup, 0)).build()
        val text = group("new-text", listOf(text("English", "eng")), -1)
        next.tracks = Tracks(listOf(audio, text))
        assertTrue(continuity.restore(next.player))
        assertEquals(2, next.writes)
        assertEquals(listOf(0), next.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
        repeat(3) { assertTrue(continuity.restore(next.player)) }
        assertEquals(2, next.writes)

        // A retry can reuse the exact plan but replace both the item and its track groups.
        next.onWrite = null
        next.item = mediaItem(requireNotNull(next.player.activePlaybackPlan()))
        val refreshed = group("refreshed", listOf(audio.getTrackFormat(1), audio.getTrackFormat(0)), 0)
        next.tracks = Tracks(listOf(refreshed))
        assertFalse(continuity.restore(next.player))
        applyRememberedAudio(next.player, ItemPlaybackPrefsStore.ItemPrefs(
            itemId = "movie", audioTrack = ItemPlaybackPrefsStore.TrackRef("A", audio.getTrackFormat(0).language),
        ))
        assertEquals(listOf(1), next.parameters.overrides[refreshed.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun closingSubtitlesWhileWaitingForTheBilingualTrackStillAllowsAudioRestoration() {
        val old = FakePlayer(Tracks(listOf(
            group("old-audio", listOf(audio("English", "en", 6)), 0),
            group("old-text", listOf(text("中英双语", "zh")), 0),
        )))
        val next = FakePlayer(Tracks(listOf(group("early", listOf(text("English", "en")), 0))))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(next.player))
        assertEquals(0, next.writes)
        continuity.onManualSelection(next.player, isText = true)
        next.parameters = next.parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val audio = group("new-audio", listOf(audio("English", "eng", 6)), -1)
        next.tracks = Tracks(listOf(audio, group("late", listOf(text("中英双语", "zh")), -1)))
        assertTrue(continuity.restore(next.player))
        assertTrue(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
        assertEquals(setOf(audio.mediaTrackGroup), next.parameters.overrides.keys)
    }

    @Test
    fun subtitleOffSurvivesNativeDefaultsWithoutRepeatedWrites() {
        val old = FakePlayer(Tracks(listOf(group("old", listOf(text("Default", "en")), -1))))
        old.parameters = old.parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val next = FakePlayer(Tracks(listOf(group("new", listOf(text("Default", "en")), 0))))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)

        assertTrue(continuity.restore(next.player))
        assertTrue(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
        next.parameters = next.parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        assertTrue(continuity.restore(next.player))
        assertFalse(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
        assertEquals(1, next.writes)
    }

    @Test
    fun changedSourceOrAccountInvalidatesTheHandoffPermanently() {
        listOf(plan(source = "version-b"), plan(account = "different-account")).forEach { unrelated ->
            val tracks = Tracks(listOf(group("audio", listOf(audio("Main", "en", 2)), 0)))
            val continuity = EngineTrackContinuity()
            continuity.capture(FakePlayer(tracks).player)
            val next = FakePlayer(tracks, unrelated)
            assertFalse(continuity.restore(next.player))
            next.item = mediaItem(plan())
            assertFalse(continuity.restore(next.player))
            assertEquals(0, next.writes)
        }
    }

    @Test
    fun sourcesWithoutIdsRequireTheExactPlaybackUrlAndUnsupportedOrdinalIsNeverSelected() {
        val old = FakePlayer(Tracks(listOf(group("old", listOf(audio("", "en", 2)), 0))), plan(source = null))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        val changedUrl = FakePlayer(old.tracks, plan(source = null, url = "https://media.test/different"))
        assertFalse(continuity.restore(changedUrl.player))
        continuity.capture(old.player)
        val unsupported = FakePlayer(Tracks(listOf(group("new", listOf(audio("Native track", "en", 2)), 0, supported = false))), plan(source = null))
        assertTrue(continuity.restore(unsupported.player))
        assertEquals(0, unsupported.writes)
    }

    @Test
    fun knownConflictingLanguageNeverRestoresByOrdinalAndLaterMatchingTrackCanRestore() {
        val original = audio("Original", "ja", 6).buildUpon().setId("1").build()
        val reusedId = original.buildUpon().setLanguage("eng").build()
        val old = FakePlayer(Tracks(listOf(group("old", listOf(original), 0))))
        val next = FakePlayer(Tracks(listOf(group("wrong-language", listOf(reusedId), 0))))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)

        assertTrue(continuity.restore(next.player))
        assertEquals(0, next.writes)
        val matching = group("now-available", listOf(audio("Default", "eng", 2), audio("Original", "jpn", 2)), 0)
        next.tracks = Tracks(listOf(matching))
        assertTrue(continuity.restore(next.player))
        // Channel downmixing must not defeat the matching audio language.
        assertEquals(listOf(1), next.parameters.overrides[matching.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun chineseScriptConflictIsRejectedButMissingRegionMetadataStillMatches() {
        val old = FakePlayer(Tracks(listOf(group("old", listOf(text("Chinese", "zh-Hans-CN")), 0))))
        val next = FakePlayer(Tracks(listOf(group("traditional", listOf(text("Chinese", "zh-Hant")), 0))))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(next.player))
        assertEquals(0, next.writes)
        val simplified = group("simplified", listOf(text("Chinese", "chi-Hans")), -1)
        next.tracks = Tracks(listOf(simplified))
        assertTrue(continuity.restore(next.player))
        assertEquals(listOf(0), next.parameters.overrides[simplified.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun rapidSwitchBeforeTracksArriveKeepsAudioSelectionAlongsideSubtitleOff() {
        val old = FakePlayer(Tracks(listOf(group("old", listOf(audio("English", "en", 2), audio("Japanese", "ja", 2)), 1))))
        old.parameters = old.parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val loading = FakePlayer(Tracks.EMPTY)
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(loading.player))
        assertTrue(C.TRACK_TYPE_TEXT in loading.parameters.disabledTrackTypes)
        continuity.capture(loading.player)
        val audio = group("final", listOf(audio("Japanese", "jpn", 2), audio("English", "eng", 2)), 1)
        val next = FakePlayer(Tracks(listOf(audio)))
        assertTrue(continuity.restore(next.player))
        assertTrue(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
        assertEquals(listOf(0), next.parameters.overrides[audio.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun initializingLanguageDefaultsCannotEraseRestoredTracksButExplicitChangesCan() {
        val audio = group("audio", listOf(audio("Japanese", "ja", 2)), 0)
        val text = group("text", listOf(text("Japanese", "ja")), 0)
        val next = FakePlayer(Tracks(listOf(audio, text)))
        next.parameters = next.parameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(audio.mediaTrackGroup, 0))
            .setOverrideForType(TrackSelectionOverride(text.mediaTrackGroup, 0)).build()
        val languages = EngineLanguagePreferences()
        languages.apply(next.player, "en", "en")
        assertEquals(2, next.parameters.overrides.size)
        languages.apply(next.player, "en", "zh-Hans")
        assertEquals(1, next.parameters.overrides.size)
        assertTrue(next.parameters.overrides.containsKey(audio.mediaTrackGroup))
        languages.apply(next.player, "ja", "zh-Hans")
        assertTrue(next.parameters.overrides.isEmpty())
    }

    @Test
    fun audioLanguageAliasesShareOnePreferenceWithoutErasingManualSelections() {
        val main = group("audio", listOf(audio("English", "en", 2)), 0)
        val next = FakePlayer(Tracks(listOf(main)))
        next.parameters = next.parameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(main.mediaTrackGroup, 0)).build()
        val languages = EngineLanguagePreferences()
        for (code in listOf("chi", "zht", "zh", "zho", " ZHT ")) {
            languages.apply(next.player, code, "zht")
            assertEquals(listOf("zh"), next.parameters.preferredAudioLanguages)
            assertTrue(next.parameters.overrides.containsKey(main.mediaTrackGroup))
        }
        assertEquals(1, next.writes)
        val subtitleTags = next.parameters.preferredTextLanguages
        for ((code, expected) in listOf("eng" to "en", "jpn" to "ja", "kor" to "ko")) {
            languages.apply(next.player, code, "zht")
            assertEquals(listOf(expected), next.parameters.preferredAudioLanguages)
            assertEquals(subtitleTags, next.parameters.preferredTextLanguages)
            assertTrue(next.parameters.overrides.isEmpty())
        }
        languages.apply(next.player, "", "zht")
        assertTrue(next.parameters.preferredAudioLanguages.isEmpty())
    }

    @Test
    fun rapidSwitchUsesRequestedOverridesBeforeNativeSelectionAcknowledgement() {
        val old = FakePlayer(Tracks(listOf(
            group("old-audio", listOf(audio("English", "en", 2), audio("Japanese", "ja", 2)), 1),
            group("old-text", listOf(text("English", "en")), 0),
        )))
        val pendingAudio = group("pending-audio", listOf(audio("English", "eng", 2), audio("Japanese", "jpn", 2)), 0)
        val pendingText = group("pending-text", listOf(text("English", "eng")), -1)
        val pending = FakePlayer(Tracks(listOf(pendingAudio, pendingText)))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(pending.player))
        assertEquals(listOf(1), pending.parameters.overrides[pendingAudio.mediaTrackGroup]?.trackIndices)
        assertEquals(listOf(0), pending.parameters.overrides[pendingText.mediaTrackGroup]?.trackIndices)
        // The native snapshot still reports its former/default selection.
        continuity.capture(pending.player)
        val finalAudio = group("final-audio", listOf(audio("Japanese", "jpn", 2), audio("English", "eng", 2)), 1)
        val finalText = group("final-text", listOf(text("English", "en")), -1)
        val next = FakePlayer(Tracks(listOf(finalAudio, finalText)))
        assertTrue(continuity.restore(next.player))
        assertEquals(listOf(0), next.parameters.overrides[finalAudio.mediaTrackGroup]?.trackIndices)
        assertEquals(listOf(0), next.parameters.overrides[finalText.mediaTrackGroup]?.trackIndices)
        assertFalse(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
    }

    @Test
    fun explicitSubtitleOffOverridesPendingTextSelectionDuringRapidSwitch() {
        val old = FakePlayer(Tracks(listOf(group("old-text", listOf(text("English", "en")), 0))))
        val pendingText = group("pending-text", listOf(text("English", "eng")), -1)
        val pending = FakePlayer(Tracks(listOf(pendingText)))
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(pending.player))
        pending.parameters = pending.parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        continuity.capture(pending.player)
        val next = FakePlayer(Tracks(listOf(group("final-text", listOf(text("English", "en")), 0))))
        assertTrue(continuity.restore(next.player))
        assertTrue(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
        assertTrue(next.parameters.overrides.isEmpty())
    }

    @Test
    fun rapidSwitchRetainsPendingReferencesWhenTracksAreTemporarilyUnselectedOrUnavailable() {
        val old = FakePlayer(Tracks(listOf(
            group("old-audio", listOf(audio("Japanese", "ja", 2)), 0),
            group("old-text", listOf(text("English", "en")), 0),
        )))
        val pending = FakePlayer(Tracks.EMPTY)
        val continuity = EngineTrackContinuity()
        continuity.capture(old.player)
        assertTrue(continuity.restore(pending.player))
        continuity.capture(pending.player)
        pending.tracks = Tracks(listOf(
            group("pending-audio", listOf(audio("English", "en", 2)), 0),
            group("pending-text", listOf(text("English", "en")), -1, supported = false),
        ))
        assertTrue(continuity.restore(pending.player))
        assertEquals(0, pending.writes)
        continuity.capture(pending.player)
        val finalAudio = group("final-audio", listOf(audio("Japanese", "jpn", 2)), -1)
        val finalText = group("final-text", listOf(text("English", "en")), -1)
        val next = FakePlayer(Tracks(listOf(finalAudio, finalText)))
        assertTrue(continuity.restore(next.player))
        assertEquals(listOf(0), next.parameters.overrides[finalAudio.mediaTrackGroup]?.trackIndices)
        assertEquals(listOf(0), next.parameters.overrides[finalText.mediaTrackGroup]?.trackIndices)
        assertFalse(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
    }

    private fun audio(label: String, language: String, channels: Int) = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC).setLabel(label).setLanguage(language).setChannelCount(channels).build()
    private fun text(label: String, language: String) = Format.Builder()
        .setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLabel(label).setLanguage(language).build()
    private fun group(id: String, formats: List<Format>, selected: Int, supported: Boolean = true) = Tracks.Group(
        TrackGroup(id, *formats.toTypedArray()), false,
        IntArray(formats.size) { if (supported) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE },
        BooleanArray(formats.size) { it == selected },
    )
    private fun plan(source: String? = "version-a", url: String = "https://media.test/video", account: String = "account") = PlaybackPlan(
        url, PlayMethod.DirectPlay, emptyList(), emptyList(), emptyList(), null, 0L,
        mediaSourceId = source, accountNamespace = account,
    )
    private fun mediaItem(plan: PlaybackPlan) = MediaItem.Builder().setUri(plan.url).setTag(plan).build()

    private inner class FakePlayer(var tracks: Tracks, plan: PlaybackPlan = plan()) {
        var item: MediaItem? = mediaItem(plan)
        var parameters = TrackSelectionParameters.Builder().build()
        var writes = 0
        var onWrite: (() -> Unit)? = null
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentTracks" -> tracks
                "getCurrentMediaItem" -> item
                "getTrackSelectionParameters" -> parameters
                "setTrackSelectionParameters" -> {
                    writes++
                    parameters = args!![0] as TrackSelectionParameters
                    onWrite?.invoke()
                    null
                }
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player
    }
}
