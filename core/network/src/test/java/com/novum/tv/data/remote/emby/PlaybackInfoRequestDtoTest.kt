package com.novum.tv.data.remote.emby

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackInfoRequestDtoTest {
    @Test
    fun universalDirectProfileExplicitlySerializesNoEncoderAndBroadLocalCapabilities() {
        val request = PlaybackInfoRequestDto(
            DeviceProfile = DeviceProfileDto.universalDirectPlay(),
            EnableDirectPlay = true, EnableDirectStream = true, EnableTranscoding = false,
        )
        val json = Json { encodeDefaults = false }
        val body = json.parseToJsonElement(json.encodeToString(PlaybackInfoRequestDto.serializer(), request)).jsonObject
        assertEquals(false, body.getValue("EnableTranscoding").jsonPrimitive.boolean)
        val profile = body.getValue("DeviceProfile").jsonObject
        assertEquals("[]", profile.getValue("TranscodingProfiles").toString())
        assertEquals(140_000_000L, profile.getValue("MaxStaticBitrate").jsonPrimitive.long)
        assertTrue(request.DeviceProfile.DirectPlayProfiles.single().AudioCodec.contains("truehd"))
        assertTrue(request.DeviceProfile.DirectPlayProfiles.single().VideoCodec.contains("vc1"))
        assertTrue(request.DeviceProfile.SubtitleProfiles.none { it.Method == "Encode" })
    }

    @Test
    fun negotiatedProfileConstrainsBitrateAndKnownEightBitOnlyHevcHardware() {
        val profile = DeviceProfileDto.forCapabilities(
            audioCodecs = "aac", videoCodecs = "h264,hevc", maxStreamingBitrate = 8_000_000,
            supportsHevcMain10 = false,
        )
        assertEquals(8_000_000L, profile.MaxStreamingBitrate)
        assertEquals("8", profile.CodecProfiles.single().Conditions.single().Value)
        assertEquals("VideoBitDepth", profile.CodecProfiles.single().Conditions.single().Property)
        assertEquals("8", DeviceProfileDto.forCapabilities("aac", "h264,hevc").CodecProfiles.single().Conditions.single().Value)
        assertTrue(DeviceProfileDto.forCapabilities("aac", "h264,hevc", supportsHevcMain10 = true).CodecProfiles.isEmpty())
    }

    @Test
    fun explicitSubtitleZeroOffZeroPositionAndFalseDirectFlagsAreNotOmitted() {
        val json = Json { encodeDefaults = false }
        for (index in listOf(0, -1)) {
            val request = PlaybackInfoRequestDto(
                MediaSourceId = "same-version",
                SubtitleStreamIndex = index,
                StartTimeTicks = 0L,
                EnableDirectPlay = false,
                EnableDirectStream = false,
                EnableTranscoding = true,
                AllowVideoStreamCopy = false,
                IsPlayback = true,
            )
            val body = json.parseToJsonElement(json.encodeToString(PlaybackInfoRequestDto.serializer(), request)).jsonObject
            assertEquals("same-version", body.getValue("MediaSourceId").jsonPrimitive.content)
            assertEquals(index, body.getValue("SubtitleStreamIndex").jsonPrimitive.int)
            assertEquals(0L, body.getValue("StartTimeTicks").jsonPrimitive.long)
            assertEquals(false, body.getValue("EnableDirectPlay").jsonPrimitive.boolean)
            assertEquals(false, body.getValue("EnableDirectStream").jsonPrimitive.boolean)
            assertEquals(false, body.getValue("AllowVideoStreamCopy").jsonPrimitive.boolean)
            assertEquals(true, body.getValue("EnableTranscoding").jsonPrimitive.boolean)
            assertEquals(true, body.getValue("IsPlayback").jsonPrimitive.boolean)
        }
    }

    @Test
    fun localSubtitleFormatsAreAdvertisedAsExternalByDefault() {
        val profile = DeviceProfileDto.forCapabilities(audioCodecs = "aac", videoCodecs = "h264")
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "ass" }.Method)
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "ssa" }.Method)
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "srt" }.Method)
    }

    @Test
    fun explicitBurnInCannotOfferAnExternalAlternativeForTheNewSubtitle() {
        val profile = DeviceProfileDto.forCapabilities(
            audioCodecs = "aac", videoCodecs = "h264", allowDirectPlay = false,
            forceSubtitleBurnIn = true,
        )
        assertTrue(profile.DirectPlayProfiles.isEmpty())
        assertTrue(profile.SubtitleProfiles.all { it.Method == "Encode" })
        assertTrue(profile.SubtitleProfiles.any { it.Format == "srt" })
        assertTrue(profile.SubtitleProfiles.any { it.Format == "ass" })
        assertTrue(profile.SubtitleProfiles.any { it.Format == "pgssub" })
    }
}
