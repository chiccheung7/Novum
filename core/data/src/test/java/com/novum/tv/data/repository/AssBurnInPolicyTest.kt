package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.settings.AppSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssBurnInPolicyTest {
    private val ass = MediaStreamDto(Type = "Subtitle", Index = 3, Codec = "ass", Language = "zh-Hans")
    private val english = MediaStreamDto(Type = "Subtitle", Index = 4, Codec = "srt", Language = "en")

    @Test
    fun explicitServerDefaultIsReadFromTheResponseAndWinsOverConflictingDefaultFlags() {
        val source = Json.decodeFromString<MediaSourceDto>("""{
            "DefaultSubtitleStreamIndex":3,
            "MediaStreams":[
                {"Type":"Subtitle","Index":3,"Codec":"ssa"},
                {"Type":"Subtitle","Index":4,"Codec":"srt","IsDefault":true}
            ]
        }""")
        assertEquals(3, source.automaticAssBurnInIndex(AppSettings(assBurnIn = true, subtitleLanguage = ""), null))
        assertNull(source.copy(DefaultSubtitleStreamIndex = -1)
            .automaticAssBurnInIndex(AppSettings(assBurnIn = true, subtitleLanguage = ""), null))
    }

    @Test
    fun explicitLanguageOverridesAServersDifferentDefaultAndAmbiguityNeverGuesses() {
        val source = MediaSourceDto(MediaStreams = listOf(ass, english), DefaultSubtitleStreamIndex = 4)
        assertEquals(3, source.automaticAssBurnInIndex(AppSettings(assBurnIn = true), null))
        assertNull(source.automaticAssBurnInIndex(AppSettings(assBurnIn = true, subtitleLanguage = "en"), null))
        assertNull(source.copy(MediaStreams = listOf(ass, ass.copy(Index = 7)))
            .automaticAssBurnInIndex(AppSettings(assBurnIn = true), null))
    }

    @Test
    fun withoutALanguageMatchOnlyAnUnambiguousDefaultCanChooseTheAssTrack() {
        val source = MediaSourceDto(MediaStreams = listOf(ass, english))
        assertNull(source.automaticAssBurnInIndex(AppSettings(assBurnIn = true, subtitleLanguage = ""), null))
        assertEquals(3, source.copy(MediaStreams = listOf(ass.copy(IsDefault = true), english))
            .automaticAssBurnInIndex(AppSettings(assBurnIn = true, subtitleLanguage = ""), null))
        assertNull(source.copy(MediaStreams = listOf(ass.copy(Index = null)))
            .automaticAssBurnInIndex(AppSettings(assBurnIn = true), null))
    }
}
