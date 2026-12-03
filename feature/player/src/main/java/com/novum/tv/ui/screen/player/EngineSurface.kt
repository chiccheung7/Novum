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
import androidx.media3.common.Player
import com.novum.tv.core.player.IEmbyPlayerEngine

internal fun matchingFrameRate(enabled: Boolean, frameRate: Float?): Float =
    frameRate?.takeIf { enabled && it.isFinite() && it in 1f..240f } ?: 0f

/** Video always stays on a hardware SurfaceView, including when changing engines. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun EngineVideoSurface(
    player: Player,
    frameRateMatching: Boolean,
    frameRate: Float?,
    modifier: Modifier = Modifier,
) {
    val rate = matchingFrameRate(frameRateMatching, frameRate)
    key(player) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    isFocusable = false
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = matchRate(holder.surface, tag as? Float ?: 0f)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                            matchRate(holder.surface, tag as? Float ?: 0f)
                        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                    })
                    player.setVideoSurfaceView(this)
                }
            },
            update = { view ->
                view.tag = rate
                matchRate(view.holder.surface, rate)
            },
            onRelease = { view ->
                matchRate(view.holder.surface, 0f)
                player.clearVideoSurfaceView(view)
            },
            modifier = modifier,
        )
    }
}

private fun matchRate(surface: Surface?, rate: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface?.isValid == true) {
        // The platform may decline non-seamless changes. Do not force a disruptive mode switch.
        runCatching { surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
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
