package com.novum.tv.ui.screen.player

import androidx.compose.runtime.withFrameNanos
import androidx.media3.common.Player

/** The overlay follows every display frame, including refresh rates that do not divide 60Hz. */
internal suspend fun trackDanmuPlaybackPosition(player: Player, onPosition: (Long) -> Unit) {
    val clock = DanmuPlaybackClock()
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                clock.reset()
            }
        }
    }
    player.addListener(listener)
    try {
        while (true) {
            withFrameNanos { frameNanos ->
                onPosition(clock.positionMs(frameNanos, player.mediaPositionMs(),
                    player.isPlaying, player.playbackParameters.speed))
            }
        }
    } finally {
        player.removeListener(listener)
    }
}
