package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerSoftwareVideoRecoveryTest {
    @Test fun platformVideoDecoderFailureCanTryTheSoftwareRenderer() {
        for (code in listOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)) {
            assertTrue(isHardwareVideoDecoderFailure(error(MimeTypes.VIDEO_H265, code)))
        }
    }

    @Test fun audioNetworkDrmAndUnknownFailuresNeverSpendTheVideoRetry() {
        assertFalse(isHardwareVideoDecoderFailure(error(MimeTypes.AUDIO_AAC)))
        assertFalse(isHardwareVideoDecoderFailure(error(MimeTypes.VIDEO_H264,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
        assertFalse(isHardwareVideoDecoderFailure(error(MimeTypes.VIDEO_H264,
            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED)))
        assertFalse(isHardwareVideoDecoderFailure(PlaybackException("network", null,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
        assertFalse(isHardwareVideoDecoderFailure(null))
    }

    @Test fun anAlreadySelectedFfmpegRendererFailureDoesNotRetryItself() {
        assertFalse(isHardwareVideoDecoderFailure(error(MimeTypes.VIDEO_H264,
            name = "NovumFfmpegVideoRenderer")))
    }

    @Test fun aRefreshedUrlKeepsTheFallbackButChangingVersionOrAccountStartsWithThePlatform() {
        var probes = 0
        val recovery = SoftwareVideoRecovery { probes++; true }
        val original = plan()
        val failure = error(MimeTypes.VIDEO_H265)
        assertFalse(recovery.prefersSoftware(original))
        assertTrue(recovery.tryFallback(original, failure, null))
        assertTrue(recovery.prefersSoftware(null))
        val refreshed = original.copy(url = "https://other.example/movie", startPositionMs = 42_000L)
        recovery.onPlanApplied(refreshed)
        assertTrue(recovery.prefersSoftware(refreshed))
        assertFalse(recovery.tryFallback(refreshed, failure, null))
        assertEquals(1, probes)
        assertFalse(recovery.prefersSoftware(original.copy(accountNamespace = "second")))
        val otherVersion = original.copy(mediaSourceId = "second-file")
        assertFalse(recovery.prefersSoftware(otherVersion))
        recovery.onPlanApplied(otherVersion)
        assertFalse(recovery.prefersSoftware(null))
        assertTrue(recovery.tryFallback(otherVersion, failure, null))
        assertEquals(2, probes)
    }

    @Test fun anonymousVersionsRequireTheSameUrl() {
        val recovery = SoftwareVideoRecovery { true }
        val original = plan().copy(mediaSourceId = null)
        assertTrue(recovery.tryFallback(original, error(MimeTypes.VIDEO_H264), null))
        assertTrue(recovery.prefersSoftware(original.copy(startPositionMs = 300L)))
        assertFalse(recovery.prefersSoftware(original.copy(url = "https://media.example/other")))
    }

    @Test fun aMissingFormatCanOnlyUseTheCurrentVideoTrackForThePlatformVideoRenderer() {
        val recovery = SoftwareVideoRecovery { it.sampleMimeType == MimeTypes.VIDEO_H264 }
        val video = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        assertFalse(recovery.tryFallback(plan(), error(null), null))
        for (name in listOf("MediaCodecAudioRenderer", "NovumFfmpegVideoRenderer", "Unknown")) {
            assertFalse(recovery.tryFallback(plan(), error(null, name = name), video))
        }
        // The failing format has priority, even when another track would be supported.
        assertFalse(recovery.tryFallback(plan(), error(MimeTypes.VIDEO_H265), video))
        assertFalse(recovery.prefersSoftware(plan()))
        assertTrue(recovery.tryFallback(plan(), error(null), video))
    }

    private fun plan() = PlaybackPlan(
        "https://media.example/movie", PlayMethod.DirectPlay, emptyList(), emptyList(), emptyList(), null, 0L,
        mediaSourceId = "first-file", accountNamespace = "first",
    )

    @Suppress("DEPRECATION") // Build the renderer-specific exception needed to exercise recovery classification.
    private fun error(mime: String?, code: Int = PlaybackException.ERROR_CODE_DECODING_FAILED,
        name: String = "MediaCodecVideoRenderer") = ExoPlaybackException.createForRenderer(
        IllegalStateException("codec"), name, 0, mime?.let { Format.Builder().setSampleMimeType(it).build() },
        C.FORMAT_HANDLED, false, code,
    )
}
