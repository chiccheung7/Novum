package com.novum.tv.ui.screen.player

import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Media3 video stays on a hardware SurfaceView; the TV owns its display mode. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun EngineVideoSurface(
    player: Player,
    modifier: Modifier = Modifier,
) {
    key(player) {
        AndroidView(
            factory = { context ->
                disableFrameRateRequests(player)
                SurfaceView(context).apply {
                    isFocusable = false
                    player.setVideoSurfaceView(this)
                }
            },
            onRelease = { view ->
                player.clearVideoSurfaceView(view)
            },
            modifier = modifier,
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun disableFrameRateRequests(player: Player) {
    // Media3's default helper also submits Surface frame-rate hints. Keep it off
    // even when a decoder discovers a rate absent from the server metadata.
    val exo = player as? ExoPlayer ?: return
    val strategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
    if (exo.videoChangeFrameRateStrategy != strategy) exo.setVideoChangeFrameRateStrategy(strategy)
}
