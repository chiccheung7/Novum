package com.novum.tv.core.player

import com.novum.tv.data.settings.MpvDecodeMode

/** Matches the Android hardware paths supported by the pinned mpv-android 2026-09-17 build. */
internal object MpvPlaybackPolicy {
    // Upstream MPVView uses this list; keep unsupported/experimental codecs out of auto probing.
    const val HWDEC_CODECS = "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1"

    fun hwdec(mode: MpvDecodeMode, sdkInt: Int): String = when (mode) {
        // The GPU path imports AImageReader/AHardwareBuffer surfaces (Android 8.0+).
        // mpv tries each listed method in order, then falls back to software decoding.
        MpvDecodeMode.Auto -> if (sdkInt >= 26) "mediacodec,mediacodec-copy" else "mediacodec-copy"
        MpvDecodeMode.Copy -> "mediacodec-copy"
        MpvDecodeMode.Software -> "no"
    }
}
