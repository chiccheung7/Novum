package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode

/** GPU decoder policy retained while evaluating the pinned FongMi mpvlibAndroid 1.1.9 runtime. */
internal object MpvPlaybackPolicy {
    // Upstream MPVView uses this list; keep unsupported/experimental codecs out of auto probing.
    const val HWDEC_CODECS = "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1"

    data class Scaling(val upscale: String, val downscale: String)

    private val standardScaling = Scaling(upscale = "bilinear", downscale = "bilinear")
    // Separable resampling retains enhanced scaling without the polar EWA path.
    // Both initial configuration and runtime updates must use this same policy.
    private val enhancedScaling = Scaling(upscale = "lanczos", downscale = "mitchell")

    fun scaling(highQuality: Boolean): Scaling = if (highQuality) enhancedScaling else standardScaling

    fun hwdec(mode: MpvDecodeMode, sdkInt: Int): String = when (mode) {
        // The GPU path imports AImageReader/AHardwareBuffer surfaces (Android 8.0+).
        // mpv tries each listed method in order, then falls back to software decoding.
        MpvDecodeMode.Auto -> if (sdkInt >= 26) "mediacodec,mediacodec-copy" else "mediacodec-copy"
        MpvDecodeMode.Copy -> "mediacodec-copy"
        MpvDecodeMode.Software -> "no"
    }
}
