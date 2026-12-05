package com.novum.tv.core.player

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.MpvVideoOutput
import com.novum.tv.data.settings.PlayerEngineType

/** A screen owns one engine, its native resources and its SurfaceView for exactly one lifetime. */
interface IEmbyPlayerEngine {
    val player: Player
    val type: PlayerEngineType
    val rendersSubtitles: Boolean
    val supportsSubtitleStyle: Boolean get() = true
    val usesDirectRendering: Boolean get() = false
    fun setDirectRenderingTargets(targets: DirectRenderingTargets) = Unit
    /** Callback runs after actual native detach, possibly on the native worker. */
    fun retireDirectRenderingTargets(generation: Long, onRetired: () -> Unit) = onRetired()
    fun setDirectVideoScaleMode(mode: DirectVideoScaleMode) = Unit
    fun directRenderingSnapshot(): DirectRenderingSnapshot? = null
    /** Cached/scalar diagnostics; unavailable measurements stay null. */
    fun runtimeStats(): EngineRuntimeStats = EngineRuntimeStats.EMPTY
    fun setAudioDelayMs(delayMs: Long) = Unit
    fun setSubtitleDelayMs(delayMs: Long) = Unit
    fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) = Unit
    /** Apply scaling preferences without replacing the media/decoder or Surface. */
    fun setHighQuality(enabled: Boolean) = Unit
    fun release()
}

data class PlayerEngineOptions(
    val passthrough: Boolean = true,
    val subtitlesEnabled: Boolean = true,
    val highQuality: Boolean = false,
    val mpvDecodeMode: MpvDecodeMode = MpvDecodeMode.Auto,
    val mpvVideoOutput: MpvVideoOutput = MpvVideoOutput.Gpu,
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
        PlayerEngineType.Mpv -> NativePlayerEngine(
            type, context.applicationContext, dataSourceFactory, options,
        ) { MpvBackend(context.applicationContext, options) }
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
