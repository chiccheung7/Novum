package com.novum.tv.core.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import io.flutter.embedding.android.ExclusiveAppComponent
import io.flutter.embedding.android.FlutterTextureView
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/** A real Flutter/Dart FVP controller owns MDK; this class never calls its native key/API. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class FvpBackend(
    private val context: Context,
    private val options: PlayerEngineOptions,
    diagnostics: Boolean = false,
    private val diagnosticProfile: String = "default",
) : NativeBackend {
    // Native diagnostics are opt-in and confined to the isolated test package.
    private val nativeDiagnostics = diagnostics && context.packageName.endsWith(".test") &&
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    override var changed: () -> Unit = {}
    private val handler = Handler(Looper.getMainLooper())
    private var engine: FlutterEngine? = null
    private var channel: MethodChannel? = null
    private var view: FlutterView? = null
    private var owner: LifecycleOwner? = null
    private var closed = false
    private var ready = false
    private var initializing = false
    private var generation = 0L
    private var snapshot = NativeSnapshot()
    private var pendingLoad: Map<String, Any?>? = null
    private var speed = 1f
    private var volume = 1f
    private var subtitleDelay = 0L
    private var aspect = "fit"
    private var frameRate = 0f
    private val readyTimeout = Runnable {
        if (!closed && !ready && pendingLoad != null) {
            pendingLoad = null
            fail(PlaybackException.ERROR_CODE_TIMEOUT,
                NativeBackendUnavailableException(NativeBackendUnavailableException.Reason.Timeout, operation = "initialize"))
        }
    }
    private val lifecycle = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) { engine?.lifecycleChannel?.appIsResumed() }
        override fun onPause(owner: LifecycleOwner) { engine?.lifecycleChannel?.appIsInactive() }
        override fun onStop(owner: LifecycleOwner) { engine?.lifecycleChannel?.appIsPaused() }
        override fun onDestroy(owner: LifecycleOwner) { release() }
    }

    override fun createVideoView(context: Context): View {
        check(!closed)
        view?.let { return it }
        val activity = requireNotNull(context.activity()) { "MDK requires an Activity video host" }
        val lifecycleOwner = activity as? LifecycleOwner
            ?: error("MDK requires a lifecycle-aware Activity")
        val startDart = engine == null
        val flutter = engine ?: FlutterEngine(activity).also { created ->
            engine = created
            channel = MethodChannel(created.dartExecutor.binaryMessenger, "com.novum.tv/mdk").also {
                it.setMethodCallHandler(::onDartCall)
            }
        }
        if (owner !== lifecycleOwner) {
            owner?.lifecycle?.removeObserver(lifecycle)
            if (owner != null) flutter.activityControlSurface.detachFromActivity()
            flutter.activityControlSurface.attachToActivity(object : ExclusiveAppComponent<Activity> {
                override fun getAppComponent(): Activity = activity
                override fun detachFromFlutterEngine() { release() }
            }, lifecycleOwner.lifecycle)
            owner = lifecycleOwner
            lifecycleOwner.lifecycle.addObserver(lifecycle)
        }
        return FlutterView(activity, FlutterTextureView(activity)).also {
            it.isFocusable = false
            it.isFocusableInTouchMode = false
            it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            it.attachToFlutterEngine(flutter)
            view = it
            if (startDart) flutter.dartExecutor.executeDartEntrypoint(DartExecutor.DartEntrypoint.createDefault())
            flutter.lifecycleChannel.appIsResumed()
        }
    }

    override fun updateVideoView(aspect: String, frameRate: Float) {
        if (closed) return
        if (this.aspect != aspect) { this.aspect = aspect; send("aspect", mapOf("mode" to aspect)) }
        this.frameRate = frameRate
        applySurfaceHint(view)
    }

    private fun applySurfaceHint(root: View?) {
        if (Build.VERSION.SDK_INT >= 30 && root is SurfaceView && root.holder.surface.isValid) {
            runCatching {
                val compatibility = if (frameRate > 0) Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                    else Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                if (Build.VERSION.SDK_INT >= 31) root.holder.surface.setFrameRate(frameRate, compatibility, Surface.CHANGE_FRAME_RATE_ALWAYS)
                else root.holder.surface.setFrameRate(frameRate, compatibility)
            }
        }
        if (root is ViewGroup) for (index in 0 until root.childCount) applySurfaceHint(root.getChildAt(index))
    }

    override fun detachVideoView() {
        frameRate = 0f
        applySurfaceHint(view)
        view?.detachFromFlutterEngine()
        view = null
    }

    override fun load(item: MediaItem, route: (android.net.Uri) -> android.net.Uri, positionMs: Long, play: Boolean) {
        check(!closed)
        generation++
        val config = requireNotNull(item.localConfiguration)
        val subtitles = config.subtitleConfigurations.mapIndexed { index, subtitle ->
            mapOf("id" to "external-$index", "uri" to route(subtitle.uri).toString(),
                "label" to subtitle.label, "language" to subtitle.language)
        }
        pendingLoad = mapOf("generation" to generation, "uri" to route(config.uri).toString(),
            "positionMs" to positionMs, "play" to play, "subtitles" to subtitles,
            "subtitlesEnabled" to options.subtitlesEnabled)
        snapshot = NativeSnapshot(positionMs = positionMs, state = Player.STATE_BUFFERING)
        handler.removeCallbacks(readyTimeout)
        if (ready) submitLoad() else handler.postDelayed(readyTimeout, READY_TIMEOUT_MS)
        changed()
    }

    private fun submitLoad() {
        val load = pendingLoad ?: return
        pendingLoad = null
        send("load", load)
        send("speed", mapOf("value" to speed))
        send("volume", mapOf("value" to volume))
        send("subtitleDelay", mapOf("ms" to subtitleDelay))
        send("aspect", mapOf("mode" to aspect))
    }

    private fun onDartCall(call: MethodCall, result: MethodChannel.Result) {
        if (closed) { result.success(null); return }
        val data = call.arguments as? Map<*, *> ?: emptyMap<Any, Any>()
        when (call.method) {
            "ready" -> {
                if ((data["protocol"] as? Number)?.toInt() != 1) fail(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                    NativeBackendUnavailableException(NativeBackendUnavailableException.Reason.RuntimeUnavailable))
                else {
                    if (!ready && !initializing) initializeBridge()
                }
            }
            "snapshot" -> if ((data["generation"] as? Number)?.toLong() == generation) {
                snapshot = FvpSnapshotParser.parse(data)
                applySurfaceHint(view)
                changed()
            }
            else -> { result.notImplemented(); return }
        }
        result.success(null)
    }

    private fun initializeBridge() {
        initializing = true
        val profile = MdkVideoCompatibility.profile(Build.DEVICE, Build.MODEL, Build.BOARD,
            Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList())
        channel?.invokeMethod("initialize", mapOf("protocol" to 1, "diagnostics" to nativeDiagnostics,
            "diagnosticProfile" to if (nativeDiagnostics) diagnosticProfile else "default",
            "videoProfile" to if (nativeDiagnostics && diagnosticProfile != "production") "default" else profile),
            object : MethodChannel.Result {
                override fun success(result: Any?) {
                    initializing = false
                    if (closed) return
                    if (((result as? Map<*, *>)?.get("protocol") as? Number)?.toInt() != 1) {
                        notImplemented()
                        return
                    }
                    ready = true
                    handler.removeCallbacks(readyTimeout)
                    submitLoad()
                }
                override fun notImplemented() {
                    initializing = false
                    if (!closed) fail(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                        NativeBackendUnavailableException(NativeBackendUnavailableException.Reason.RuntimeUnavailable))
                }
                override fun error(code: String, message: String?, details: Any?) {
                    initializing = false
                    if (!closed) fail(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
                }
            })
    }

    private fun send(method: String, values: Map<String, Any?> = emptyMap()) {
        if (closed || !ready) return
        val submittedGeneration = generation
        channel?.invokeMethod(method, values + ("generation" to generation), object : MethodChannel.Result {
            override fun success(result: Any?) = Unit
            override fun notImplemented() {
                if (!closed && submittedGeneration == generation) fail(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                    NativeBackendUnavailableException(NativeBackendUnavailableException.Reason.RuntimeUnavailable))
            }
            override fun error(code: String, message: String?, details: Any?) {
                // Plugin messages may include the original request. Expose only a fixed error.
                if (!closed && submittedGeneration == generation) fail(PlaybackException.ERROR_CODE_UNSPECIFIED)
            }
        })
    }

    private fun fail(code: Int, cause: Throwable? = null) {
        snapshot = snapshot.copy(state = Player.STATE_IDLE,
            failure = PlaybackException("MDK Flutter playback failed", cause, code))
        changed()
    }

    override fun play(value: Boolean) { pendingLoad = pendingLoad?.plus("play" to value); send("play", mapOf("value" to value)) }
    override fun seek(positionMs: Long) {
        snapshot = snapshot.copy(positionMs = positionMs.coerceAtLeast(0))
        pendingLoad = pendingLoad?.plus("positionMs" to positionMs)
        send("seek", mapOf("positionMs" to positionMs))
    }
    override fun setSpeed(speed: Float) { this.speed = speed; send("speed", mapOf("value" to speed)) }
    override fun setVolume(volume: Float) { this.volume = volume; send("volume", mapOf("value" to volume)) }
    override fun setVideoSurface(surface: Surface?) = Unit // FVP owns its PlatformView SurfaceView.
    override fun selectTrack(type: Int, id: String?) { send("track", mapOf("type" to type, "id" to id)) }
    override fun setAudioDelayMs(delayMs: Long) = Unit // Unsupported by this FVP bridge; UI hides the control.
    override fun setSubtitleDelayMs(delayMs: Long) { subtitleDelay = delayMs; send("subtitleDelay", mapOf("ms" to delayMs)) }
    override fun snapshot(): NativeSnapshot = snapshot
    override fun stop() {
        handler.removeCallbacks(readyTimeout)
        send("stop")
        generation++
        pendingLoad = null
        snapshot = NativeSnapshot()
    }
    override fun release() {
        if (closed) return
        closed = true
        handler.removeCallbacks(readyTimeout)
        generation++
        ready = false
        pendingLoad = null
        changed = {}
        owner?.lifecycle?.removeObserver(lifecycle)
        owner = null
        val retiring = engine
        engine = null
        val retiringChannel = channel
        channel = null
        var destroyed = false
        var disposalTimeout: Runnable? = null
        fun destroy() {
            if (destroyed) return
            destroyed = true
            disposalTimeout?.let(handler::removeCallbacks)
            retiringChannel?.setMethodCallHandler(null)
            detachVideoView()
            retiring?.activityControlSurface?.detachFromActivity()
            retiring?.destroy()
        }
        val timeout = Runnable { destroy() }
        disposalTimeout = timeout
        retiringChannel?.invokeMethod("dispose", mapOf("generation" to generation), object : MethodChannel.Result {
            override fun success(result: Any?) = destroy()
            override fun error(code: String, message: String?, details: Any?) = destroy()
            override fun notImplemented() = destroy()
        }) ?: destroy()
        if (!destroyed) handler.postDelayed(timeout, 2_000)
    }

    internal companion object {
        const val READY_TIMEOUT_MS = 20_000L
    }
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.activity()
    else -> null
}

/** Accept only bounded scalar state; native error text/URLs never enter the player UI/logs. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object FvpSnapshotParser {
    fun parse(data: Map<*, *>): NativeSnapshot {
        fun timeOrNull(key: String) = (data[key] as? Number)?.takeIf {
            it.toDouble().isFinite() && it.toDouble() >= 0
        }?.toLong()?.coerceAtMost(315_576_000_000L)
        fun time(key: String) = timeOrNull(key) ?: 0L
        val position = time("positionMs")
        val duration = time("durationMs")
        val buffered = timeOrNull("bufferedPositionMs")
        val tracks = (data["tracks"] as? List<*>)?.take(256)?.mapNotNull { raw ->
            val track = raw as? Map<*, *> ?: return@mapNotNull null
            val type = (track["type"] as? Number)?.toInt()?.takeIf { it in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT) }
                ?: return@mapNotNull null
            val id = (track["id"] as? String)?.takeIf { it.length in 1..64 } ?: return@mapNotNull null
            NativeTrack(id, type, (track["label"] as? String)?.take(256), (track["language"] as? String)?.take(32),
                (track["mimeType"] as? String)?.takeIf { it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")) }
                    ?: when(type) { C.TRACK_TYPE_AUDIO -> "audio/unknown"; C.TRACK_TYPE_TEXT -> "text/x-unknown"; else -> "video/unknown" },
                channels = (track["channels"] as? Number)?.toInt()?.takeIf { it in 1..32 } ?: androidx.media3.common.Format.NO_VALUE,
                selected = track["selected"] == true)
        }.orEmpty()
        val error = data["error"] as? Map<*, *>
        val state = when(data["state"]) { "ready" -> Player.STATE_READY; "buffering" -> Player.STATE_BUFFERING; "ended" -> Player.STATE_ENDED; else -> Player.STATE_IDLE }
        fun dimension(key: String) = (data[key] as? Number)?.toDouble()
            ?.takeIf { it.isFinite() && it in 1.0..16384.0 }?.toInt() ?: 0
        val width = dimension("width")
        val height = dimension("height")
        val rate = (data["sourceFps"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 1.0..240.0 }
        return NativeSnapshot(positionMs = position, durationMs = duration, bufferedPositionMs = (buffered ?: position).coerceAtLeast(position),
            state = state, videoSize = if (width > 0 && height > 0) VideoSize(width, height) else VideoSize.UNKNOWN,
            tracks = tracks, failure = error?.let { PlaybackException("MDK Flutter playback failed", null, PlaybackException.ERROR_CODE_DECODING_FAILED) },
            runtimeStats = EngineRuntimeStats(sourceFrameRate = rate,
                videoCodec = safeRuntimeIdentifier(data["videoCodec"] as? String),
                videoOutput = (data["videoOutput"] as? String)?.takeIf { it == "SurfaceView" },
                cacheAheadMs = buffered?.let { (it - position).coerceAtLeast(0) },
                pausedForCache = when (state) {
                    Player.STATE_BUFFERING -> true
                    Player.STATE_READY, Player.STATE_ENDED -> false
                    else -> null
                }))
    }
}
