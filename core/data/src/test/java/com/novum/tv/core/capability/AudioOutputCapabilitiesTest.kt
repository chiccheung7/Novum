package com.novum.tv.core.capability

import android.media.AudioFormat
import android.media.AudioManager
import org.junit.Assert.*
import org.junit.Test

class AudioOutputCapabilitiesTest {
    @Test fun nextNegotiationSeesReceiverConnectedThenDisconnectedWithoutReenumeratingVideo() {
        var deviceReads = 0
        var audioReads = 0
        var output = AudioOutputCapabilities()
        val provider = RouteAwareDeviceCapabilities(
            device = { deviceReads++; DeviceCapabilities(videoCodecs = setOf("h264", "hevc"), supportsHdr = true) },
            audio = { audioReads++; output },
        )
        assertEquals("aac,mp3,flac,opus", provider.audioCodecDeclaration(true))
        output = AudioOutputCapabilities(setOf("eac3", "truehd"), offload = false)
        assertEquals("aac,mp3,flac,opus,eac3,truehd", provider.audioCodecDeclaration(true))
        assertFalse(provider.capabilities.supportsAudioOffload)
        output = AudioOutputCapabilities()
        assertEquals("aac,mp3,flac,opus", provider.audioCodecDeclaration(true))
        assertEquals(setOf("h264", "hevc"), provider.capabilities.videoCodecs)
        assertTrue(provider.capabilities.supportsHdr)
        assertEquals(1, deviceReads)
        assertEquals(6, audioReads)
    }

    @Test fun disablingPassthroughDoesNotAdvertiseCurrentReceiverEncodings() {
        val provider = RouteAwareDeviceCapabilities({ DeviceCapabilities() }, { AudioOutputCapabilities(setOf("dts", "truehd")) })
        assertEquals("aac,mp3,flac,opus", provider.audioCodecDeclaration(false))
    }

    @Test fun bitstreamSupportDoesNotClaimDspOffload() {
        assertEquals(AudioEncodingSupport(passthrough = true),
            audioOutputSupportFromDirectFlags(AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED))
    }

    @Test fun offloadSupportDoesNotAdvertiseBitstreamPassthrough() {
        val flags = AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED or AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED
        assertEquals(AudioEncodingSupport(offload = true), audioOutputSupportFromDirectFlags(flags))
    }

    @Test fun combinedDirectModesRetainBothAndNoSupportRetainsNeither() {
        assertEquals(AudioEncodingSupport(true, true), audioOutputSupportFromDirectFlags(
            AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED or AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED))
        assertEquals(AudioEncodingSupport(), audioOutputSupportFromDirectFlags(AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED))
    }

    @Test fun failedVendorProbeIsIsolatedAndLosslessFormatsRequireTheirOwnPositiveProbe() {
        val encodings = listOf("ac3" to AudioFormat.ENCODING_AC3, "dts" to AudioFormat.ENCODING_DTS,
            "dts" to AudioFormat.ENCODING_DTS_HD, "truehd" to AudioFormat.ENCODING_DOLBY_TRUEHD)
        val actual = probeAudioOutputCapabilities(encodings) { encoding ->
            when (encoding) {
                AudioFormat.ENCODING_DTS -> throw IllegalArgumentException("Vendor probe failed")
                AudioFormat.ENCODING_DTS_HD -> AudioEncodingSupport(passthrough = true)
                AudioFormat.ENCODING_DOLBY_TRUEHD -> AudioEncodingSupport(offload = true)
                else -> AudioEncodingSupport()
            }
        }
        assertEquals(setOf("dts"), actual.passthrough)
        assertTrue(actual.offload)
    }

    @Test fun unsupportedRouteDoesNotInheritCapabilitiesFromEarlierProbe() {
        val encodings = listOf("ac3" to AudioFormat.ENCODING_AC3)
        assertEquals(setOf("ac3"), probeAudioOutputCapabilities(encodings) { AudioEncodingSupport(passthrough = true) }.passthrough)
        assertEquals(AudioOutputCapabilities(), probeAudioOutputCapabilities(encodings) { throw UnsupportedOperationException() })
    }
}
