package com.novum.tv.ui.screen.player

import androidx.compose.runtime.withFrameNanos
import androidx.media3.common.Player
import kotlinx.coroutines.channels.Channel

/** The overlay follows every display frame, including refresh rates that do not divide 60Hz. */
internal suspend fun trackDanmuPlaybackPosition(player: Player, onPosition: (Long) -> Unit) {
    val clock = DanmuPlaybackClock()
    // Leave Vsync idle while paused, buffering or suppressed. An event between checking
    // isPlaying and suspending must still wake the clock, including a seek while paused.
    val wakeUp = Channel<Unit>(Channel.CONFLATED)
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val reset = events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)
            if (reset) clock.reset()
            if (reset || events.contains(Player.EVENT_IS_PLAYING_CHANGED)) wakeUp.trySend(Unit)
        }
    }
    player.addListener(listener)
    try {
        while (true) {
            val playing = withFrameNanos { frameNanos ->
                val running = player.isPlaying
                if (!running) wakeUp.tryReceive()
                onPosition(clock.positionMs(frameNanos, player.mediaPositionMs(), running, player.playbackParameters.speed))
                running
            }
            if (!playing) wakeUp.receive()
        }
    } finally {
        player.removeListener(listener)
        wakeUp.close()
    }
}
