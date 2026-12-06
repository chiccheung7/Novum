package com.novum.tv.core.player

import android.content.Context
import android.os.Build
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Keep platform codecs first and FFmpeg as fallback. The context-backed AudioSink owns
 * current-route passthrough detection; [offloadCapable] only permits it to query the actual
 * track's independent DSP offload support. Passthrough and offload are different modes.
 * Both encoded paths bypass PCM processing, including [DelayAudioProcessor].
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OffloadRenderersFactory(
    context: Context,
    private val offloadCapable: Boolean,
    /** 音频直通开关（false 时 sink 拒绝压缩格式与 offload，强制先解码为 PCM）。 */
    private val passthrough: Boolean = true,
    /** One-session retry after a supported SDR hardware video decoder fails. */
    private val preferSoftwareVideo: Boolean = false,
    /** 音频延迟毫秒（音画同步微调，运行时变更经 configure 生效）。 */
    private val audioDelayMs: () -> Long = { 0L },
) : DefaultRenderersFactory(context) {

    init {
        // FFmpeg 扩展（app/libs AAR）：平台解不了的音视频软解兜底；
        // 平台解码器仍优先——扩展只做兜底，不抢硬解
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
    }

    /**
     * RendererConfiguration overrides sink.setOffloadMode during track selection. Set the
     * real preference, allowing PCM/decoder fallback rather than requiring offload tracks.
     * Keep speed changes supported so DSP selection cannot silently break the TV speed control.
     */
    fun configureAudioOffload(player: Player) {
        val allowed = passthrough && offloadCapable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(if (allowed) AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                    else AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                .setIsGaplessSupportRequired(false)
                .setIsSpeedChangeSupportRequired(true)
                .build())
            .build()
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        // Only change video priority. FFmpeg audio must not preempt working platform/offload audio.
        super.buildVideoRenderers(context,
            if (preferSoftwareVideo) EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
            allowedVideoJoiningTimeMs, out)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val builder = DefaultAudioSink.Builder(context)
            // Preserve factory configuration instead of silently dropping its sink options.
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
        // 音画同步微调：PCM 路径的延迟处理器（直通 bitstream 不经处理器）
        builder.setAudioProcessors(arrayOf(DelayAudioProcessor(audioDelayMs)))
        val sink = builder.build()
        // Media3 1.11 ignores Builder(context).setAudioCapabilities(): context-backed
        // outputs detect capabilities dynamically. Gate the renderer's bypass/offload probes
        // instead, so disabling passthrough also keeps PCM processors in the audio path.
        return if (passthrough) sink else PcmOnlyAudioSink(sink)
    }
}

/** Keep platform routing and PCM capabilities while preventing compressed decoder bypass. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PcmOnlyAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED
}
