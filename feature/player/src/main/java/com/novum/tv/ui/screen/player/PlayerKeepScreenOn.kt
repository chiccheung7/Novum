package com.novum.tv.ui.screen.player

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.util.WeakHashMap

/**
 * SurfaceView/Direct rendering do not inherit PlayerView's screen-on handling.
 * Keep the shared host awake only while this page can actually continue playback,
 * including rebuffering; pausing, losing focus or leaving the foreground releases it.
 * The host's pre-existing flag belongs to its caller and must survive this lease.
 */
internal fun observePlayerKeepScreenOn(
    player: Player,
    lifecycle: Lifecycle,
    view: View,
): () -> Unit {
    // Navigation transitions can compose both episode pages against the same host.
    // Share the original value, rather than inheriting another page's temporary true.
    val requests = screenOnRequests.getOrPut(view) { ScreenOnRequests(view.keepScreenOn) }
    val request = Any()
    requests.active[request] = false
    var observing = true

    fun update() {
        if (!observing) return
        val playingOrBuffering = player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            player.playerError == null
        requests.active[request] = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && playingOrBuffering
        view.keepScreenOn = requests.original || requests.active.values.any { it }
    }

    val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()
        override fun onPlaybackStateChanged(playbackState: Int) = update()
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = update()
        override fun onIsPlayingChanged(isPlaying: Boolean) = update()
        override fun onPlayerErrorChanged(error: PlaybackException?) = update()
    }
    val observer = LifecycleEventObserver { _, _ -> update() }
    player.addListener(listener)
    lifecycle.addObserver(observer)
    update()
    return {
        if (observing) {
            observing = false
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            requests.active.remove(request)
            view.keepScreenOn = requests.original || requests.active.values.any { it }
            if (requests.active.isEmpty()) screenOnRequests.remove(view)
        }
    }
}

// Player listeners and lifecycle events run on the playback page's main thread.
// Values never retain the weak View key; abandoned hosts cannot leak an Activity.
private val screenOnRequests = WeakHashMap<View, ScreenOnRequests>()
private class ScreenOnRequests(val original: Boolean) {
    val active = mutableMapOf<Any, Boolean>()
}
