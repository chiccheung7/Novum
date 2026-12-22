package com.novum.tv.core.player

import android.util.Log
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import java.util.WeakHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One native subtitle library per player; never owns or processes the video surface. */
@androidx.annotation.OptIn(UnstableApi::class)
class LibassSession private constructor(val handler: AssHandler) {
    private var closed = false
    private val failed = MutableStateFlow(false)
    val renderingFailed: StateFlow<Boolean> = failed.asStateFlow()
    private val _dialogueCues = MutableStateFlow<List<Cue>>(emptyList())
    val dialogueCues: StateFlow<List<Cue>> = _dialogueCues.asStateFlow()

    init {
        handler.renderErrorCallback = { failed.value = true }
        handler.dialogueUpdateCallback = { _dialogueCues.value = it }
    }

    /** Reuse the authenticated media DataSource for both embedded and external subtitles. */
    fun buildPlayer(
        builder: ExoPlayer.Builder,
        dataSourceFactory: DataSource.Factory,
        renderersFactory: RenderersFactory,
    ): ExoPlayer {
        check(!closed)
        val parser = AssSubtitleParserFactory(handler)
        val defaultExtractors = DefaultExtractorsFactory()
        val extractors = object : ExtractorsFactory {
            override fun createExtractors(): Array<Extractor> = replace(defaultExtractors.createExtractors())

            override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
                replace(defaultExtractors.createExtractors(uri, responseHeaders))

            private fun replace(extractors: Array<Extractor>): Array<Extractor> = extractors.map {
                if (it is MatroskaExtractor) AssMatroskaExtractor(parser, handler) else it
            }.toTypedArray()
        }
        val source = DefaultMediaSourceFactory(dataSourceFactory, extractors)
            .setSubtitleParserFactory(parser)
        val player = builder
            .setMediaSourceFactory(source)
            .setRenderersFactory(AssRenderersFactory(handler, renderersFactory))
            .build()
        handler.init(player)
        synchronized(sessions) { sessions[player] = this }
        return player
    }

    fun setSubtitleDelayMs(delayMs: Long) {
        if (closed) return
        handler.subtitleDelayUs = delayMs.coerceIn(0, 2_000) * 1_000
        handler.requestRender()
    }

    /** Scale the ASS font in libass itself, retaining relative sizes and authored line order. */
    fun setFontScale(scale: Float) {
        if (!closed) handler.setFontScale(scale.takeIf(Float::isFinite)?.coerceIn(0.5f, 2f) ?: 1f)
    }

    /** Call after ExoPlayer.release(): stop loaders/renderers before freeing their native tracks. */
    fun release(player: ExoPlayer) {
        if (closed) return
        closed = true
        synchronized(sessions) { sessions.remove(player) }
        _dialogueCues.value = emptyList()
        handler.dialogueUpdateCallback = null
        handler.release()
    }

    companion object {
        private val sessions = WeakHashMap<ExoPlayer, LibassSession>()

        fun forPlayer(player: ExoPlayer): LibassSession? = synchronized(sessions) { sessions[player] }

        /** Missing/unsupported native libraries retain the regular Media3 subtitle pipeline. */
        fun createIfAvailable(): LibassSession? = try {
            System.loadLibrary("asskt")
            LibassSession(
                AssHandler(
                    AssRenderType.OVERLAY_OPEN_GL,
                    AssHandlerConfig(glyphSize = 4_096, cacheSize = 32, maxRenderPixels = 1_920 * 1_080),
                ),
            )
        } catch (_: LinkageError) {
            Log.w("NovumSubtitles", "libass unavailable; using Media3 text subtitles")
            null
        } catch (_: SecurityException) {
            Log.w("NovumSubtitles", "libass loading denied; using Media3 text subtitles")
            null
        }

        fun isAssSelected(tracks: Tracks): Boolean = tracks.groups.any { group ->
            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any { index ->
                val format = group.getTrackFormat(index)
                group.isTrackSelected(index) &&
                    (format.sampleMimeType == MimeTypes.TEXT_SSA || format.codecs == MimeTypes.TEXT_SSA)
            }
        }
    }
}
