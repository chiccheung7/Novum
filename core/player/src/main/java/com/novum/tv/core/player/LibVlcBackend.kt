package com.novum.tv.core.player

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/** VLC uses its own demuxers and decoders; no ExoPlayer instance is created for this engine. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LibVlcBackend(context: Context, private val options: PlayerEngineOptions) : NativeBackend {
    private val debugSurfaceLogging = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val lib = LibVLC(context, arrayListOf(
        "--avcodec-hw=any", "--network-caching=1500", "--file-caching=1000",
        "--no-video-title-show", "--no-sub-autodetect-file", "--no-lua",
    ))
    private val native = MediaPlayer(lib)
    // AWindow's Java surfaces can be ready while the old native vout still owns its
    // ANativeWindow. Wait for that output's Vout=0 before publishing replacement
    // surfaces; enabling the track earlier can keep rendering into an abandoned queue.
    private var voutCount = 0
    private var waitingForVoutRetirement = false
    private val surfaces = LibVlcSurfaceBinding(
        native.vlcVout,
        canAttach = { !waitingForVoutRetirement },
        onDestroyed = {
            surfaceLog("destroyed")
            if (!released && videoRequested && voutCount > 0) {
                waitingForVoutRetirement = true
                native.setVideoTrackEnabled(false)
            }
        },
        onReady = { restoreVideoTrack() },
    )
    private var state = Player.STATE_IDLE
    private var failure: PlaybackException? = null
    private var released = false
    private var startPosition = 0L
    private var wantedPlaying = true
    private var starting = false
    private var videoRequested = false
    private var audioDelayMs = 0L
    private var subtitleDelayMs = 0L
    private val statsSampler = RuntimeStatsSampler()
    override var changed: () -> Unit = {}

    init {
        native.setAudioDigitalOutputEnabled(options.passthrough)
        native.setEventListener { event ->
            if (!released) {
                when (event.type) {
                    MediaPlayer.Event.Opening -> state = Player.STATE_BUFFERING
                    MediaPlayer.Event.Buffering -> if (event.buffering < 100f) state = Player.STATE_BUFFERING else state = Player.STATE_READY
                    MediaPlayer.Event.Playing -> {
                        state = Player.STATE_READY
                        if (starting) {
                            starting = false
                            if (startPosition > 0) native.setTime(startPosition)
                            native.setAudioDelay(audioDelayMs * 1_000)
                            native.setSpuDelay(subtitleDelayMs * 1_000)
                            if (!options.subtitlesEnabled) native.setSpuTrack(-1)
                        }
                        if (!wantedPlaying) native.pause()
                    }
                    MediaPlayer.Event.Paused -> state = Player.STATE_READY
                    MediaPlayer.Event.EndReached -> { videoRequested = false; state = Player.STATE_ENDED }
                    MediaPlayer.Event.Vout -> {
                        surfaceLog("Vout=${event.voutCount}")
                        voutCount = event.voutCount
                        if (voutCount == 0) {
                            waitingForVoutRetirement = false
                            surfaces.attach()
                            restoreVideoTrack()
                        }
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        videoRequested = false
                        state = Player.STATE_IDLE
                        failure = PlaybackException("LibVLC could not decode or demux this stream", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
                    }
                }
                changed()
            }
        }
    }

    override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
        videoRequested = false
        waitingForVoutRetirement = false
        voutCount = 0
        native.stop()
        statsSampler.reset()
        startPosition = positionMs
        wantedPlaying = play
        starting = true
        state = Player.STATE_BUFFERING
        failure = null
        val config = requireNotNull(item.localConfiguration)
        val media = Media(lib, route(config.uri))
        try {
            media.setHWDecoderEnabled(true, false)
            media.addOption(":network-caching=1500")
            media.addOption(":start-time=${positionMs / 1000.0}")
            config.subtitleConfigurations.forEachIndexed { index, subtitle ->
                media.addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, if (index == 0 && options.subtitlesEnabled) 4 else 0, route(subtitle.uri).toString()))
            }
            native.media = media
        } finally { media.release() }
        // VLC must start demuxing even for a paused request; its first Playing event
        // restores the requested seek/paused intent before further playback.
        videoRequested = true
        surfaces.attach()
        native.play()
    }

    /** AWindow can reattach before its old Vout=0 arrives, leaving the video track disabled. */
    private fun restoreVideoTrack() {
        surfaceLog("restore")
        if (!released && videoRequested && surfaces.isReady && native.videoTrack == -1) {
            native.setVideoTrackEnabled(true)
        }
    }

    override fun play(value: Boolean) {
        wantedPlaying = value
        if (value) native.play() else if (!starting && native.isPlaying) native.pause()
    }
    override fun seek(positionMs: Long) { startPosition = positionMs; native.setTime(positionMs) }
    override fun setSpeed(speed: Float) { native.rate = speed }
    override fun setVolume(volume: Float) { native.setVolume((volume.coerceIn(0f, 1f) * 100).toInt()) }

    override fun setVideoSurface(surface: Surface?) {
        surfaceLog("videoSurface=${surface?.isValid} identity=${surface?.let(System::identityHashCode)}")
        if (!released) surfaces.setVideoSurface(surface)
    }
    override fun setSubtitleSurfaceView(view: SurfaceView?) {
        surfaceLog("subtitleView=${view?.holder?.surface?.isValid} identity=${view?.holder?.surface?.let(System::identityHashCode)}")
        if (!released) surfaces.setSubtitleSurfaceView(view)
    }
    override fun setSurfaceSize(width: Int, height: Int) {
        if (!released && width > 0 && height > 0) native.vlcVout.setWindowSize(width, height)
    }

    override fun selectTrack(type: Int, id: String?) {
        val nativeId = id?.substringAfter(':')?.toIntOrNull() ?: -1
        when (type) {
            C.TRACK_TYPE_AUDIO -> if (native.audioTrack != nativeId) native.setAudioTrack(nativeId)
            C.TRACK_TYPE_TEXT -> if (native.spuTrack != nativeId) native.setSpuTrack(nativeId)
        }
    }
    override fun setAudioDelayMs(delayMs: Long) { audioDelayMs = delayMs; native.setAudioDelay(delayMs * 1_000) }
    override fun setSubtitleDelayMs(delayMs: Long) { subtitleDelayMs = delayMs; native.setSpuDelay(delayMs * 1_000) }

    override fun snapshot(): NativeSnapshot {
        if (released) return NativeSnapshot()
        val media = native.media
        try {
            val metadata = if (media != null) (0 until media.trackCount).mapNotNull(media::getTrack) else emptyList()
            val tracks = buildList {
                native.audioTracks.orEmpty().filter { it.id >= 0 }.forEach { track ->
                    val detail = metadata.firstOrNull { it.id == track.id && it.type == IMedia.Track.Type.Audio }
                    add(NativeTrack("audio:${track.id}", C.TRACK_TYPE_AUDIO, track.name, detail?.language,
                        MimeTypes.AUDIO_RAW, (detail as? IMedia.AudioTrack)?.channels ?: -1, native.audioTrack == track.id))
                }
                native.spuTracks.orEmpty().filter { it.id >= 0 }.forEach { track ->
                    val detail = metadata.firstOrNull { it.id == track.id && it.type == IMedia.Track.Type.Text }
                    add(NativeTrack("text:${track.id}", C.TRACK_TYPE_TEXT, track.name, detail?.language,
                        subtitleMime(detail?.codec), selected = native.spuTrack == track.id))
                }
            }
            val video = native.currentVideoTrack
            val width = video?.width ?: 0
            val height = video?.height ?: 0
            val size = if (width > 0 && height > 0) VideoSize(width, height, 0,
                if (video!!.sarDen > 0) video.sarNum.toFloat() / video.sarDen else 1f) else VideoSize.UNKNOWN
            val stats = if (starting || state == Player.STATE_IDLE) EngineRuntimeStats.EMPTY else statsSampler.sample(SystemClock.elapsedRealtime()) {
                val measured = media?.stats
                vlcRuntimeStats(measured?.decodedVideo, measured?.displayedPictures, measured?.lostPictures)
            }
            return NativeSnapshot(native.time.coerceAtLeast(0), native.length.coerceAtLeast(0), native.time.coerceAtLeast(0), state, size, tracks, failure, stats)
        } finally { media?.release() }
    }

    override fun stop() {
        if (released) return
        videoRequested = false
        waitingForVoutRetirement = false
        voutCount = 0
        starting = false
        statsSampler.reset()
        native.stop()
        state = Player.STATE_IDLE
    }
    override fun release() {
        if (released) return
        released = true
        videoRequested = false
        statsSampler.reset()
        native.setEventListener(null)
        surfaces.release()
        native.release()
        lib.release()
    }

    private fun surfaceLog(action: String) {
        if (debugSurfaceLogging && !released) Log.d("NovumVlcSurface",
            "$action count=$voutCount waiting=$waitingForVoutRetirement requested=$videoRequested " +
                "track=${native.videoTrack} tracks=${native.videoTracks?.joinToString { it.id.toString() }} " +
                "ready=${surfaces.isReady} time=${native.time}")
    }
}

internal fun subtitleMime(codec: String?): String = when (codec?.lowercase()) {
    "ssa", "ass", "s_text/ass", "s_text/ssa" -> MimeTypes.TEXT_SSA
    "pgs", "pgssub", "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS
    "dvd_subtitle", "vobsub" -> MimeTypes.APPLICATION_VOBSUB
    "webvtt", "vtt" -> MimeTypes.TEXT_VTT
    else -> MimeTypes.APPLICATION_SUBRIP
}
