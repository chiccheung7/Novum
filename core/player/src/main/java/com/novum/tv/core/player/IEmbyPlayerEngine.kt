package com.novum.tv.core.player

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.novum.tv.data.settings.PlayerEngineType

/** A screen owns one engine, its native resources and its SurfaceView for exactly one lifetime. */
interface IEmbyPlayerEngine {
    val player: Player
    val type: PlayerEngineType
    val rendersSubtitles: Boolean
    val supportsSubtitleStyle: Boolean get() = true
    val supportsAudioDelay: Boolean get() = true
    val supportsPassthrough: Boolean get() = true
    val ownsVideoView: Boolean get() = false
    fun createVideoView(context: Context): android.view.View? = null
    fun updateVideoView(aspect: String, frameRate: Float) = Unit
    fun detachVideoView() = Unit
    /** Cached/scalar diagnostics; unavailable measurements stay null. */
    fun runtimeStats(): EngineRuntimeStats = EngineRuntimeStats.EMPTY
    fun setAudioDelayMs(delayMs: Long) = Unit
    fun setSubtitleDelayMs(delayMs: Long) = Unit
    fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) = Unit
    fun release()
}

data class PlayerEngineOptions(
    val passthrough: Boolean = true,
    val subtitlesEnabled: Boolean = true,
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerEngineFactory {
    fun create(
        type: PlayerEngineType,
        context: Context,
        dataSourceFactory: DataSource.Factory,
        options: PlayerEngineOptions = PlayerEngineOptions(),
        createMedia3: () -> ExoPlayer,
    ): IEmbyPlayerEngine = when (type) {
        PlayerEngineType.Media3 -> Media3PlayerEngine(createMedia3())
        PlayerEngineType.MdkExperimental -> NativePlayerEngine(
            type, context, dataSourceFactory, options,
        ) { FvpBackend(context, options) }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class Media3PlayerEngine(override val player: ExoPlayer) : IEmbyPlayerEngine {
    override val type = PlayerEngineType.Media3
    override val rendersSubtitles = false
    private var released = false
    private val diagnostics = Media3RuntimeStats(player)
    override fun runtimeStats(): EngineRuntimeStats = if (released) EngineRuntimeStats.EMPTY else diagnostics.snapshot()
    override fun setSubtitleDelayMs(delayMs: Long) {
        LibassSession.forPlayer(player)?.setSubtitleDelayMs(delayMs)
    }
    override fun release() {
        if (released) return
        released = true
        diagnostics.release()
        val subtitles = LibassSession.forPlayer(player)
        try { player.release() } finally { subtitles?.release(player) }
    }
}
