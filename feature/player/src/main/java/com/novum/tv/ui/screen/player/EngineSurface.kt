package com.novum.tv.ui.screen.player

import android.graphics.PixelFormat
import android.os.Build
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.novum.tv.core.player.IEmbyPlayerEngine

internal fun matchingFrameRate(enabled: Boolean, frameRate: Float?, playbackSpeed: Float = 1f): Float {
    val source = frameRate?.takeIf { enabled && it.isFinite() && it in 1f..240f } ?: return 0f
    if (!playbackSpeed.isFinite() || playbackSpeed <= 0f) return 0f
    return (source * playbackSpeed).takeIf { it.isFinite() && it in 1f..240f } ?: 0f
}

/** Video always stays on a hardware SurfaceView, including when changing engines. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun EngineVideoSurface(
    player: Player,
    frameRateMatching: Boolean,
    frameRate: Float?,
    playbackSpeed: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val rate = matchingFrameRate(frameRateMatching, frameRate, playbackSpeed)
    // An unknown server frame rate keeps Media3's decoder-based estimation available.
    // Disabling matching always takes ownership so its previous hint is cleared.
    val ownsHint = !frameRateMatching || rate > 0f
    key(player) {
        AndroidView(
            factory = { context ->
                configureFrameRateOwner(player, ownsHint)
                SurfaceView(context).apply {
                    isFocusable = false
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) { (tag as? Float)?.let { matchRate(holder.surface, it) } }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            (tag as? Float)?.let { matchRate(holder.surface, it) }
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                    })
                    player.setVideoSurfaceView(this)
                }
            },
            update = { view ->
                if (!ownsHint && view.tag is Float) matchRate(view.holder.surface, 0f)
                view.tag = rate.takeIf { ownsHint }
                configureFrameRateOwner(player, ownsHint)
                if (ownsHint) matchRate(view.holder.surface, rate)
            },
            onRelease = { view ->
                matchRate(view.holder.surface, 0f)
                player.clearVideoSurfaceView(view)
            },
            modifier = modifier,
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun configureFrameRateOwner(player: Player, manual: Boolean) {
    // Media3 documents that applications making their own setFrameRate calls must disable
    // its seamless-only helper; otherwise it overwrites the manual hint on play/pause/seek.
    val exo = player as? ExoPlayer ?: return
    val strategy = if (manual) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
    if (exo.videoChangeFrameRateStrategy != strategy) exo.setVideoChangeFrameRateStrategy(strategy)
}

private fun matchRate(surface: Surface?, rate: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface?.isValid == true) {
        val compatibility = if (rate == 0f) Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
            else Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Matching is an explicit user setting; allow TV modes that need a brief black screen.
                surface.setFrameRate(rate, compatibility, Surface.CHANGE_FRAME_RATE_ALWAYS)
            } else {
                // API 30 only exposes seamless Surface hints. The window mode request also
                // covers non-seamless changes on televisions that publish those modes.
                surface.setFrameRate(rate, compatibility)
            }
        }
    }
}

/** LibVLC renders bitmap/ASS subtitles on its own transparent hardware layer. */
@Composable
internal fun NativeSubtitleSurface(engine: IEmbyPlayerEngine, modifier: Modifier = Modifier) {
    key(engine) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    isFocusable = false
                    setZOrderMediaOverlay(true)
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    val view = this
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) { engine.setSubtitleSurfaceView(view) }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            engine.setSubtitleSurfaceView(view)
                        }
                        // AWindow handles destruction. Keep the view identity so its next
                        // created callback can reattach both outputs together.
                        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                    })
                }
            },
            onRelease = { view -> engine.clearSubtitleSurfaceView(view) },
            modifier = modifier,
        )
    }
}
