package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.test.core.app.ApplicationProvider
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
        val old = FakePlayer(Tracks(listOf(group("old", listOf(audio("Main", "en", 2), audio("Commentary", "eng", 6)), 1))))
        val replacement = group("native", listOf(audio("  COMMENTARY  ", "en", 6), audio("Main", "eng", 2)), 1)
        val next = FakePlayer(Tracks(listOf(replacement)))
        val continuity = EngineTrackContinuity()

        continuity.capture(old.player)
        assertTrue(continuity.restore(next.player))

        assertEquals(listOf(0), next.parameters.overrides[replacement.mediaTrackGroup]?.trackIndices)
    }

    @Test
    fun sameSourceOrdinalBridgesMissingTitlesAndDifferentNativeIds() {
        val old = FakePlayer(Tracks(listOf(group("exo", listOf(text("", "chi"), text("", "chi")), 1))))
        val replacement = group("vlc", listOf(text("Track 1", "zh"), text("Track 2", "zho")), 0)
        val next = FakePlayer(Tracks(listOf(replacement)), plan(url = "https://media.test/new-token"))
        val continuity = EngineTrackContinuity()

        continuity.capture(old.player)
        assertTrue(continuity.restore(next.player))

        assertEquals(listOf(1), next.parameters.overrides[replacement.mediaTrackGroup]?.trackIndices)
        assertFalse(C.TRACK_TYPE_TEXT in next.parameters.disabledTrackTypes)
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
        var parameters = TrackSelectionParameters.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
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
