package com.novum.tv.data.remote.emby

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackInfoRequestDtoTest {
    @Test
    fun explicitPlaybackRequestAlwaysRequestsDirectPlayAndDirectStreamWithTranscodingDisabled() {
        val request = PlaybackInfoRequestDto(
            MediaSourceId = "source-4k",
            StartTimeTicks = 12_345_000L,
            EnableDirectPlay = true,
            EnableDirectStream = true,
            EnableTranscoding = false,
            IsPlayback = true,
        )
        val json = Json { encodeDefaults = false }
        val body = json.parseToJsonElement(json.encodeToString(PlaybackInfoRequestDto.serializer(), request)).jsonObject

        assertEquals("source-4k", body.getValue("MediaSourceId").jsonPrimitive.content)
        assertEquals(12_345_000L, body.getValue("StartTimeTicks").jsonPrimitive.long)
        assertTrue(body.getValue("EnableDirectPlay").jsonPrimitive.boolean)
        assertTrue(body.getValue("EnableDirectStream").jsonPrimitive.boolean)
        assertFalse(body.getValue("EnableTranscoding").jsonPrimitive.boolean)
        assertTrue(body.getValue("IsPlayback").jsonPrimitive.boolean)
    }

    @Test
    fun requestHasNoServerSubtitleBurnInOrEncoderProfileFields() {
        val body = Json { encodeDefaults = false }
            .parseToJsonElement(Json { encodeDefaults = false }.encodeToString(
                PlaybackInfoRequestDto.serializer(), PlaybackInfoRequestDto(),
            )).jsonObject
        assertTrue(body.keys.none { key ->
            key in setOf("DeviceProfile", "SubtitleStreamIndex", "AllowVideoStreamCopy", "MaxStreamingBitrate")
        })
    }
}
