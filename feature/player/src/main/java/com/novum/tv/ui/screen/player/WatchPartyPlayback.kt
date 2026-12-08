package com.novum.tv.ui.screen.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novum.tv.data.repository.uhd.UhdWatchPartyRepository
import com.novum.tv.core.error.NovumError
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.model.PlaybackPlan
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class PartyCorrection(val positionMs: Long?, val playing: Boolean, val rate: Float)

internal fun partyCorrection(room: WatchPartyRoom, nowServerMs: Long, localMs: Long): PartyCorrection {
    val target = room.positionAt(nowServerMs)
    return PartyCorrection(
        positionMs = target.takeIf { abs(localMs - target) > 1_500L },
        playing = room.phase == "playing",
        rate = room.rate,
    )
}

/** Only a successfully queued status suppresses retries, and every media epoch starts fresh. */
internal class WatchPartyStatusPublisher {
    private var lastSent: Triple<String, Long, String>? = null

    fun reset() { lastSent = null }

    fun publish(room: WatchPartyRoom, status: String, send: (String) -> Boolean) {
        val key = Triple(room.id, room.epoch, status)
        if (key != lastSent && send(status)) lastSent = key
    }
}

/** A failed version read releases the in-flight guard and retries with a bounded backoff. */
internal class WatchPartyVersionRetry {
    private var target: Triple<String, Long, String>? = null
    private var attempts = 0
    private var retryAtMs = 0L

    fun reset() { target = null; attempts = 0; retryAtMs = 0L }

    fun shouldRequest(room: WatchPartyRoom, switching: Boolean, error: NovumError?, nowMs: Long): Boolean {
        val next = Triple(room.id, room.epoch, room.media.assetId)
        if (target != next) { reset(); target = next }
        if (switching || (attempts > 0 && error != null && !error.isRetryable) || nowMs < retryAtMs) return false
        retryAtMs = nowMs + (2_000L shl attempts.coerceAtMost(3)).coerceAtMost(10_000L)
        attempts++
        return true
    }
}

/** All player calls stay on the UI dispatcher. The socket only publishes immutable room state. */
@Composable
internal fun WatchPartyPlayback(
    repository: UhdWatchPartyRepository,
    player: Player,
    itemId: String,
    plan: PlaybackPlan?,
    versionSwitching: Boolean = false,
    versionSwitchError: NovumError? = null,
    onOpenMedia: (String, String) -> Unit,
    onChangeVersion: (String) -> Unit,
) {
    val activePlan by rememberUpdatedState(plan)
    val open by rememberUpdatedState(onOpenMedia)
    val version by rememberUpdatedState(onChangeVersion)
    val switching by rememberUpdatedState(versionSwitching)
    val switchError by rememberUpdatedState(versionSwitchError)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(repository, player, itemId, lifecycle) {
        var navigatedMedia: Pair<String, String>? = null
        var loadedEpoch: Pair<String, Long>? = null
        var alignedRevision = -1L
        val statuses = WatchPartyStatusPublisher()
        val versionRetry = WatchPartyVersionRetry()
        var lastHostReport = 0L
        while (isActive) {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                statuses.reset()
                player.pause()
                delay(400L)
                continue
            }
            val state = repository.state.value
            val room = state.room
            if (room != null) {
                if (!state.connected) {
                    statuses.reset()
                    versionRetry.reset()
                    player.pause()
                } else {
                    val target = room.media.encodedItemId to room.media.assetId
                    when {
                        itemId != target.first -> {
                            player.pause()
                            if (navigatedMedia != target) { navigatedMedia = target; open(target.first, target.second) }
                        }
                        activePlan != null && activePlan?.mediaSourceId != target.second -> {
                            player.pause()
                            if (versionRetry.shouldRequest(room, switching, switchError, android.os.SystemClock.elapsedRealtime())) {
                                version(target.second)
                            }
                        }
                        activePlan?.mediaSourceId == target.second && player.activePlaybackPlan()?.mediaSourceId == target.second -> {
                            versionRetry.reset()
                            val now = System.currentTimeMillis()
                            val epoch = room.id to room.epoch
                            if (!state.isHost) {
                                val correction = partyCorrection(room, now + state.serverOffsetMs, player.mediaPositionMs())
                                correction.positionMs?.let(player::seekToMediaPosition)
                                player.setPlaybackSpeed(correction.rate)
                                player.playWhenReady = correction.playing
                            } else if (room.phase == "aligning" || room.phase == "waiting") {
                                player.pause()
                                if (alignedRevision != room.revision) {
                                    if (repository.playback("paused", player.mediaPositionMs(), player.playbackParameters.speed, false)) {
                                        alignedRevision = room.revision
                                    }
                                }
                            } else {
                                // A switch ack advances epoch before local playback is prepared.
                                if ((loadedEpoch != null && loadedEpoch != epoch) ||
                                    (loadedEpoch == null && room.phase != "preparing")) {
                                    player.seekToMediaPosition(room.positionMs)
                                    player.setPlaybackSpeed(room.rate)
                                    player.playWhenReady = room.intent
                                }
                                if (now - lastHostReport >= 1_000L) {
                                    val phase = when {
                                        player.playerError != null -> "paused"
                                        player.playbackState == Player.STATE_ENDED -> "ended"
                                        player.playbackState == Player.STATE_IDLE -> "loading"
                                        player.playbackState == Player.STATE_BUFFERING -> if (player.playWhenReady) "buffering" else "loading"
                                        player.playWhenReady -> "playing"
                                        else -> "paused"
                                    }
                                    repository.playback(phase, player.mediaPositionMs(), player.playbackParameters.speed, player.playWhenReady)
                                    lastHostReport = now
                                }
                            }
                            loadedEpoch = epoch
                            val status = when {
                                player.playerError != null -> "error"
                                player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED -> "ready"
                                player.playbackState == Player.STATE_BUFFERING -> "buffering"
                                else -> "loading"
                            }
                            if (!state.isHost) statuses.publish(room, status, repository::status)
                            else statuses.reset()
                        }
                        else -> player.pause()
                    }
                }
            } else { statuses.reset(); versionRetry.reset() }
            delay(400L)
        }
    }
    DisposableEffect(repository, player, lifecycle) {
        fun pauseHost() {
            try {
                val current = repository.state.value
                val room = current.room
                // The old screen is disposed after a switch ack. Its old position must
                // never be published against the new asset's revision.
                if (current.isHost && room?.media?.encodedItemId == itemId &&
                    room.media.assetId == activePlan?.mediaSourceId) {
                    player.pause()
                    repository.pauseWhenLeaving(player.mediaPositionMs(), player.playbackParameters.speed)
                }
            } catch (_: Throwable) {
                // A player retiring concurrently must not prevent lifecycle observer disposal.
            }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) pauseHost() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            // Keep membership while leaving the player, and publish a real stopped timeline.
            pauseHost()
        }
    }
}
