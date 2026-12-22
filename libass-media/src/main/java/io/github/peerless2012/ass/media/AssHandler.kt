package io.github.peerless2012.ass.media

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.extractor.AssFontBudget
import io.github.peerless2012.ass.media.parser.AssHeaderParser
import io.github.peerless2012.ass.media.type.AssRenderType

/**
 * MIT libass-android adapter, modified for Novum. Native resources belong to one media item.
 * All native/track-map operations share [stateLock]; the JNI layer also shares its library lock.
 * The GL overlay never touches the MediaCodec video surface or the player's effects pipeline.
 */
@UnstableApi
class AssHandler(
    val renderType: AssRenderType = AssRenderType.OVERLAY_OPEN_GL,
    val config: AssHandlerConfig = AssHandlerConfig(),
) : Player.Listener {
    private val stateLock = Any()
    private val frameRevision = AssFrameRevision()
    private var library: Ass? = null
    private var player: ExoPlayer? = null
    private var applicationHandler: Handler? = null
    @Volatile private var released = false
    @Volatile private var clockEnabled = false
    private var renderErrorReported = false
    private var fontScale = 1f
    private var generation = 0L
    private var fontBudget = AssFontBudget()
    private val pendingFonts = mutableListOf<Pair<String, ByteArray>>()
    private val availableTracks = linkedMapOf<String, AssTrack>()
    private val dialogueRouters = linkedMapOf<AssTrack, AssDialogueRouter>()
    private var selectedFormat: Format? = null
    @Volatile var dialogueUpdateCallback: ((List<Cue>) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(dialogueCues)
        }
    @Volatile var dialogueCues: List<Cue> = emptyList()
        private set

    @Volatile var render: AssRender? = null
        private set
    @Volatile var track: AssTrack? = null
        private set
    @Volatile var videoSize = Size.ZERO
        private set
    @Volatile var surfaceSize = Size.ZERO
        private set
    @Volatile var renderCallback: ((AssRender?) -> Unit)? = null
    @Volatile var renderErrorCallback: (() -> Unit)? = null
    @Volatile internal var frameCallback: ((Long) -> Unit)? = null

    @Volatile private var clockTimeUs = C.TIME_UNSET
    var videoTime: Long
        get() = clockTimeUs
        set(value) {
            // Skip only duplicate playback ticks. Explicit refreshes (including new cues
            // or a changed delay while paused) must still reach the GL thread.
            if (clockTimeUs == value) return
            clockTimeUs = value
            refreshFrame()
        }

    @Volatile var subtitleDelayUs: Long = 0
        set(value) {
            if (field == value) return
            field = value
            frameRevision.invalidate()
            requestRender()
        }

    fun init(player: ExoPlayer) {
        synchronized(stateLock) {
            check(!released) { "ASS handler is already released" }
            check(this.player == null || this.player === player) { "ASS handler already has a player" }
            if (this.player === player) return
            this.player = player
            applicationHandler = Handler(player.applicationLooper)
        }
        player.addListener(this)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        synchronized(stateLock) {
            if (released) return
            releaseMediaLocked()
            videoSize = Size.ZERO
            clockTimeUs = C.TIME_UNSET
        }
        renderCallback?.invoke(null)
        refreshFrame()
    }

    override fun onTracksChanged(tracks: Tracks) {
        synchronized(stateLock) {
            if (released) return
            frameRevision.invalidate()
            val selected = tracks.groups.flatMap { group ->
                (0 until group.length).filter(group::isTrackSelected).map(group::getTrackFormat)
            }
            selected.firstOrNull { MimeTypes.isVideo(it.sampleMimeType) }?.let {
                setVideoSizeLocked(it.width, it.height)
            }
            selectedFormat = selected.firstOrNull {
                it.sampleMimeType == MimeTypes.TEXT_SSA || it.codecs == MimeTypes.TEXT_SSA
            }
            selectTrackLocked()
        }
        requestRender()
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        setVideoSize(videoSize.width, videoSize.height)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) = requestRender()

    override fun onIsPlayingChanged(isPlaying: Boolean) = requestRender()

    fun setVideoSize(width: Int, height: Int) {
        synchronized(stateLock) {
            if (released) return
            setVideoSizeLocked(width, height)
        }
        refreshFrame()
    }

    private fun setVideoSizeLocked(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (videoSize.width == width && videoSize.height == height) return
        frameRevision.invalidate()
        videoSize = Size(width, height)
        render?.setStorageSize(width, height)
    }

    /** The actual subtitle view rectangle, independent of the hardware video surface's size. */
    internal fun setOverlaySize(width: Int, height: Int) {
        synchronized(stateLock) {
            if (released || width <= 0 || height <= 0) return
            surfaceSize = Size(width, height)
            // A new EGL surface has no cached textures. Recreate libass's image-change cache too.
            if (render != null) recreateRendererLocked()
        }
        refreshFrame()
    }

    fun setFontScale(scale: Float) {
        require(scale.isFinite() && scale > 0f) { "ASS font scale must be positive and finite" }
        synchronized(stateLock) {
            if (released || fontScale == scale) return
            fontScale = scale.coerceIn(0.25f, 4f)
            frameRevision.invalidate()
            render?.setFontScale(fontScale)
        }
        requestRender()
    }

    /** Explicit refresh also works while ExoPlayer is paused and its render clock is idle. */
    fun requestRender() {
        val owner: ExoPlayer
        val dispatch: Handler
        synchronized(stateLock) {
            if (released) return
            owner = player ?: run { refreshFrame(); return }
            dispatch = applicationHandler ?: return
        }
        if (Looper.myLooper() == dispatch.looper) {
            resetClock(owner.currentPosition * 1_000L)
        } else {
            dispatch.post {
                val current = synchronized(stateLock) { !released && player === owner }
                if (current) resetClock(owner.currentPosition * 1_000L)
            }
        }
    }

    internal fun refreshFrame() {
        val now = videoTime
        val timestamp = if (released || !clockEnabled || now == C.TIME_UNSET) C.TIME_UNSET
            else subtractSaturated(now, subtitleDelayUs)
        dialogueCues = if (timestamp == C.TIME_UNSET) emptyList() else synchronized(stateLock) {
            dialogueRouters[track]?.cuesAt(timestamp / 1_000L).orEmpty()
        }
        dialogueUpdateCallback?.invoke(dialogueCues)
        frameCallback?.invoke(timestamp)
    }

    internal fun resetClock(mediaTimeUs: Long) {
        synchronized(stateLock) {
            if (clockTimeUs != mediaTimeUs) frameRevision.invalidate()
            clockTimeUs = mediaTimeUs
        }
        refreshFrame()
    }

    internal fun setClockEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            val next = enabled && !released
            val changed = clockEnabled != next
            if (changed) frameRevision.invalidate()
            clockEnabled = next
            // Disabled frames bypass libass and clear the overlay. On resuming at the same
            // timestamp, the old renderer would otherwise report changed==0 with no images.
            if (changed && next && track != null) recreateRendererLocked()
        }
        refreshFrame()
    }

    /** Called only on the overlay's GL thread, where native TEXTURE frames may be allocated. */
    internal fun renderFrame(timeUs: Long, texType: AssTexType): AssFrame? = synchronized(stateLock) {
        // Requests can cross threads after a seek. Read the latest clock under the same lock
        // used by native mutation; a queued old timestamp must never restore stale subtitles.
        if (released || !clockEnabled || videoTime == C.TIME_UNSET) null
        else render?.renderFrame(subtractSaturated(videoTime, subtitleDelayUs) / 1_000L, texType)
    }

    internal fun frameRevision(): Long = frameRevision.snapshot()
    internal fun isFrameCurrent(revision: Long): Boolean = frameRevision.isCurrent(revision)

    /**
     * A discarded native frame already advanced libass's image-change cache. Recreate that cache
     * so the next draw has complete images rather than changed==0 with no image data.
     * This never includes EGL calls or waits for the UI thread.
     */
    internal fun invalidateRenderCache() {
        synchronized(stateLock) {
            if (!released && render != null) recreateRendererLocked()
        }
    }

    /** Report a GL failure once, with no media URL or Format objects in the error path. */
    fun onRenderError() {
        val notify = synchronized(stateLock) {
            if (released || renderErrorReported) false else {
                renderErrorReported = true
                true
            }
        }
        if (notify) renderErrorCallback?.invoke()
    }

    fun hasTracks(): Boolean = synchronized(stateLock) { availableTracks.isNotEmpty() }

    internal data class FontReservation(val name: String, val size: Int, val generation: Long)

    internal fun reserveFont(name: String?, mime: String?, size: Int): FontReservation? =
        synchronized(stateLock) {
            if (released || !fontBudget.reserve(name, mime, size)) null
            else FontReservation(requireNotNull(name), size, generation)
        }

    internal fun addFont(reservation: FontReservation, data: ByteArray) {
        synchronized(stateLock) {
            if (released || reservation.generation != generation || data.size != reservation.size) return
            val ass = library
            if (ass == null) pendingFonts += reservation.name to data
            else {
                ass.addFont(reservation.name, data)
                // ass_set_fonts in the renderer constructor initializes the font provider.
                // Reset it after late attachments so it sees the newly registered fonts.
                if (render != null) recreateRendererLocked()
            }
        }
        refreshFrame()
    }

    fun createTrack(format: Format): AssTrack = synchronized(stateLock) {
        check(!released) { "ASS handler is already released" }
        val key = format.id ?: "anonymous:${format.initializationData.fold(1) { hash, bytes -> 31 * hash + bytes.contentHashCode() }}"
        availableTracks[key]?.let { return@synchronized it }
        val ass = library ?: Ass().also { library = it }
        // Attach fonts before constructing the renderer/font provider.
        pendingFonts.forEach { (name, data) -> ass.addFont(name, data) }
        pendingFonts.clear()
        val newTrack = ass.createTrack()
        try {
            val header = AssHeaderParser.parse(format, true).decodeToString()
            header.takeIf { it.isNotEmpty() }?.let { newTrack.readBuffer(it.toByteArray()) }
            dialogueRouters[newTrack] = AssDialogueRouter(header)
            availableTracks[key] = newTrack
            if (render == null) recreateRendererLocked()
            selectTrackLocked()
            newTrack
        } catch (failure: Throwable) {
            newTrack.release()
            dialogueRouters.remove(newTrack)?.clear()
            availableTracks.remove(key)
            throw failure
        }
    }

    private fun selectTrackLocked() {
        val selected = selectedFormat
        val exact = selected?.id?.let { availableTracks[it] }
        val suffixed = selected?.id?.substringAfter(':')?.let { id ->
            availableTracks.entries.singleOrNull { it.key == id }?.value
        }
        val anonymous = selected?.takeIf { it.id == null && availableTracks.size == 1 }
            ?.let { availableTracks.values.first() }
        val next = if (selected == null) null else exact ?: suffixed ?: anonymous
        val changed = track !== next
        track = next
        // setTrack only changes a Kotlin pointer; it does not reset libass's image-change cache.
        // Rebuild after ASS -> off -> same ASS too, so a paused overlay can restore its pixels.
        if (changed) recreateRendererLocked() else render?.setTrack(track)
    }

    private fun recreateRendererLocked() {
        frameRevision.invalidate()
        render?.release()
        render = library?.createRender()?.also { next ->
            if (videoSize.width > 0 && videoSize.height > 0) {
                next.setStorageSize(videoSize.width, videoSize.height)
            }
            val size = computeRenderSize(surfaceSize.width, surfaceSize.height)
            if (size.width > 0 && size.height > 0) next.setFrameSize(size.width, size.height)
            next.setCacheLimit(config.glyphSize, config.cacheSize)
            next.setFontScale(fontScale)
            next.setTrack(track)
        }
        renderCallback?.invoke(render)
    }

    internal fun readTrackDialogue(
        target: AssTrack?, start: Long, duration: Long, data: ByteArray,
        offset: Int = 0, length: Int = data.size,
    ) {
        synchronized(stateLock) {
            if (released || target == null || target !in availableTracks.values || target.released ||
                duration <= 0 || offset < 0 || length < 0 || offset > data.size - length) return
            val chunk = data.decodeToString(offset, offset + length)
            if (dialogueRouters[target]?.routeChunk(start, duration, chunk) != true) {
                target.readChunk(start, duration, data, offset, length)
            }
        }
        refreshFrame()
    }

    internal fun readFullTrack(target: AssTrack, data: ByteArray, offset: Int, length: Int) {
        synchronized(stateLock) {
            if (released || target !in availableTracks.values || target.released ||
                offset < 0 || length < 0 || offset > data.size - length) return
            frameRevision.invalidate()
            target.clearEvent()
            val source = data.decodeToString(offset, offset + length)
            val router = dialogueRouters.getOrPut(target) {
                AssDialogueRouter(source.substringBefore("[Events]", missingDelimiterValue = source))
            }
            target.readBuffer(router.routeFullFile(source).toByteArray())
        }
        refreshFrame()
    }

    private fun releaseMediaLocked() {
        frameRevision.invalidate()
        generation++
        render?.release()
        render = null
        track = null
        availableTracks.values.forEach { it.release() }
        availableTracks.clear()
        dialogueRouters.values.forEach(AssDialogueRouter::clear)
        dialogueRouters.clear()
        pendingFonts.clear()
        selectedFormat = null
        dialogueCues = emptyList()
        renderErrorReported = false
        library?.release()
        library = null
        fontBudget = AssFontBudget()
    }

    /** Safe after player.release(); remove the player listener and invalidate queued work. */
    fun release() {
        val owner: ExoPlayer?
        val dispatch: Handler?
        synchronized(stateLock) {
            if (released) return
            released = true
            owner = player
            dispatch = applicationHandler
            player = null
            applicationHandler = null
            releaseMediaLocked()
        }
        dialogueUpdateCallback?.invoke(emptyList())
        dialogueUpdateCallback = null
        dispatch?.removeCallbacksAndMessages(null)
        if (owner != null) {
            if (Looper.myLooper() == owner.applicationLooper) owner.removeListener(this)
            else dispatch?.post { owner.removeListener(this) }
        }
        frameCallback?.invoke(C.TIME_UNSET)
        frameCallback = null
        renderCallback?.invoke(null)
        renderCallback = null
        renderErrorCallback = null
    }

    fun computeRenderSize(width: Int, height: Int): Size {
        if (width <= 0 || height <= 0) return Size.ZERO
        val max = config.maxRenderPixels
        val pixels = width.toLong() * height
        if (max <= 0 || pixels <= max) return Size(width, height)
        val scale = kotlin.math.sqrt(max.toDouble() / pixels)
        return Size(((width * scale).toInt() and -2).coerceAtLeast(2),
            ((height * scale).toInt() and -2).coerceAtLeast(2))
    }
}
