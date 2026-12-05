package com.novum.tv.core.player

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.data.settings.MpvVideoOutput
import com.novum.tv.model.PlaybackPlan
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal data class NativeTrack(
    val id: String,
    val type: Int,
    val label: String?,
    val language: String?,
    val mimeType: String,
    val channels: Int = Format.NO_VALUE,
    val selected: Boolean = false,
)

internal data class NativeSnapshot(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedPositionMs: Long = 0,
    val state: Int = Player.STATE_IDLE,
    val videoSize: VideoSize = VideoSize.UNKNOWN,
    val tracks: List<NativeTrack> = emptyList(),
    val failure: PlaybackException? = null,
    val runtimeStats: EngineRuntimeStats = EngineRuntimeStats.EMPTY,
    val directRendering: DirectRenderingSnapshot? = null,
)

internal interface NativeBackend {
    var changed: () -> Unit
    fun load(item: MediaItem, route: (android.net.Uri) -> android.net.Uri, positionMs: Long, play: Boolean)
    fun play(value: Boolean)
    fun seek(positionMs: Long)
    fun setSpeed(speed: Float)
    fun setVolume(volume: Float)
    fun setVideoSurface(surface: Surface?)
    fun setSurfaceSize(width: Int, height: Int) = Unit
    fun setDirectRenderingTargets(targets: DirectRenderingTargets) = Unit
    fun retireDirectRenderingTargets(generation: Long, onRetired: () -> Unit) = onRetired()
    fun setDirectVideoScaleMode(mode: DirectVideoScaleMode) = Unit
    fun selectTrack(type: Int, id: String?)
    fun setAudioDelayMs(delayMs: Long)
    fun setSubtitleDelayMs(delayMs: Long)
    fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) = Unit
    fun setHighQuality(enabled: Boolean) = Unit
    fun snapshot(): NativeSnapshot
    fun stop()
    fun release()
}

/** Adapts real native engines to the existing Media3 controls, track UI and absolute timeline. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NativePlayerEngine(
    override val type: PlayerEngineType,
    context: Context,
    dataSourceFactory: DataSource.Factory,
    options: PlayerEngineOptions,
    private val backendFactory: () -> NativeBackend,
) : SimpleBasePlayer(Looper.getMainLooper()), IEmbyPlayerEngine {
    override val player: Player get() = this
    override val rendersSubtitles = true
    override val supportsSubtitleStyle: Boolean get() = type == PlayerEngineType.Mpv
    override val usesDirectRendering = type == PlayerEngineType.Mpv && options.mpvVideoOutput == MpvVideoOutput.DirectExperimental
    private var directTargets: DirectRenderingTargets? = null
    private var directScaleMode = DirectVideoScaleMode.Fit
    private var retiredDirectGeneration = Long.MIN_VALUE
    override fun directRenderingSnapshot(): DirectRenderingSnapshot? =
        if (usesDirectRendering) nativeState.directRendering else null
    override fun setDirectRenderingTargets(targets: DirectRenderingTargets) {
        if (closed || !usesDirectRendering || targets.generation <= retiredDirectGeneration ||
            targets.generation < (directTargets?.generation ?: Long.MIN_VALUE)) return
        directTargets = targets
        backend?.setDirectRenderingTargets(targets)
    }
    override fun retireDirectRenderingTargets(generation: Long, onRetired: () -> Unit) {
        retiredDirectGeneration = maxOf(retiredDirectGeneration, generation)
        if (directTargets?.generation == generation) directTargets = null
        val native = backend
        if (native == null) onRetired() else native.retireDirectRenderingTargets(generation, onRetired)
    }
    override fun setDirectVideoScaleMode(mode: DirectVideoScaleMode) {
        if (closed || !usesDirectRendering || directScaleMode == mode) return
        directScaleMode = mode
        backend?.setDirectVideoScaleMode(mode)
    }
    override fun runtimeStats(): EngineRuntimeStats =
        if (closed || !prepared || transportFailure != null || nativeState.failure != null) EngineRuntimeStats.EMPTY else nativeState.runtimeStats
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private var mediaItem: MediaItem? = null
    private var desiredPlaying = true
    private var focusSuppressed = false
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        handler.post {
            if (!closed) {
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> { hasAudioFocus = true; focusSuppressed = false; if (prepared && desiredPlaying) backend?.play(true) }
                    AudioManager.AUDIOFOCUS_LOSS -> { hasAudioFocus = false; focusSuppressed = false; desiredPlaying = false; backend?.play(false) }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        hasAudioFocus = false; focusSuppressed = true; backend?.play(false)
                    }
                }
                invalidateState()
            }
        }
    }
    private var prepared = false
    private var startPosition = 0L
    private var speed = PlaybackParameters.DEFAULT
    private var selection = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !options.subtitlesEnabled).build()
    private var nativeState = NativeSnapshot()
    private var sampledAt = SystemClock.elapsedRealtime()
    private var transportFailure: PlaybackException? = null
    private var holder: SurfaceHolder? = null
    private var videoOutput: Any? = null
    private val transportFactory = dataSourceFactory
    private var backend: NativeBackend? = null
    private var audioDelayMs = 0L
    private var subtitleDelayMs = 0L
    private var subtitleStyle = Triple(2, 1, 0)
    private var highQuality = options.highQuality
    private var proxy: NativeMediaProxy? = null
    internal fun transportSnapshot(): NativeMediaProxy.Snapshot? = proxy?.snapshot()
    private var attempt = 0L
    private fun newProxy(): NativeMediaProxy {
        val generation = attempt
        return NativeMediaProxy(transportFactory) { error ->
            handler.post {
                if (!closed && generation == attempt) {
                    transportFailure = PlaybackException("Protected native media request failed", error, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                    invalidateState()
                }
            }
        }
    }
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            backend?.setVideoSurface(holder.surface)
            backend?.setSurfaceSize(holder.surfaceFrame.width(), holder.surfaceFrame.height())
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            backend?.setVideoSurface(holder.surface); backend?.setSurfaceSize(width, height)
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) { backend?.setVideoSurface(null) }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            refresh()
            handler.postDelayed(this, 500)
        }
    }
    private val eventRefreshQueued = AtomicBoolean(false)
    private val eventRefresh = Runnable {
        eventRefreshQueued.set(false)
        if (!closed) refresh()
    }

    init {
        handler.post(tick)
    }

    private fun refresh() {
        if (!prepared) return
        val previousTracks = nativeState.tracks
        nativeState = backend?.snapshot() ?: nativeState
        sampledAt = SystemClock.elapsedRealtime()
        if (previousTracks != nativeState.tracks && nativeState.tracks.isNotEmpty()) applySelection()
        invalidateState()
    }

    override fun getState(): State {
        val item = mediaItem
        val failure = transportFailure ?: nativeState.failure
        val playbackState = when {
            item == null || !prepared || failure != null -> Player.STATE_IDLE
            nativeState.state == Player.STATE_IDLE -> Player.STATE_BUFFERING
            else -> nativeState.state
        }
        val duration = nativeState.durationMs.takeIf { it > 0 }
            ?: (item?.localConfiguration?.tag as? PlaybackPlan)?.let { plan -> plan.durationMs?.let { (it - plan.streamStartPositionMs).coerceAtLeast(0) } }
            ?: 0L
        val groups = nativeState.tracks.map { track ->
            val format = Format.Builder().setId(track.id).setLabel(track.label).setLanguage(track.language)
                .setSampleMimeType(track.mimeType).setChannelCount(track.channels).build()
            Tracks.Group(TrackGroup(track.id, format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(track.selected))
        }
        val playlist = item?.let {
            listOf(MediaItemData.Builder(it).setMediaItem(it).setIsSeekable(true)
                .setDurationUs(if (duration > 0) duration * 1_000 else C.TIME_UNSET)
                .setTracks(Tracks(groups)).build())
        }.orEmpty()
        return State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(desiredPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .setPlaybackSuppressionReason(if (focusSuppressed) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS else Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            .setPlayerError(failure)
            .setIsLoading(playbackState == Player.STATE_BUFFERING)
            .setPlaybackParameters(speed)
            .setTrackSelectionParameters(selection)
            .setPlaylist(playlist)
            .setContentPositionMs { if (prepared) estimatedPosition() else startPosition }
            .setContentBufferedPositionMs { nativeState.bufferedPositionMs.coerceAtLeast(nativeState.positionMs) }
            .setTotalBufferedDurationMs { (nativeState.bufferedPositionMs - nativeState.positionMs).coerceAtLeast(0) }
            .setVideoSize(nativeState.videoSize)
            .build()
    }

    override fun handleSetMediaItems(items: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        backend?.stop()
        attempt++
        proxy?.close()
        proxy = null
        mediaItem = items.getOrNull(if (startIndex == C.INDEX_UNSET) 0 else startIndex)
        startPosition = startPositionMs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
        nativeState = NativeSnapshot(positionMs = startPosition)
        transportFailure = null
        prepared = false
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (fromIndex == 0 && toIndex > 0) {
            backend?.stop(); attempt++; proxy?.close(); proxy = null
            mediaItem = null; prepared = false; nativeState = NativeSnapshot()
        }
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val item = mediaItem ?: return done()
        transportFailure = null
        prepared = true
        try {
            val native = backend ?: backendFactory().also {
                backend = it
                it.changed = {
                    if (!closed && eventRefreshQueued.compareAndSet(false, true)) handler.post(eventRefresh)
                }
                if (usesDirectRendering) {
                    it.setDirectVideoScaleMode(directScaleMode)
                    if (retiredDirectGeneration != Long.MIN_VALUE) {
                        it.retireDirectRenderingTargets(retiredDirectGeneration) {}
                    }
                    directTargets?.let(it::setDirectRenderingTargets)
                } else it.setVideoSurface(holder?.surface?.takeIf { surface -> surface.isValid }
                    ?: (videoOutput as? Surface)?.takeIf { surface -> surface.isValid })
                it.setAudioDelayMs(audioDelayMs)
                it.setSubtitleDelayMs(subtitleDelayMs)
                it.setSubtitleStyle(subtitleStyle.first, subtitleStyle.second, subtitleStyle.third)
                it.setHighQuality(highQuality)
                holder?.surfaceFrame?.let { frame -> it.setSurfaceSize(frame.width(), frame.height()) }
            }
            val transport = proxy ?: newProxy().also { proxy = it }
            if (desiredPlaying) requestAudioFocus()
            native.load(item, transport::route, startPosition, desiredPlaying && !focusSuppressed)
            native.setSpeed(speed.speed)
            nativeState = NativeSnapshot(positionMs = startPosition, state = Player.STATE_BUFFERING)
            sampledAt = SystemClock.elapsedRealtime()
        } catch (error: LinkageError) {
            transportFailure = PlaybackException("The selected native engine is unavailable for this ABI", error, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        } catch (error: Exception) {
            transportFailure = PlaybackException("Native playback could not start", error, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
        }
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        freezeSample()
        desiredPlaying = playWhenReady
        if (playWhenReady) requestAudioFocus()
        if (prepared) backend?.play(playWhenReady && !focusSuppressed)
        if (!playWhenReady) abandonAudioFocus()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        startPosition = positionMs.coerceAtLeast(0)
        nativeState = nativeState.copy(positionMs = startPosition)
        sampledAt = SystemClock.elapsedRealtime()
        if (prepared) backend?.seek(startPosition)
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        freezeSample()
        speed = playbackParameters
        backend?.setSpeed(playbackParameters.speed)
        return done()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> { backend?.setVolume(volume); return done() }

    override fun handleSetTrackSelectionParameters(parameters: TrackSelectionParameters): ListenableFuture<*> {
        selection = parameters
        applySelection()
        return done()
    }

    private fun applySelection() {
        for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            val tracks = nativeState.tracks.filter { it.type == type }
            if (type in selection.disabledTrackTypes) { backend?.selectTrack(type, null); continue }
            val override = selection.overrides.values.firstOrNull { it.mediaTrackGroup.type == type }
            val overrideId = override?.trackIndices?.firstOrNull()?.let { override.mediaTrackGroup.getFormat(it).id }
            val languages = if (type == C.TRACK_TYPE_AUDIO) selection.preferredAudioLanguages else selection.preferredTextLanguages
            val preferred = languages.firstNotNullOfOrNull { language ->
                tracks.firstOrNull { it.language.equals(language, true) || it.language?.substringBefore('-').equals(language.substringBefore('-'), true) }
            }
            val selected = tracks.firstOrNull { it.id == overrideId } ?: if (override == null) preferred else null
            if (selected != null && !selected.selected) backend?.selectTrack(type, selected.id)
        }
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        if (usesDirectRendering) return done()
        detachSurface()
        this.videoOutput = videoOutput
        holder = when (videoOutput) { is SurfaceView -> videoOutput.holder; is SurfaceHolder -> videoOutput; else -> null }
        holder?.addCallback(surfaceCallback)
        backend?.setVideoSurface(holder?.surface?.takeIf { it.isValid } ?: (videoOutput as? Surface)?.takeIf { it.isValid })
        holder?.surfaceFrame?.let { backend?.setSurfaceSize(it.width(), it.height()) }
        return done()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        if (videoOutput == null || this.videoOutput === videoOutput) detachSurface()
        return done()
    }

    private fun detachSurface() {
        holder?.removeCallback(surfaceCallback)
        holder = null
        videoOutput = null
        if (!usesDirectRendering) backend?.setVideoSurface(null)
    }

    override fun setAudioDelayMs(delayMs: Long) { if (!closed) { audioDelayMs = delayMs; backend?.setAudioDelayMs(delayMs) } }
    override fun setHighQuality(enabled: Boolean) {
        if (closed || highQuality == enabled) return
        highQuality = enabled
        backend?.setHighQuality(enabled)
    }
    override fun setSubtitleDelayMs(delayMs: Long) { if (!closed) { subtitleDelayMs = delayMs; backend?.setSubtitleDelayMs(delayMs) } }
    override fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) {
        if (closed) return
        subtitleStyle = Triple(sizeLevel.coerceIn(1, 4), weightLevel.coerceIn(0, 2), offsetLevel.coerceIn(0, 4))
        backend?.setSubtitleStyle(subtitleStyle.first, subtitleStyle.second, subtitleStyle.third)
    }

    override fun handleStop(): ListenableFuture<*> {
        backend?.stop()
        abandonAudioFocus()
        attempt++
        proxy?.close()
        proxy = null
        prepared = false
        nativeState = NativeSnapshot(positionMs = nativeState.positionMs)
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (closed) return done()
        closed = true
        handler.removeCallbacksAndMessages(null)
        abandonAudioFocus()
        backend?.changed = {}
        try { detachSurface(); backend?.release() } finally {
            proxy?.close()
        }
        return done()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun estimatedPosition(): Long {
        val advancing = nativeState.state == Player.STATE_READY && desiredPlaying && !focusSuppressed &&
            nativeState.failure == null && transportFailure == null
        val position = nativeState.positionMs + if (advancing) ((SystemClock.elapsedRealtime() - sampledAt) * speed.speed).toLong() else 0L
        return if (nativeState.durationMs > 0) position.coerceIn(0, nativeState.durationMs) else position.coerceAtLeast(0)
    }

    private fun freezeSample() { nativeState = nativeState.copy(positionMs = estimatedPosition()); sampledAt = SystemClock.elapsedRealtime() }

    @Suppress("DEPRECATION")
    private fun requestAudioFocus() {
        if (hasAudioFocus) return
        val granted = if (Build.VERSION.SDK_INT >= 26) {
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setOnAudioFocusChangeListener(focusListener, handler).build().also { focusRequest = it }
            audioManager.requestAudioFocus(request)
        } else audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        hasAudioFocus = granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        focusSuppressed = !hasAudioFocus
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= 26) focusRequest?.let(audioManager::abandonAudioFocusRequest)
        else audioManager.abandonAudioFocus(focusListener)
        hasAudioFocus = false
        focusSuppressed = false
    }

    companion object {
        private val COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_TRACKS,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_GET_VOLUME, Player.COMMAND_SET_VOLUME, Player.COMMAND_RELEASE,
        ).build()
    }
}
