package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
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

    @Suppress("DEPRECATION") // Build the renderer-specific exception needed to exercise recovery classification.
    private fun error(mime: String, code: Int = PlaybackException.ERROR_CODE_DECODING_FAILED,
        name: String = "MediaCodecVideoRenderer") = ExoPlaybackException.createForRenderer(
        IllegalStateException("codec"), name, 0, Format.Builder().setSampleMimeType(mime).build(),
        C.FORMAT_HANDLED, false, code,
    )
}
