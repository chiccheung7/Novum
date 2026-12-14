package com.novum.tv.ui.screen.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.video.VideoFrameMetadataListener

internal enum class VideoBadge { DolbyVision, Hdr10Plus, Hdr10, Hlg }

/** Only rendered formats qualify. Neither the catalogue nor the TV capability list proves decoding. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class RenderedVideoFormat : VideoFrameMetadataListener {
    @Volatile var badge: VideoBadge? = null
        private set
    private var decoderMime: String? = null
    @Volatile private var lastInput: Format? = null
    @Volatile private var lastOutput: MediaFormat? = null

    @Synchronized
    fun badgeFor(selected: Format?): VideoBadge? {
        val rendered = lastInput ?: return null
        if (selected == null) return null
        if (selected == rendered) return badge
        if (selected.id != null && rendered.id != null && selected.id != rendered.id) return null
        if (selected.sampleMimeType != rendered.sampleMimeType) return null
        if (selected.height > 0 && rendered.height > 0 && selected.height != rendered.height) return null
        if (selected.codecs != null && rendered.codecs != null && selected.codecs != rendered.codecs) return null
        return badge
    }

    @Synchronized
    fun onDecoderConfigured(mime: String) {
        decoderMime = mime
        reset()
    }

    @Synchronized
    fun reset() {
        badge = null
        lastInput = null
        lastOutput = null
    }

    override fun onVideoFrameAboutToBeRendered(
        presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?,
    ) {
        // Called on the playback thread. Avoid parsing or dispatching anything per frame.
        if (format === lastInput && mediaFormat === lastOutput) return
        update(format, mediaFormat)
    }

    @Synchronized
    private fun update(input: Format, output: MediaFormat?) {
        lastInput = input
        lastOutput = output
        // Software renderers may have no MediaCodec output. Never infer HDR from the source alone.
        if (output == null) {
            badge = null
            return
        }
        val transfer = output.intOrNull(MediaFormat.KEY_COLOR_TRANSFER) ?: Format.NO_VALUE
        val plus = Build.VERSION.SDK_INT >= 29 && try {
            output.getByteBuffer(MediaFormat.KEY_HDR10_PLUS_INFO)?.hasRemaining() == true
        } catch (_: ClassCastException) { false }
        badge = decodedVideoBadge(decoderMime, transfer, plus, output.intOrNull(MediaFormat.KEY_PROFILE))
    }
}

private fun MediaFormat.intOrNull(key: String): Int? = if (containsKey(key)) {
    try { getInteger(key) } catch (_: ClassCastException) { null }
} else null

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun decodedVideoBadge(mime: String?, transfer: Int, dynamicMetadata: Boolean, profile: Int?): VideoBadge? {
    if (mime == null || transfer == C.COLOR_TRANSFER_SDR || transfer == C.COLOR_TRANSFER_LINEAR) return null
    if (transfer == C.COLOR_TRANSFER_HLG) return VideoBadge.Hlg
    if (mime == MimeTypes.VIDEO_DOLBY_VISION) return VideoBadge.DolbyVision
    val plusProfile = Build.VERSION.SDK_INT >= 29 && when (mime) {
        MimeTypes.VIDEO_H265 -> profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus
        MimeTypes.VIDEO_AV1 -> profile == CodecProfileLevel.AV1ProfileMain10HDR10Plus
        MimeTypes.VIDEO_VP9 -> profile == CodecProfileLevel.VP9Profile2HDR10Plus || profile == CodecProfileLevel.VP9Profile3HDR10Plus
        else -> false
    }
    return when {
        dynamicMetadata || plusProfile -> VideoBadge.Hdr10Plus
        transfer == C.COLOR_TRANSFER_ST2084 -> VideoBadge.Hdr10
        else -> null
    }
}
