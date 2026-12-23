package com.novum.tv.core.capability

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于系统 API 的能力探测实现。
 *
 * 探测策略（全部走公开 API，不依赖机型白名单）：
 * - **音频直通**：API 33+ 读取 direct bitstream 能力位，API 29–32 使用 TV direct 探测；
 *   低版本无法可靠判断，能力快照视为不支持，实际输出由本地 AudioSink 协商。
 * - **音频 offload**：独立查询当前 AudioFormat 的 DSP 能力，不从直通能力推断。
 * - **视频解码**：枚举 `MediaCodecList` 的硬件解码器，映射成 Emby 认识的编码名。
 * - **HDR**：读默认显示器的 `HdrCapabilities`。
 *
 * 视频解码器枚举、显示和内存信息在首次访问时缓存；音频路由每次读取快照时重查，
 * 避免 HDMI / 功放切换后，下一次协商仍沿用旧链路能力。实际曲目的格式仍由 AudioSink 门控。
 *
 * @param context 应用上下文。
 */
@Singleton
class AndroidCapabilityProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : CapabilityProvider {

    private val snapshots = RouteAwareDeviceCapabilities(
        device = ::detectDevice,
        audio = ::detectAudioOutput,
    )

    override val capabilities: DeviceCapabilities get() = snapshots.capabilities

    /** Cache expensive codec enumeration; route-dependent audio is merged separately. */
    private fun detectDevice(): DeviceCapabilities {
        val video = detectVideoDecoders()
        return DeviceCapabilities(
            videoCodecs = video.codecs,
            supportsHevcMain10 = video.supportsHevcMain10,
            supportsHdr = detectHdr(),
            supportsDolbyVision = detectDolbyVision(),
            isLowRam = runCatching {
                (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
            }.getOrDefault(false),
        )
    }

    /** Representative surround probes, never a guarantee for every channel/rate/profile. */
    @Suppress("DEPRECATION")
    private fun detectAudioOutput(): AudioOutputCapabilities {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return AudioOutputCapabilities()
        return probeAudioOutputCapabilities(AudioApi29.passthroughEncodings) { encoding ->
            val format = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(PROBE_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Unlike isDirectPlaybackSupported(), these flags distinguish bitstream
                // passthrough from compressed DSP offload on modern Android outputs.
                audioOutputSupportFromDirectFlags(AudioManager.getDirectPlaybackSupport(format, DIRECT_PLAYBACK_ATTRIBUTES))
            } else {
                // API 29-32 cannot separate every direct mode. This follows Media3's
                // TV surround probe; offload is still queried independently.
                AudioEncodingSupport(
                    passthrough = AudioTrack.isDirectPlaybackSupported(format, DIRECT_PLAYBACK_ATTRIBUTES),
                    offload = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        AudioManager.getPlaybackOffloadSupport(format, DIRECT_PLAYBACK_ATTRIBUTES) != AudioManager.PLAYBACK_OFFLOAD_NOT_SUPPORTED
                    } else AudioManager.isOffloadedPlaybackSupported(format, DIRECT_PLAYBACK_ATTRIBUTES),
                )
            }
        }
    }

    /** 枚举硬件解码器，映射为 Emby 使用的编码名。 */
    private fun detectVideoDecoders(): VideoDecoderCapabilities {
        val codecs = linkedSetOf<String>()
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
            ?: return VideoDecoderCapabilities(setOf("h264"), null)
        val hevcProfiles = mutableListOf<Set<Int>?>()
        infos.forEach { info ->
            // A broken vendor codec must not discard capabilities from other decoders.
            val types = runCatching {
                if (info.isEncoder || !info.isHardwareDecoder()) emptyArray() else info.supportedTypes
            }.getOrElse {
                hevcProfiles += null
                return@forEach
            }
            types.forEach { type ->
                VIDEO_MIME_TO_CODEC[type.lowercase()]?.let(codecs::add)
                if (type.equals("video/hevc", ignoreCase = true)) {
                    hevcProfiles += runCatching {
                        info.getCapabilitiesForType(type).profileLevels.map { it.profile }.toSet()
                    }.getOrNull()
                }
            }
        }
        return VideoDecoderCapabilities(
            codecs.ifEmpty { setOf("h264") },
            hevcMain10Support(hevcProfiles, Build.VERSION.SDK_INT),
        )
    }

    /** 读显示器 HDR 能力；设备没有 HDR 时返回 false。 */
    @Suppress("DEPRECATION")
    private fun detectHdr(): Boolean = runCatching {
        val display = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return@runCatching false
        display.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
    }.getOrDefault(false)

    /** 读取显示端 Dolby Vision 能力，供本地播放兼容性判断使用。 */
    @Suppress("DEPRECATION")
    private fun detectDolbyVision(): Boolean = runCatching {
        val display = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return@runCatching false
        display.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
    }.getOrDefault(false)

    private companion object {
        /** 探测用的采样率：电视输出链路几乎都支持 48kHz。 */
        const val PROBE_SAMPLE_RATE = 48_000

        /** 直通探测使用的音频属性：媒体播放、电影内容。 */
        val DIRECT_PLAYBACK_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()

        /** MIME → Emby 编码名。 */
        val VIDEO_MIME_TO_CODEC = mapOf(
            "video/avc" to "h264",
            "video/hevc" to "hevc",
            "video/x-vnd.on2.vp9" to "vp9",
            "video/av01" to "av1",
            "video/mp4v-es" to "mpeg4",
        )
    }
}

/** Initialized only by the direct audio probe, whose public APIs require Android 10. */
@RequiresApi(Build.VERSION_CODES.Q)
private object AudioApi29 {
    // Probe each compressed format independently; Media3 still checks the actual track profile.
    val passthroughEncodings: List<Pair<String, Int>> = listOf(
        "ac3" to AudioFormat.ENCODING_AC3,
        "eac3" to AudioFormat.ENCODING_E_AC3,
        "dts" to AudioFormat.ENCODING_DTS,
        "dts" to AudioFormat.ENCODING_DTS_HD,
        "truehd" to AudioFormat.ENCODING_DOLBY_TRUEHD,
    )
}

private data class VideoDecoderCapabilities(
    val codecs: Set<String>,
    val supportsHevcMain10: Boolean?,
)

/**
 * Only hardware HEVC decoders are passed here. Missing vendor profiles are unknown,
 * while no hardware HEVC decoder is a definite false. Any confirmed Main10 decoder wins.
 */
internal fun hevcMain10Support(hardwareDecoderProfiles: List<Set<Int>?>, sdkInt: Int): Boolean? {
    val main10Profiles = buildSet {
        add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
        add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10)
        if (sdkInt >= Build.VERSION_CODES.Q) {
            // The provider supplies SDK_INT. This profile ID is an inlined integer on the JVM.
            @Suppress("InlinedApi")
            add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
        }
    }
    if (hardwareDecoderProfiles.any { profiles -> profiles?.any { it in main10Profiles } == true }) return true
    if (hardwareDecoderProfiles.any { it.isNullOrEmpty() }) return null
    return false
}

/**
 * 是否为硬件解码器。
 *
 * API 29+ 有官方标记；更低版本只能按名称排除软件实现（Google 的软解名字里带 google / sw）。
 */
private fun MediaCodecInfo.isHardwareDecoder(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isHardwareAccelerated
    } else {
        val lower = name.lowercase()
        !lower.contains("google") && !lower.contains("software") && !lower.contains("sw.")
    }

/** Preserve fixed device information while each negotiation sees the current audio route. */
internal class RouteAwareDeviceCapabilities(
    device: () -> DeviceCapabilities,
    private val audio: () -> AudioOutputCapabilities,
) : CapabilityProvider {
    private val fixed by lazy(device)
    override val capabilities: DeviceCapabilities
        get() {
            val current = audio()
            return fixed.copy(audioPassthrough = current.passthrough, supportsAudioOffload = current.offload)
        }
}

internal data class AudioEncodingSupport(val passthrough: Boolean = false, val offload: Boolean = false)
internal data class AudioOutputCapabilities(val passthrough: Set<String> = emptySet(), val offload: Boolean = false)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun audioOutputSupportFromDirectFlags(flags: Int) = AudioEncodingSupport(
    passthrough = flags and AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED != 0,
    offload = flags and AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED != 0,
)

/** A broken vendor response for one encoding must not discard the other probe results. */
internal fun probeAudioOutputCapabilities(
    encodings: List<Pair<String, Int>>,
    probe: (Int) -> AudioEncodingSupport,
): AudioOutputCapabilities {
    val passthrough = linkedSetOf<String>()
    var offload = false
    encodings.forEach { (codec, encoding) ->
        val support = runCatching { probe(encoding) }.getOrDefault(AudioEncodingSupport())
        if (support.passthrough) passthrough += codec
        offload = offload || support.offload
    }
    return AudioOutputCapabilities(passthrough, offload)
}
