package com.novum.tv.core.player

import android.media.MediaCodecList
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Resolves only the decoder that actually initialized, without probing codecs on the UI thread. */
internal class VideoDecoderClassification(
    private val onResult: (String, VideoDecoderMode?) -> Unit,
) {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = LinkedHashMap<String, VideoDecoderMode?>(MAX_NAMES, 0.75f, true)
    private val pending = mutableSetOf<String>()
    private var worker: ExecutorService? = null
    @Volatile private var closed = false

    /** [decoderName] must be the sanitized name from the decoder-initialized callback. */
    fun resolve(decoderName: String) {
        if (closed) return
        knownVideoDecoderMode(decoderName)?.let { mode ->
            deliver(decoderName, mode)
            return
        }
        if (Build.VERSION.SDK_INT < 29) {
            // Earlier Android versions do not expose authoritative classification flags.
            deliver(decoderName, null)
            return
        }

        var cached = false
        var cachedMode: VideoDecoderMode? = null
        var saturated = false
        synchronized(lock) {
            if (closed) return
            if (cache.containsKey(decoderName)) {
                cached = true
                cachedMode = cache[decoderName]
            } else if (decoderName !in pending) {
                if (pending.size >= MAX_NAMES) {
                    saturated = true
                } else {
                    pending += decoderName
                    val executor = worker ?: Executors.newSingleThreadExecutor { task ->
                        Thread(task, "NovumVideoDecoderInfo").apply { isDaemon = true }
                    }.also { worker = it }
                    try {
                        executor.execute { classify(decoderName) }
                    } catch (_: RejectedExecutionException) {
                        pending -= decoderName
                        saturated = true
                    }
                }
            }
        }
        if (cached) deliver(decoderName, cachedMode)
        else if (saturated) deliver(decoderName, null)
    }

    private fun classify(decoderName: String) {
        if (closed || Build.VERSION.SDK_INT < 29) return
        val mode = try {
            val info = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                .asSequence().take(MAX_PLATFORM_CODECS)
                .firstOrNull { !it.isEncoder && it.name == decoderName }
            info?.let {
                platformVideoDecoderMode(Build.VERSION.SDK_INT, it.isHardwareAccelerated, it.isSoftwareOnly)
            }
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        }
        synchronized(lock) {
            pending -= decoderName
            if (closed) return
            cache[decoderName] = mode
            if (cache.size > MAX_NAMES) cache.remove(cache.keys.first())
        }
        deliver(decoderName, mode)
    }

    /** Results always arrive on the main looper and are suppressed after [close]. */
    private fun deliver(decoderName: String, mode: VideoDecoderMode?) {
        if (closed) return
        val result = Runnable { if (!closed) onResult(decoderName, mode) }
        if (Looper.myLooper() == mainHandler.looper) result.run() else mainHandler.post(result)
    }

    fun close() {
        val executor = synchronized(lock) {
            if (closed) return
            closed = true
            cache.clear()
            pending.clear()
            worker.also { worker = null }
        }
        mainHandler.removeCallbacksAndMessages(null)
        executor?.shutdownNow()
    }

    private companion object {
        const val MAX_NAMES = 32
        const val MAX_PLATFORM_CODECS = 1_024
    }
}

internal fun knownVideoDecoderMode(decoderName: String): VideoDecoderMode? =
    if (decoderName.startsWith("ffmpeg-", ignoreCase = true)) VideoDecoderMode.Software else null

/** Reject unavailable or contradictory flags instead of deriving hardware from a decoder name. */
internal fun platformVideoDecoderMode(
    sdkInt: Int,
    hardwareAccelerated: Boolean,
    softwareOnly: Boolean,
): VideoDecoderMode? = when {
    sdkInt < 29 || hardwareAccelerated == softwareOnly -> null
    hardwareAccelerated -> VideoDecoderMode.Hardware
    else -> VideoDecoderMode.Software
}
