package com.novum.tv.core.player

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.VideoRendererEventListener

/** Optional AAR boundary. Old audio-only builds and missing JNI must never enable video retries. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object FfmpegVideoSupport {
    private val renderer: Renderer? by lazy {
        runCatching {
            Class.forName("androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer")
                .getConstructor(Long::class.javaPrimitiveType, Handler::class.java,
                    VideoRendererEventListener::class.java, Int::class.javaPrimitiveType)
                .newInstance(0L, null, null, 50) as Renderer
        }.getOrNull()
    }

    fun supports(format: Format?): Boolean = format != null && runCatching {
        renderer?.capabilities?.supportsFormat(format)?.let {
            RendererCapabilities.getFormatSupport(it) == C.FORMAT_HANDLED
        } == true
    }.getOrDefault(false)
}
