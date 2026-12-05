package com.novum.tv.core.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import `is`.xyz.mpv.MPVLib
import `is`.xyz.mpv.MPVNode
import com.novum.tv.data.settings.MpvVideoOutput

/** Controls never enter synchronous MPV JNI, even while a decoder/driver is stalled. */
internal class MpvBackend(context: Context, options: PlayerEngineOptions) : NativeBackend by SerialNativeBackend(
    diagnostics = MpvNativeCalls.diagnostics,
    create = { dispatch -> SynchronousMpvBackend(context, options, dispatch, MpvNativeCalls.diagnostics) },
)

/** Uses the fixed upstream JNI ABI; every entry point runs on the shared MPV worker. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class SynchronousMpvBackend(
    context: Context,
    private val options: PlayerEngineOptions,
    private val dispatchEvent: (() -> Unit) -> Unit,
    private val diagnostics: NativeCallDiagnostics,
) : NativeBackend, MPVLib.EventObserver {
    override var changed: () -> Unit = {}
    @Volatile private var released = false
    private var retirementComplete = false
    @Volatile private var state = Player.STATE_IDLE
    @Volatile private var failure: PlaybackException? = null
    @Volatile private var started = false
    @Volatile private var stopping = false
    @Volatile private var tracksDirty = true
    private var tracks = emptyList<NativeTrack>()
    private var startPosition = 0L
    @Volatile private var wantedPlaying = true
    @Volatile private var routeSubtitle: ((Uri) -> Uri)? = null
    @Volatile private var subtitles = emptyList<MediaItem.SubtitleConfiguration>()
    private var surface: Surface? = null
    @Volatile private var fileLoaded = false
    private var highQuality = options.highQuality
    private val direct = options.mpvVideoOutput == MpvVideoOutput.DirectExperimental
    private var directScaleMode = DirectVideoScaleMode.Fit
    private data class DirectLoad(val uri: String, val positionMs: Long)
    private var directMedia: DirectLoad? = null
    private var pendingDirectLoad: DirectLoad? = null
    private var directFileLoadedAt = 0L
    private var directOutputVerified = false
    private var directViewport: DirectRenderingTargets? = null
    private val directGate = DirectTargetGate<Pair<Surface, Surface>>(
        now = SystemClock::elapsedRealtime,
        bind = { (video, osd) ->
            diagnostics.step(NativeCallStep.AttachSurface) { MPVLib.attachSurface(video) }
            diagnostics.step(NativeCallStep.AttachOsdSurface) { MPVLib.attachOsdSurface(osd) }
            applyDirectViewport()
        },
        readWindowIds = {
            diagnostics.step(NativeCallStep.WindowId) { MPVLib.getPropertyString("wid") } to
                diagnostics.step(NativeCallStep.OsdWindowId) { MPVLib.getPropertyString("android-osd-wid") }
        },
        activate = {
            diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "mediacodec_embed") }
            diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "yes") }
            MPVLib.setPropertyString("vid", "auto")
            loadPendingDirectMedia()
        },
        detach = { detachDirectSurfaces() },
    )
    private val statsSampler = RuntimeStatsSampler()

    init {
        // The official JNI bridge owns a process-wide mpv_handle. Retire an old MPV
        // instance before constructing its replacement; its later release becomes a no-op.
        synchronized(ownerLock) {
            owner?.release()
            diagnostics.step(NativeCallStep.Create) {
                createMpvCoreAfterShutdown { MPVLib.create(context) }
            }
            try {
                fun option(name: String, value: String) {
                    check(diagnostics.step(NativeCallStep.Option) { MPVLib.setOptionString(name, value) } >= 0) { "Unsupported MPV option: $name" }
                }
                option("config", "no")
                // Upstream JNI requests all=v logs by default. Production diagnostics use
                // scalar properties; avoid verbose per-frame logcat/JNI traffic on TV CPUs.
                option("msg-level", "all=warn")
                option("idle", "yes")
                option("keep-open", "yes")
                // Retain the mobile "fast" baseline while comparing the new native runtime.
                // Explicit user scaling/HQ preferences below still take precedence.
                option("profile", "fast")
                option("vo", if (direct) "null" else "gpu")
                if (direct) {
                    option("vid", "no")
                    option("pause", "yes")
                    option("video-unscaled", "no")
                } else {
                    option("gpu-context", "android")
                    option("opengl-es", "yes")
                    // Our SurfaceView host bypasses upstream BaseMPVView.initialize(),
                    // which normally supplies a writable Android cache directory.
                    if (!configureMpvShaderCache({ context.applicationContext.cacheDir }) { name, value ->
                            diagnostics.step(NativeCallStep.Option) { MPVLib.setOptionString(name, value) }
                        }) {
                        Log.w("NovumMpv", "GPU shader disk cache unavailable; continuing playback")
                    }
                }
                option("hwdec", if (direct) "mediacodec" else MpvPlaybackPolicy.hwdec(options.mpvDecodeMode, Build.VERSION.SDK_INT))
                option("hwdec-codecs", MpvPlaybackPolicy.HWDEC_CODECS)
                option("ao", "audiotrack")
                option("cache", "yes")
                option("demuxer-max-bytes", "32MiB")
                option("demuxer-max-back-bytes", "8MiB")
                option("ytdl", "no")
                option("load-scripts", "no")
                option("sub-auto", "no")
                option("access-references", "no")
                // No shaders or expensive resampling unless the user explicitly asks.
                val scaling = MpvPlaybackPolicy.scaling(!direct && options.highQuality)
                option("scale", scaling.upscale)
                option("dscale", scaling.downscale)
                option("interpolation", "no")
                option("audio-spdif", if (options.passthrough) "ac3,eac3,dts,dts-hd,truehd" else "")
                option("sub-visibility", if (options.subtitlesEnabled) "yes" else "no")
                diagnostics.step(NativeCallStep.Init) { MPVLib.init() }
                diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "no") }
                diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "null") }
                MPVLib.addObserver(this)
                MPVLib.observeProperty("track-list", MPVLib.MpvFormat.MPV_FORMAT_NONE)
                MPVLib.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                MPVLib.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                owner = this
            } catch (error: Throwable) {
                diagnostics.step(NativeCallStep.Destroy) { MPVLib.destroy() }
                throw error
            }
        }
    }

    override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
        check(!released)
        started = false
        fileLoaded = false
        statsSampler.reset()
        stopping = false
        state = Player.STATE_BUFFERING
        failure = null
        startPosition = positionMs
        wantedPlaying = play
        routeSubtitle = route
        val config = requireNotNull(item.localConfiguration)
        subtitles = config.subtitleConfigurations
        tracks = emptyList()
        tracksDirty = true
        if (direct) {
            directGate.awaitTargets()
            DirectLoad(route(config.uri).toString(), positionMs).also {
                directMedia = it
                pendingDirectLoad = it
            }
            if (directGate.snapshot.phase == DirectRenderingPhase.Active) loadPendingDirectMedia()
            changed()
            return
        }
        diagnostics.step(NativeCallStep.Pause) { MPVLib.setPropertyBoolean("pause", !play) }
        diagnostics.step(NativeCallStep.LoadFile) {
            command("loadfile", route(config.uri).toString(), "replace", "-1", "start=${positionMs / 1_000.0}")
        }
    }

    override fun play(value: Boolean) { wantedPlaying = value; if (!released) diagnostics.step(NativeCallStep.Pause) { MPVLib.setPropertyBoolean("pause", !value) } }
    override fun seek(positionMs: Long) {
        startPosition = positionMs
        if (direct && pendingDirectLoad != null) {
            pendingDirectLoad = pendingDirectLoad?.copy(positionMs = positionMs)
        } else if (!released) command("seek", (positionMs / 1_000.0).toString(), "absolute+exact")
    }
    override fun setSpeed(speed: Float) { if (!released) MPVLib.setPropertyDouble("speed", speed.toDouble()) }
    override fun setVolume(volume: Float) { if (!released) MPVLib.setPropertyDouble("volume", volume.coerceIn(0f, 1f) * 100.0) }
    override fun setVideoSurface(surface: Surface?) {
        if (direct || released || this.surface === surface) return
        if (this.surface != null) {
            diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "null") }
            diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "no") }
            diagnostics.step(NativeCallStep.DetachSurface) { MPVLib.detachSurface() }
        }
        this.surface = surface
        if (surface != null && surface.isValid) {
            diagnostics.step(NativeCallStep.AttachSurface) { MPVLib.attachSurface(surface) }
            diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "yes") }
            diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "gpu") }
        }
    }
    override fun setSurfaceSize(width: Int, height: Int) {
        if (!direct && !released && width > 0 && height > 0) MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }
    override fun setDirectRenderingTargets(targets: DirectRenderingTargets) {
        if (!direct || released || targets.generation < directGate.snapshot.generation) return
        if (targets.generation == directGate.snapshot.generation && directGate.snapshot.phase == DirectRenderingPhase.Retiring) return
        directViewport = targets
        val video = targets.videoSurface?.takeIf { it.isValid }
        val osd = targets.osdSurface?.takeIf { it.isValid }
        val ready = video != null && osd != null && targets.videoWidth > 0 && targets.videoHeight > 0 &&
            targets.osdWidth > 0 && targets.osdHeight > 0
        directGate.update(targets.generation, if (video != null && osd != null) video to osd else null, ready)
        if (ready) applyDirectViewport()
        changed()
    }
    override fun retireDirectRenderingTargets(generation: Long, onRetired: () -> Unit) {
        if (direct && !released) directGate.retire(generation)
        onRetired()
        changed()
    }
    override fun setDirectVideoScaleMode(mode: DirectVideoScaleMode) {
        if (!direct || released) return
        directScaleMode = mode
        MPVLib.setPropertyString("video-unscaled", "no")
        MPVLib.setPropertyString("keepaspect", if (mode == DirectVideoScaleMode.Stretch) "no" else "yes")
        MPVLib.setPropertyDouble("panscan", if (mode == DirectVideoScaleMode.Crop) 1.0 else 0.0)
    }
    private fun applyDirectViewport() {
        val viewport = directViewport ?: return
        if (viewport.videoWidth > 0 && viewport.videoHeight > 0) {
            MPVLib.setPropertyString("android-surface-size", "${viewport.videoWidth}x${viewport.videoHeight}")
        }
        if (viewport.osdWidth > 0 && viewport.osdHeight > 0) {
            MPVLib.setPropertyString("android-osd-surface-size", "${viewport.osdWidth}x${viewport.osdHeight}")
        }
    }
    private fun loadPendingDirectMedia() {
        val pending = pendingDirectLoad ?: return
        pendingDirectLoad = null
        directOutputVerified = false
        diagnostics.step(NativeCallStep.Pause) { MPVLib.setPropertyBoolean("pause", !wantedPlaying) }
        diagnostics.step(NativeCallStep.LoadFile) {
            command("loadfile", pending.uri, "replace", "-1", "start=${pending.positionMs / 1_000.0}")
        }
    }
    private fun detachDirectSurfaces() {
        if (!released && directMedia != null) {
            val position = if (fileLoaded) MPVLib.getPropertyDouble("time-pos")?.times(1_000)?.toLong() ?: startPosition else startPosition
            pendingDirectLoad = directMedia?.copy(positionMs = position.coerceAtLeast(0))
            startPosition = position.coerceAtLeast(0)
            state = Player.STATE_BUFFERING
        }
        // Stop the codec/VO before changing its native windows. Never switch a live VO in place.
        stopping = true
        started = false
        fileLoaded = false
        command("stop")
        MPVLib.setPropertyString("vid", "no")
        diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "null") }
        diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "no") }
        diagnostics.step(NativeCallStep.DetachSurface) { MPVLib.detachSurface() }
        diagnostics.step(NativeCallStep.DetachOsdSurface) { MPVLib.detachOsdSurface() }
    }
    override fun setAudioDelayMs(delayMs: Long) { if (!released) MPVLib.setPropertyDouble("audio-delay", delayMs / 1_000.0) }
    override fun setSubtitleDelayMs(delayMs: Long) { if (!released) MPVLib.setPropertyDouble("sub-delay", delayMs / 1_000.0) }
    override fun setHighQuality(enabled: Boolean) {
        if (released || direct || highQuality == enabled) return
        val scaling = MpvPlaybackPolicy.scaling(enabled)
        diagnostics.step(NativeCallStep.Scale) {
            MPVLib.setPropertyString("scale", scaling.upscale)
        }
        diagnostics.step(NativeCallStep.Downscale) {
            MPVLib.setPropertyString("dscale", scaling.downscale)
        }
        highQuality = enabled
    }
    override fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) {
        if (released) return
        val scale = when (sizeLevel) { 1 -> 0.8; 3 -> 1.25; 4 -> 1.5; else -> 1.0 }
        val position = when (offsetLevel) { 1 -> 90; 2 -> 80; 3 -> 105; 4 -> 110; else -> 100 }
        MPVLib.setPropertyDouble("sub-scale", scale)
        MPVLib.setPropertyBoolean("sub-bold", weightLevel >= 2)
        MPVLib.setPropertyInt("sub-pos", position)
    }
    override fun selectTrack(type: Int, id: String?) {
        if (released) return
        when (type) {
            C.TRACK_TYPE_AUDIO -> MPVLib.setPropertyString("aid", id?.substringAfter(':') ?: "no")
            C.TRACK_TYPE_TEXT -> {
                MPVLib.setPropertyBoolean("sub-visibility", id != null)
                MPVLib.setPropertyString("sid", id?.substringAfter(':') ?: "no")
            }
        }
        tracksDirty = true
    }

    override fun snapshot(): NativeSnapshot {
        if (released) return NativeSnapshot()
        if (direct) {
            directGate.tick()
            if (directGate.snapshot.phase == DirectRenderingPhase.Active) {
                directGate.geometry(diagnostics.step(NativeCallStep.VideoRect) { MPVLib.getPropertyString("android-video-rect") })
            }
        }
        if (tracksDirty) {
            tracksDirty = false
            val count = (diagnostics.step(NativeCallStep.TrackCount) { MPVLib.getPropertyInt("track-list/count") } ?: 0).coerceIn(0, 256)
            tracks = (0 until count).mapNotNull { index ->
                val path = "track-list/$index"
                val type = when (diagnostics.step(NativeCallStep.TrackType) { MPVLib.getPropertyString("$path/type") }) {
                    "audio" -> C.TRACK_TYPE_AUDIO
                    "sub" -> C.TRACK_TYPE_TEXT
                    else -> return@mapNotNull null
                }
                val id = diagnostics.step(NativeCallStep.TrackId) { MPVLib.getPropertyInt("$path/id") } ?: return@mapNotNull null
                NativeTrack("${if (type == C.TRACK_TYPE_AUDIO) "audio" else "text"}:$id", type,
                    diagnostics.step(NativeCallStep.TrackTitle) { MPVLib.getPropertyString("$path/title") }, diagnostics.step(NativeCallStep.TrackLanguage) { MPVLib.getPropertyString("$path/lang") },
                    if (type == C.TRACK_TYPE_AUDIO) MimeTypes.AUDIO_RAW else subtitleMime(diagnostics.step(NativeCallStep.TrackCodec) { MPVLib.getPropertyString("$path/codec") }),
                    if (type == C.TRACK_TYPE_AUDIO) diagnostics.step(NativeCallStep.TrackChannels) { MPVLib.getPropertyInt("$path/demux-channel-count") } ?: -1 else -1,
                    diagnostics.step(NativeCallStep.TrackSelected) { MPVLib.getPropertyBoolean("$path/selected") } == true)
            }
        }
        val width = diagnostics.step(NativeCallStep.Width) { MPVLib.getPropertyInt("dwidth") } ?: 0
        val height = diagnostics.step(NativeCallStep.Height) { MPVLib.getPropertyInt("dheight") } ?: 0
        if (direct && fileLoaded && !directOutputVerified && width > 0 && height > 0) {
            val vo = diagnostics.step(NativeCallStep.VideoOutput) { MPVLib.getPropertyString("current-vo") }
            val hwdec = diagnostics.step(NativeCallStep.Hwdec) { MPVLib.getPropertyString("hwdec-current") }
            if (vo == "mediacodec_embed" && hwdec == "mediacodec") directOutputVerified = true
            else check(SystemClock.elapsedRealtime() - directFileLoadedAt < 5_000) {
                "MPV Direct requires mediacodec_embed/mediacodec output; select GPU output for this stream"
            }
        }
        val position = diagnostics.step(NativeCallStep.Position) { MPVLib.getPropertyDouble("time-pos") }?.times(1_000)?.toLong() ?: startPosition
        val duration = diagnostics.step(NativeCallStep.Duration) { MPVLib.getPropertyDouble("duration") }?.times(1_000)?.toLong() ?: 0
        val cached = diagnostics.step(NativeCallStep.CacheTime) { MPVLib.getPropertyDouble("demuxer-cache-time") }?.times(1_000)?.toLong() ?: position
        val stats = if (!fileLoaded || stopping || state == Player.STATE_IDLE) EngineRuntimeStats.EMPTY else statsSampler.sample(SystemClock.elapsedRealtime()) {
            val hasVideo = width > 0 && height > 0
            mpvRuntimeStats(
                codec = if (hasVideo) diagnostics.step(NativeCallStep.VideoFormat) { MPVLib.getPropertyString("video-format") } else null,
                // The short FFmpeg decoder identifier is distinct from codec descriptions or vendor components.
                decoder = if (hasVideo) diagnostics.step(NativeCallStep.VideoCodec) { MPVLib.getPropertyString("current-tracks/video/decoder") } else null,
                hwdec = if (hasVideo) diagnostics.step(NativeCallStep.Hwdec) { MPVLib.getPropertyString("hwdec-current") } else null,
                outputDrops = if (hasVideo) diagnostics.step(NativeCallStep.OutputDrops) { MPVLib.getPropertyInt("frame-drop-count") } else null,
                decoderDrops = if (hasVideo) diagnostics.step(NativeCallStep.DecoderDrops) { MPVLib.getPropertyInt("decoder-frame-drop-count") } else null,
                cacheSeconds = diagnostics.step(NativeCallStep.CacheDuration) { MPVLib.getPropertyDouble("demuxer-cache-duration") },
                videoOutput = if (hasVideo) diagnostics.step(NativeCallStep.VideoOutput) { MPVLib.getPropertyString("current-vo") } else null,
                sourceFrameRate = if (hasVideo) diagnostics.step(NativeCallStep.SourceFps) { MPVLib.getPropertyDouble("container-fps") } else null,
                pausedForCache = diagnostics.step(NativeCallStep.PausedForCache) { MPVLib.getPropertyBoolean("paused-for-cache") },
                cacheFillPercentage = diagnostics.step(NativeCallStep.CacheFill) { MPVLib.getPropertyInt("cache-buffering-state") },
            )
        }
        return NativeSnapshot(position.coerceAtLeast(0), duration.coerceAtLeast(0), cached.coerceAtLeast(position), state,
            if (width > 0 && height > 0) VideoSize(width, height) else VideoSize.UNKNOWN, tracks, failure, stats,
            if (direct) directGate.snapshot else null)
    }

    override fun event(eventId: Int, data: MPVNode) = dispatchEvent {
        handleEvent(eventId)
    }

    override fun eventEndFile(reason: Int, error: Int, errorString: String?) = dispatchEvent {
        handleEndFile(reason)
    }

    private fun handleEndFile(reason: Int) {
        if (released || !started || stopping || state == Player.STATE_ENDED) return
        diagnostics.step(NativeCallStep.EndFile) {
            when (MpvEndFilePolicy.outcome(reason) {
                diagnostics.step(NativeCallStep.Eof) { MPVLib.getPropertyBoolean("eof-reached") } == true
            }) {
                MpvEndFilePolicy.Outcome.Ended -> state = Player.STATE_ENDED
                MpvEndFilePolicy.Outcome.Failed -> {
                    failure = PlaybackException("MPV could not decode or demux this stream", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
                    state = Player.STATE_IDLE
                }
                MpvEndFilePolicy.Outcome.Ignore -> Unit
            }
        }
        changed()
    }

    private fun handleEvent(eventId: Int) {
        if (released) return
        when (eventId) {
            MPVLib.MpvEvent.MPV_EVENT_START_FILE -> { stopping = false; started = true; state = Player.STATE_BUFFERING }
            MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> diagnostics.step(NativeCallStep.FileLoaded) {
                fileLoaded = true
                directFileLoadedAt = SystemClock.elapsedRealtime()
                state = Player.STATE_READY
                val externalSubtitles = subtitles
                Log.i("NovumMpvWorker", "MPV file-loaded external-subtitles=${externalSubtitles.size}")
                externalSubtitles.forEachIndexed { index, subtitle ->
                    Log.i("NovumMpvWorker", "MPV external-subtitle index=${index + 1} total=${externalSubtitles.size}")
                    val local = routeSubtitle?.invoke(subtitle.uri) ?: return@forEachIndexed
                    diagnostics.step(NativeCallStep.SubtitleAdd) {
                        command("sub-add", local.toString(),
                            if (index == 0 && options.subtitlesEnabled) "select" else "auto",
                            subtitle.label.orEmpty(), subtitle.language.orEmpty())
                    }
                }
                diagnostics.step(NativeCallStep.Pause) { MPVLib.setPropertyBoolean("pause", !wantedPlaying) }
                tracksDirty = true
            }
            MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> if (fileLoaded) { state = Player.STATE_READY; tracksDirty = true }
            // The fixed ABI also sends eventEndFile with a reason. Handle it exactly once
            // there, so a delayed STOP from surface rebind cannot fail the replacement.
        }
        changed()
    }
    // Native callbacks only queue work. Never enter synchronous JNI on event_thread,
    // including with the new node callback ABI or during asynchronous core shutdown.
    override fun eventProperty(property: String) = dispatchEvent {
        if (!released) { if (property == "track-list") tracksDirty = true; changed() }
    }
    override fun eventProperty(property: String, value: Long) = dispatchEvent { if (!released) changed() }
    override fun eventProperty(property: String, value: String) = dispatchEvent { if (!released) changed() }
    override fun eventProperty(property: String, value: Double) = dispatchEvent { if (!released) changed() }
    override fun eventProperty(property: String, value: MPVNode) = dispatchEvent { if (!released) changed() }
    override fun eventProperty(property: String, value: Boolean) = dispatchEvent {
        if (!released) handleBooleanProperty(property, value)
    }

    private fun handleBooleanProperty(property: String, value: Boolean) {
        when (property) {
            "paused-for-cache" -> if (started && fileLoaded) state = if (value) Player.STATE_BUFFERING else Player.STATE_READY
            "eof-reached" -> if (value && started && !stopping) state = Player.STATE_ENDED
        }
        changed()
    }
    override fun stop() {
        if (released) return
        stopping = true
        started = false
        fileLoaded = false
        directMedia = null
        pendingDirectLoad = null
        statsSampler.reset()
        command("stop")
        state = Player.STATE_IDLE
    }
    override fun release() {
        synchronized(ownerLock) {
            if (retirementComplete) return
            released = true
            fileLoaded = false
            statsSampler.reset()
            changed = {}
            MPVLib.removeObserver(this)
            if (direct) directGate.release()
            if (surface != null) {
                // Async retirement can discard a queued surfaceDestroyed command. Stop VO
                // before deleting JNI's global surface reference in that case as well.
                diagnostics.step(NativeCallStep.Vo) { MPVLib.setPropertyString("vo", "null") }
                diagnostics.step(NativeCallStep.ForceWindow) { MPVLib.setPropertyString("force-window", "no") }
                diagnostics.step(NativeCallStep.DetachSurface) { MPVLib.detachSurface() }
            }
            surface = null
            directViewport = null
            diagnostics.step(NativeCallStep.Destroy) { MPVLib.destroy() }
            retirementComplete = true
            if (owner === this) owner = null
        }
    }

    private fun command(vararg arguments: String) {
        // FongMi command() remains synchronous. Preserve the current command/event failure
        // contract, especially optional subtitles, while changing only the native cohort.
        // A future async adapter must check enqueueCommand's result AND its reply callback.
        MPVLib.command(*arguments)
    }

    companion object {
        private val ownerLock = Any()
        private var owner: SynchronousMpvBackend? = null
    }
}
