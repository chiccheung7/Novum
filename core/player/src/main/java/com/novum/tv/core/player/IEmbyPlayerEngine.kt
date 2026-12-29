package com.novum.tv.core.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** A screen owns the Media3 player session and its resources for one playback lifetime. */
interface IEmbyPlayerEngine {
    val player: Player
    /** Cached/scalar diagnostics; unavailable measurements stay null. */
    fun runtimeStats(): EngineRuntimeStats = EngineRuntimeStats.EMPTY
    fun release()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerEngineFactory {
    fun create(
        mediaHttp: PlaybackHttpClient? = null,
        createMedia3: () -> ExoPlayer,
    ): IEmbyPlayerEngine = try {
        Media3PlayerEngine(createMedia3(), mediaHttp)
    } catch (error: Throwable) {
        mediaHttp?.close()
        throw error
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class Media3PlayerEngine(
    override val player: ExoPlayer,
    private val mediaHttp: PlaybackHttpClient?,
) : IEmbyPlayerEngine {
    private var released = false
    private val diagnostics = Media3RuntimeStats(player)
    override fun runtimeStats(): EngineRuntimeStats = if (released) EngineRuntimeStats.EMPTY else diagnostics.snapshot()
    override fun release() {
        if (released) return
        released = true
        mediaHttp?.cancelRequests()
        try {
            diagnostics.release()
            val subtitles = LibassSession.forPlayer(player)
            try { player.release() } finally { subtitles?.release(player) }
        } finally {
            mediaHttp?.close()
        }
    }
}
