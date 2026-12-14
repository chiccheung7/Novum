package com.novum.tv.ui.screen.player

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.media3.common.Format
import com.novum.tv.model.VideoSpec
import java.util.Locale

/** Read the system's current mode for diagnostics without requesting a mode. */
internal fun currentDisplayModeText(activity: Activity): String? {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.display
    } else {
        activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    }
    val mode = display?.mode ?: return null
    return String.format(Locale.ROOT, "%d×%d @ %.2f Hz", mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
}

/** Use the selected stream's average video bitrate, never a peak or a network speed sample. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackInfoFields(spec: VideoSpec?, selected: Format?, reportedHeight: Int) = playbackInfoFields(
    spec = spec,
    liveHeight = selected?.height?.takeIf { it > 0 } ?: reportedHeight,
    liveCodec = selected?.sampleMimeType,
    liveCodecs = selected?.codecs,
    liveFrameRate = selected?.frameRate,
    liveBitrate = selected?.averageBitrate?.toLong() ?: 0L,
)

/** Keep each field intact when a larger TV text scale forces a line break. */
internal fun playbackInfoFields(
    spec: VideoSpec?,
    liveHeight: Int = 0,
    liveCodec: String? = null,
    liveCodecs: String? = null,
    liveFrameRate: Float? = null,
    liveBitrate: Long = 0L,
): List<String> = buildList {
    val codec = liveCodec?.let(::videoCodecLabel) ?: liveCodecs?.let(::videoCodecLabel)
    val sourceCodec = spec?.codec?.let(::videoCodecLabel)
    val height = liveHeight.takeIf { it > 0 }
    val sourceHeight = spec?.height?.takeIf { it > 0 }
    // Never borrow missing properties from a different rendition of the same title.
    val matching = spec?.takeUnless {
        (codec != null && sourceCodec != null && codec != sourceCodec) ||
            (height != null && sourceHeight != null && height != sourceHeight)
    }
    (codec ?: sourceCodec?.takeIf { matching != null })?.let(::add)
    (height ?: sourceHeight?.takeIf { matching != null })?.let { add(it.toString() + "p") }
    val frameRate = liveFrameRate?.takeIf { it.isFinite() && it > 0f } ?: matching?.frameRate
    frameRate?.takeIf { it.isFinite() && it > 0f }?.let {
        add(String.format(Locale.ROOT, "%.3f", it).trimEnd('0').trimEnd('.') + "fps")
    }
    val bitrate = liveBitrate.takeIf { it > 0L } ?: matching?.bitrate
    bitrate?.takeIf { it > 0L }?.let {
        add(if (it < 100_000L) String.format(Locale.ROOT, "%.0fkbps", it / 1_000.0)
            else String.format(Locale.ROOT, "%.1fMbps", it / 1_000_000.0))
    }
}

/** Current network throughput in the compact OSD form, or null before the first sample. */
internal fun osdNetworkSpeed(bitsPerSecond: Long): String? {
    if (bitsPerSecond < 0L) return null
    val megabytesPerSecond = bitsPerSecond / 8.0 / 1_000_000.0
    return String.format(Locale.ROOT, "%.2fMB/s", megabytesPerSecond)
}

private fun videoCodecLabel(raw: String): String? {
    val value = raw.substringBefore(',').trim().uppercase(Locale.ROOT)
    return when {
        value.isEmpty() || value == "VIDEO/DOLBY-VISION" || value == "DOLBY VISION" ||
            value == "DOVI" || value == "UNKNOWN" || value == "VIDEO/UNKNOWN" -> null
        value.contains("HEVC") || value.contains("H265") || value.contains("H.265") ||
            value.contains("HVC1") || value.contains("HEV1") || value.contains("DVHE") || value.contains("DVH1") -> "HEVC"
        value.contains("AVC") || value.contains("H264") || value.contains("H.264") ||
            value.contains("DVA1") || value.contains("DVAV") -> "AVC"
        value.contains("AV1") || value.contains("AV01") || value.contains("DAV1") -> "AV1"
        value.contains("VP9") || value.contains("VP09") -> "VP9"
        value.contains("VP8") || value.contains("VP08") -> "VP8"
        value.contains("MPEG2") || value.contains("MPEG-2") -> "MPEG-2"
        else -> value.removePrefix("VIDEO/").takeIf { it.isNotBlank() && it.length <= 15 }
    }
}
