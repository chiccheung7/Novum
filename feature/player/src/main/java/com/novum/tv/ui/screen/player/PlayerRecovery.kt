package com.novum.tv.ui.screen.player

import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.core.player.NativeBackendUnavailableException
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan

/** 每次失败只沿恢复链向前走，已经失败的转码不能再次请求同一种转码。 */
internal enum class PlaybackRecoveryAction {
    RetryPlayback,
    RequestLocalDirect,
    UseFallback,
    RequestTranscode,
    ShowFailure,
    ShowBackendUnavailable,
}

/** Software video cannot repair audio, network, extractor or DRM failures. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun isHardwareVideoDecoderFailure(error: PlaybackException?): Boolean {
    val rendererError = error as? androidx.media3.exoplayer.ExoPlaybackException ?: return false
    return rendererError.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER &&
        rendererError.rendererName != "NovumFfmpegVideoRenderer" &&
        androidx.media3.common.MimeTypes.isVideo(rendererError.rendererFormat?.sampleMimeType) &&
        rendererError.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
}
internal fun resolvePlaybackRecovery(
    plan: PlaybackPlan,
    fallbackUsed: Boolean,
    transcodeRequested: Boolean,
    networkError: NovumError? = null,
    networkRetryUsed: Boolean = false,
    nativeBackendUnavailable: Boolean = false,
): PlaybackRecoveryAction {
    // A missing or unresponsive Flutter host cannot be repaired by replacing the stream
    // or asking the server to encode it. Keep their recovery budgets for those errors.
    if (nativeBackendUnavailable) return PlaybackRecoveryAction.ShowBackendUnavailable
    val currentMethod = if (fallbackUsed) plan.fallbackMethod ?: PlayMethod.Transcode else plan.method
    if (networkError !is NovumError.Unauthorized && currentMethod == PlayMethod.Transcode &&
        !plan.transcodeFallback && (networkError == null || networkError is NovumError.Server)
    ) return PlaybackRecoveryAction.RequestLocalDirect
    // A gateway outage says nothing about decoder support. Refresh the same
    // playback once, then stop rather than falling into a transcode loop.
    if (networkError != null) {
        val retryable = networkError is NovumError.Network ||
            networkError is NovumError.Server && networkError.code in setOf(500, 502, 503, 504)
        return if (retryable && !networkRetryUsed) PlaybackRecoveryAction.RetryPlayback
            else PlaybackRecoveryAction.ShowFailure
    }
    val localOnly = plan.effectivePlaybackMode == com.novum.tv.data.settings.PlaybackMode.LocalDirect
    if (plan.fallbackUrl != null && !fallbackUsed && (!localOnly || plan.fallbackMethod != PlayMethod.Transcode)) {
        return PlaybackRecoveryAction.UseFallback
    }
    return if (!localOnly && currentMethod != PlayMethod.Transcode && !transcodeRequested) {
        PlaybackRecoveryAction.RequestTranscode
    } else {
        PlaybackRecoveryAction.ShowFailure
    }
}

/** Typed native availability errors stay distinct from codec support and transport errors. */
internal fun playbackNativeBackendUnavailable(error: PlaybackException): NativeBackendUnavailableException? =
    generateSequence<Throwable>(error) { it.cause }.take(16)
        .filterIsInstance<NativeBackendUnavailableException>().firstOrNull()

/** Keep actual HTTP statuses separate from local decoder/unsupported-stream failures. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackNetworkError(error: PlaybackException): NovumError? {
    val causes = generateSequence<Throwable>(error) { it.cause }.take(16).toList()
    causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let {
        return if (it.responseCode == 401 || it.responseCode == 403) NovumError.Unauthorized()
            else NovumError.Server(it.responseCode)
    }
    return if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        causes.any { it is HttpDataSource.HttpDataSourceException }
    ) NovumError.Network(error) else null
}

/** Replacing an item must not turn a user-paused playback back on. */
internal fun Player.preparePlayback(
    plan: PlaybackPlan,
    subtitlesEnabled: Boolean,
    startPositionMs: Long = plan.startPositionMs,
) {
    val intendedPlayback = playWhenReady
    setMediaItem(buildMediaItem(plan, subtitlesEnabled), localPlaybackPosition(plan, startPositionMs))
    prepare()
    playWhenReady = intendedPlayback
}

/** Preserve user intent across AudioSink/player replacements, including background-only pauses. */
internal class PlaybackContinuity {
    var playWhenReady: Boolean = true
        private set
    private var currentPlayer: Player? = null
    private var previousPosition: Pair<PlaybackPlan, Long>? = null
    private var requestedPlan: PlaybackPlan? = null
    private var volume: Float? = null

    private fun capture(previous: Player) {
        previous.activePlaybackPlan()?.let {
            previousPosition = it to previous.mediaPositionMs()
            volume = previous.volume
        }
    }

    /** Capture before a native singleton is retired by its replacement's factory. */
    fun prepareReplacement(beforeCapture: (Player) -> Unit = {}) {
        currentPlayer?.let { previous ->
            beforeCapture(previous)
            capture(previous)
        }
        currentPlayer = null
    }

    /** A local engine replacement inherits the active fallback stream as well as its clock. */
    fun playbackPlan(request: PlaybackPlan): PlaybackPlan {
        val inherited = previousPosition?.first?.takeIf { requestedPlan === request }
        requestedPlan = request
        return inherited ?: request
    }

    fun onPlaybackIntent(player: Player, value: Boolean) {
        if (currentPlayer === player) playWhenReady = value
    }

    fun replace(player: Player) {
        currentPlayer?.let(::capture)
        currentPlayer = player
        player.playWhenReady = playWhenReady
        volume?.let { player.volume = it }
    }

    fun detach(player: Player) {
        if (currentPlayer !== player) return
        capture(player)
        currentPlayer = null
    }

    fun startPosition(plan: PlaybackPlan): Long {
        val previous = previousPosition
        previousPosition = null
        // A newly requested plan owns its seek target. Only rebuilding the same plan inherits time.
        return previous?.takeIf { it.first === plan }?.second ?: plan.startPositionMs
    }
}

/** An error screen must not leave an old buffered stream running behind it. */
internal fun Player.stopFailedPlayback() {
    stop()
    clearMediaItems()
}

/** Keep an absolute timeline before clearing/releasing the media item and its stream offset. */
internal data class PlaybackCheckpoint(
    val plan: PlaybackPlan,
    val positionMs: Long,
    val durationMs: Long,
) {
    fun stopPosition(finished: Boolean): Long = when {
        finished && durationMs > 0 -> durationMs
        durationMs > 0 && positionMs >= durationMs - durationMs / 20 -> durationMs
        else -> positionMs
    }
}

/** Screen-owned: survives Stage removal, and navigation/disposal can finish a session only once. */
internal class PlaybackCheckpoints {
    var latest: PlaybackCheckpoint? = null
        private set
    private var stopped = false
    private var activePlayer: Player? = null

    fun attach(player: Player) {
        activePlayer = player
    }

    /** Capture and unregister before release; disposal order must never require released getters. */
    fun detach(player: Player) {
        capture(player)
        if (activePlayer === player) activePlayer = null
    }

    fun captureActive(): PlaybackCheckpoint? = activePlayer?.let(::capture) ?: latest

    fun save(checkpoint: PlaybackCheckpoint) {
        latest = checkpoint
    }

    fun capture(player: Player): PlaybackCheckpoint? {
        player.activePlaybackPlan()?.let { plan ->
            save(PlaybackCheckpoint(plan, player.mediaPositionMs(), player.mediaDurationMs()))
        }
        return latest
    }

    fun reportStopped(finished: Boolean = false, report: (Long) -> Unit) {
        val checkpoint = latest ?: return
        if (stopped) return
        stopped = true
        report(checkpoint.stopPosition(finished))
    }
}
