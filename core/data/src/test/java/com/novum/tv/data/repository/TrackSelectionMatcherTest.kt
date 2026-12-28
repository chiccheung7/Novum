package com.novum.tv.data.repository

import com.novum.tv.model.MediaTrackOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSelectionMatcherTest {
    @Test fun normalizesIsoLanguageCodesAndUnicodeLabels() {
        assertEquals("zh", TrackSelectionMatcher.normalizeLanguage("CHI"))
        assertEquals("en-us", TrackSelectionMatcher.normalizeLanguage("eng_US"))
        assertTrue(TrackSelectionMatcher.languageMatches("chi", "zh-Hans"))
        assertTrue(!TrackSelectionMatcher.languageMatches("zh-Hant", "zh-Hans"))
        assertEquals("original stereo", TrackSelectionMatcher.normalizeLabel("  Original　Stereo  "))
    }

    @Test fun uniqueIndexKeepsChannelsDistinct() {
        val tracks = listOf(
            MediaTrackOption("英语 · 2 声道", "eng", rawLabel = "Original", channels = 2),
            MediaTrackOption("英语 · 6 声道", "eng", rawLabel = "Original", channels = 6),
        )
        assertEquals(1, TrackSelectionMatcher.uniqueIndex(
            tracks,
            ItemPlaybackPrefsStore.TrackRef("英语 · 6 声道", "eng", rawLabel = "Original", channels = 6),
        ))
    }

    @Test fun duplicateCandidatesAreAmbiguous() {
        val tracks = listOf(
            MediaTrackOption("English", "eng", rawLabel = "Original"),
            MediaTrackOption("English", "eng", rawLabel = "Original"),
        )
        val ref = ItemPlaybackPrefsStore.TrackRef("English", "eng", rawLabel = "Original")
        assertNull(TrackSelectionMatcher.uniqueIndex(tracks, ref))
    }

    @Test fun audioLanguageAndServerDefaultsPreselectRealOptions() {
        val audio = listOf(
            MediaTrackOption("中文", "chi"),
            MediaTrackOption("英文", "en-US", default = true),
            MediaTrackOption("日语", "jpn"),
        )
        fun selected(language: String) = TrackSelectionMatcher.preferredIndex(audio, language, subtitle = false)
        assertEquals(0, selected("zht"))
        assertEquals(1, selected("eng"))
        assertEquals(2, selected("ja"))
        assertEquals(1, selected(""))
        assertEquals(1, selected("kor"))
        assertEquals(0, TrackSelectionMatcher.preferredIndex(audio.drop(2), "eng", subtitle = false))
        assertNull(TrackSelectionMatcher.preferredIndex(emptyList(), "eng", subtitle = false))
    }

    @Test fun subtitlesUseScriptAndBilingualTitlesBeforeFallingBackToDefault() {
        val tracks = listOf(
            MediaTrackOption("繁體中文", "chi"), MediaTrackOption("简体中文", "zh"),
            MediaTrackOption("外掛", "chi&eng", rawLabel = "中英雙語"),
            MediaTrackOption("英语", "en-GB", default = true),
        )
        fun selected(language: String) = TrackSelectionMatcher.preferredIndex(tracks, language, subtitle = true)
        assertEquals(0, selected("zht"))
        assertEquals(1, selected("chi"))
        assertEquals(2, selected("zhdual"))
        assertEquals(3, selected("eng"))
        assertEquals(3, selected("jpn"))
        assertEquals(3, selected(""))
        assertEquals(1, TrackSelectionMatcher.preferredIndex(tracks.take(2), "zhdual", subtitle = true))
    }
}
