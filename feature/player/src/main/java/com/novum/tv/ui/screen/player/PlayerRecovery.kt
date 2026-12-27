package com.novum.tv.ui.screen.player

import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.player.FfmpegVideoSupport
import com.novum.tv.model.PlaybackPlan
import java.lang.ref.WeakReference

/** Local playback retries one transient network failure, then presents the error. */
internal enum class PlaybackRecoveryAction {
    RetryPlayback,
    ShowFailure,
}

/** Keep a working fallback through a line/URL refresh, without imposing it on other versions. */
internal class SoftwareVideoRecovery(private val supports: (Format) -> Boolean = FfmpegVideoSupport::supports) {
    private var fallback by mutableStateOf<PlaybackSource?>(null)

    // Keep the current engine during the temporary Loading/Error state between plans.
    fun prefersSoftware(plan: PlaybackPlan?): Boolean = fallback?.let {
        plan == null || it.matches(PlaybackSource(plan))
    } == true

    fun onPlanApplied(plan: PlaybackPlan) {
        // A later retry of the new version may pass through Loading with a null plan.
        if (fallback != null && !prefersSoftware(plan)) fallback = null
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun tryFallback(plan: PlaybackPlan, error: PlaybackException?, currentVideoFormat: Format?): Boolean {
        if (prefersSoftware(plan) || !isHardwareVideoDecoderFailure(error, currentVideoFormat)) return false
        val format = (error as? ExoPlaybackException)?.rendererFormat ?: currentVideoFormat ?: return false
        if (!supports(format)) return false
        fallback = PlaybackSource(plan)
        return true
    }
}

/** A missing renderer format can use the selected track only for the platform video renderer. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun isHardwareVideoDecoderFailure(error: PlaybackException?, currentVideoFormat: Format? = null): Boolean {
    val rendererError = error as? ExoPlaybackException ?: return false
    val format = rendererError.rendererFormat ?: currentVideoFormat ?: return false
    return rendererError.type == ExoPlaybackException.TYPE_RENDERER &&
        rendererError.rendererName == "MediaCodecVideoRenderer" &&
        MimeTypes.isVideo(format.sampleMimeType) && when (rendererError.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
            else -> false
        }
}

internal fun resolvePlaybackRecovery(
    networkError: NovumError? = null,
    networkRetryUsed: Boolean = false,
): PlaybackRecoveryAction {
    if (networkError != null) {
        val retryable = networkError is NovumError.Network ||
            networkError is NovumError.Server && networkError.code in setOf(500, 502, 503, 504)
        return if (retryable && !networkRetryUsed) PlaybackRecoveryAction.RetryPlayback
            else PlaybackRecoveryAction.ShowFailure
    }
    return PlaybackRecoveryAction.ShowFailure
}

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
    setMediaItem(com.novum.tv.core.player.buildMediaItem(plan, subtitlesEnabled), startPositionMs.coerceAtLeast(0L))
    prepare()
    playWhenReady = intendedPlayback
}

/** Preserve user intent across AudioSink/player replacements, including background-only pauses. */
internal class PlaybackContinuity(initialPlayWhenReady: Boolean = true) {
    var playWhenReady: Boolean = initialPlayWhenReady
        private set
    private var currentPlayer: Player? = null
    private var previousPosition: Pair<PlaybackPlan, Long>? = null
    private var requestedPlan: PlaybackPlan? = null
    private var volume: Float? = null

    private fun capture(previous: Player, positionMs: Long? = null) {
        previous.activePlaybackPlan()?.let {
            previousPosition = it to (positionMs ?: previous.mediaPositionMs())
            volume = previous.volume
        }
    }

    /** Capture before a native singleton is retired by its replacement's factory. */
    fun prepareReplacement(positionMs: Long? = null, beforeCapture: (Player) -> Unit = {}) {
        currentPlayer?.let { previous ->
            beforeCapture(previous)
            capture(previous, positionMs)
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

/** Screen-owned: survives Stage removal, and navigation/disposal can terminate a session only once. */
internal class PlaybackCheckpoints {
    var latest: PlaybackCheckpoint? = null
        private set
    private var stopped = false
    private var activePlayer: Player? = null
    private var failedItem: WeakReference<MediaItem>? = null
    private var seekingPlan: PlaybackPlan? = null
    private var seekPreview: State<Long?>? = null

    fun attach(player: Player) {
        activePlayer = player
    }

    /** Capture and unregister before release; disposal order must never require released getters. */
    fun detach(player: Player) {
        capture(player)
        if (activePlayer === player) activePlayer = null
    }

    fun captureActive(): PlaybackCheckpoint? = activePlayer?.let(::capture) ?: latest

    /** Only the outgoing plan may advance the position used to start a different version. */
    fun positionFor(plan: PlaybackPlan): Long? {
        val checkpoint = captureActive()?.takeIf { it.plan === plan } ?: return null
        return previewFor(plan) ?: checkpoint.positionMs
    }

    /** Read the same pending target as the OSD, including clamping, rejection and cancellation. */
    fun trackSeek(plan: PlaybackPlan, preview: State<Long?>) {
        seekingPlan = plan
        seekPreview = preview
    }

    private fun previewFor(plan: PlaybackPlan): Long? = if (plan === seekingPlan) seekPreview?.value else null

    fun save(checkpoint: PlaybackCheckpoint) {
        latest = checkpoint
    }

    /** Available immediately, before the failure reaches the next Compose frame. */
    fun failedPositionFor(player: Player): Long? {
        val item = failedItem?.get() ?: return null
        return latest?.positionMs?.takeIf { item === player.currentMediaItem }
    }

    /** The old clock can reset before a pending version choice or a line retry finishes. */
    fun holdFailedPosition(player: Player, positionMs: Long) {
        val item = player.currentMediaItem ?: return
        val plan = player.activePlaybackPlan() ?: return
        failedItem = WeakReference(item)
        save(PlaybackCheckpoint(plan, positionMs, player.mediaDurationMs()))
    }

    fun capture(player: Player): PlaybackCheckpoint? {
        // The replacement can have the same URL and plan but always has a new MediaItem.
        val item = player.currentMediaItem ?: return latest
        val plan = item.localConfiguration?.tag as? PlaybackPlan ?: return latest
        if (failedItem?.get() === item) {
            previewFor(plan)?.let { latest = latest?.copy(positionMs = it) }
            return latest
        }
        failedItem = null
        // Ordinary exits use the real clock. An unconfirmed preview near the end is not completion.
        save(PlaybackCheckpoint(plan, player.mediaPositionMs(), player.mediaDurationMs()))
        return latest
    }

    fun reportStopped(report: (Long) -> Unit) = reportTerminal(finished = false, report = report)

    fun reportFinished(report: (Long) -> Unit) = reportTerminal(finished = true, report = report)

    private fun reportTerminal(finished: Boolean, report: (Long) -> Unit) {
        val checkpoint = latest ?: return
        if (stopped) return
        stopped = true
        report(checkpoint.stopPosition(finished))
    }
}
