package com.novum.tv.core.player

import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The pinned MPV JNI owns one process-wide handle, so generations share one worker. */
internal object MpvNativeCalls {
    val worker = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32),
        { work -> Thread(work, "Novum-mpv-calls").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }
}

/**
 * Keeps synchronous native calls off the application looper, including construction and release.
 * The immutable snapshot is the only state read by controls. A stuck native call is not safely
 * interruptible; report a failure while keeping UI exit/another engine available. Never start a
 * second worker against MPV's global JNI handle to try to work around that blocked call.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SerialNativeBackend(
    private val worker: ThreadPoolExecutor = MpvNativeCalls.worker,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val callTimeoutMs: Long = 5_000,
    private val create: (dispatchEvent: (() -> Unit) -> Unit) -> NativeBackend,
) : NativeBackend {
    @Volatile override var changed: () -> Unit = {}
    @Volatile private var closed = false
    @Volatile private var failed = false
    @Volatile private var cached = NativeSnapshot()
    private val lock = Any()
    private data class Call(val key: String?, val action: () -> Unit)
    private val pending = ArrayDeque<Call>()
    private var scheduled = false
    private var running = false
    private var samplePending = false
    private var requestedSampleAt: Long? = null
    private var waitingSince: Long? = null
    private var activeSince: Long? = null
    private var mediaRevision = 0L
    // Access only from worker. No lock is held while calling any delegate/JNI method.
    private var delegate: NativeBackend? = null
    private val drain = Runnable { drainCalls() }

    override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
        synchronized(lock) {
            if (closed || failed) return
            mediaRevision++
            cached = NativeSnapshot(positionMs = positionMs, state = Player.STATE_BUFFERING)
        }
        enqueue("load") { backend().load(item, route, positionMs, play) }
    }
    override fun play(value: Boolean) = enqueue("play") { backend().play(value) }
    override fun seek(positionMs: Long) = enqueue("seek") { backend().seek(positionMs) }
    override fun setSpeed(speed: Float) = enqueue("speed") { backend().setSpeed(speed) }
    override fun setVolume(volume: Float) = enqueue("volume") { backend().setVolume(volume) }
    // A destroyed/recreated SurfaceHolder may reuse the same Surface Java identity. Keep
    // detach then attach ordering; coalescing those calls can preserve a dead native binding.
    override fun setVideoSurface(surface: Surface?) = enqueue(null) {
        backend().setVideoSurface(surface?.takeIf { it.isValid })
    }
    override fun setSurfaceSize(width: Int, height: Int) = enqueue("surface-size") { backend().setSurfaceSize(width, height) }
    override fun selectTrack(type: Int, id: String?) = enqueue("track-$type") { backend().selectTrack(type, id) }
    override fun setAudioDelayMs(delayMs: Long) = enqueue("audio-delay") { backend().setAudioDelayMs(delayMs) }
    override fun setSubtitleDelayMs(delayMs: Long) = enqueue("subtitle-delay") { backend().setSubtitleDelayMs(delayMs) }
    override fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) = enqueue("subtitle-style") {
        backend().setSubtitleStyle(sizeLevel, weightLevel, offsetLevel)
    }

    override fun snapshot(): NativeSnapshot {
        if (closed) return NativeSnapshot()
        val stalled = synchronized(lock) {
            val started = activeSince ?: waitingSince
            !failed && started != null && now() - started >= callTimeoutMs
        }
        if (stalled) fail(PlaybackException("MPV native operation timed out", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
        requestSample(force = false)
        return cached
    }

    override fun stop() {
        synchronized(lock) {
            if (closed || failed) return
            mediaRevision++
            cached = NativeSnapshot(positionMs = cached.positionMs)
        }
        enqueue("load") { delegate?.stop() }
    }

    override fun release() {
        synchronized(lock) {
            if (closed) return
            closed = true
            changed = {}
            cached = NativeSnapshot()
            pending.clear()
            samplePending = false
            // A pending unstarted generation has no resource to destroy. Removing its work
            // prevents repeated switch/exit from filling the queue behind a stuck generation.
            if (!running && delegate == null && scheduled && worker.remove(drain)) {
                scheduled = false
                waitingSince = null
            } else if (!running) {
                scheduleLocked()
            }
        }
    }

    private fun backend(): NativeBackend = delegate ?: create { event -> enqueue(null, event) }.also { native ->
        delegate = native
        // Construction itself may have been blocked while UI retired this generation.
        check(!closed && !failed) { "MPV generation has retired" }
        native.changed = { requestSample(force = true) }
    }

    private fun enqueue(key: String?, action: () -> Unit) {
        synchronized(lock) {
            if (closed || failed) return
            if (key != null) pending.removeAll { it.key == key }
            if (pending.size >= 32) {
                failLocked(PlaybackException("MPV command queue is full", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
                return
            }
            pending.addLast(Call(key, action))
            scheduleLocked()
        }
    }

    private fun requestSample(force: Boolean) {
        synchronized(lock) {
            if (closed || failed) return
            val time = now()
            val previous = requestedSampleAt
            if (samplePending || !force && previous != null && time >= previous && time - previous < 500) return
            requestedSampleAt = time
            samplePending = true
            scheduleLocked()
        }
    }

    private fun scheduleLocked() {
        if (scheduled || running) return
        scheduled = true
        waitingSince = now()
        try { worker.execute(drain) }
        catch (error: java.util.concurrent.RejectedExecutionException) {
            scheduled = false
            waitingSince = null
            failLocked(PlaybackException("MPV worker is unavailable", error, PlaybackException.ERROR_CODE_DECODING_FAILED))
        }
    }

    private fun drainCalls() {
        synchronized(lock) { scheduled = false; running = true; waitingSince = null }
        try {
            // A bounded batch lets a replacement generation retire the old global handle.
            repeat(32) {
                val call = synchronized(lock) {
                    if (closed || failed) null
                    else pending.pollFirst() ?: if (samplePending) {
                        samplePending = false
                        Call(null) { sample() }
                    } else null
                } ?: return
                synchronized(lock) { activeSince = now() }
                try { call.action() }
                catch (error: LinkageError) {
                    fail(PlaybackException("The selected native engine is unavailable for this ABI", error, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
                } catch (error: Exception) {
                    fail(PlaybackException("MPV native operation failed", error, PlaybackException.ERROR_CODE_DECODING_FAILED))
                } finally { synchronized(lock) { activeSince = null } }
            }
        } finally {
            val retire = synchronized(lock) {
                if (closed || failed) {
                    pending.clear()
                    samplePending = false
                    delegate.also { if (it == null) running = false }
                } else {
                    // Idle publication and retirement ownership must be atomic: release()
                    // after this lock sees running=false and queues its own cleanup task.
                    running = false
                    if (pending.isNotEmpty() || samplePending) scheduleLocked()
                    null
                }
            }
            if (retire != null) {
                // This also handles release while construction/sampling was blocked. UI never
                // joins this worker, and a new MPV construction cannot overtake destruction.
                retire.changed = {}
                runCatching { retire.release() }
                delegate = null
                synchronized(lock) { running = false }
            }
        }
    }

    private fun sample() {
        val revision = synchronized(lock) { mediaRevision }
        val value = delegate?.snapshot() ?: return
        val publish = synchronized(lock) {
            if (closed || failed || mediaRevision != revision) false
            else { cached = value; true }
        }
        if (publish) changed()
    }

    private fun fail(error: PlaybackException) {
        val notify = synchronized(lock) { failLocked(error) }
        if (notify) changed()
    }

    private fun failLocked(error: PlaybackException): Boolean {
        if (closed || failed) return false
        failed = true
        cached = cached.copy(state = Player.STATE_IDLE, failure = error, runtimeStats = EngineRuntimeStats.EMPTY)
        pending.clear()
        samplePending = false
        // If queued behind a blocked native generation, discard all work for this unstarted one.
        if (!running && delegate == null && scheduled && worker.remove(drain)) {
            scheduled = false
            waitingSince = null
        }
        return true
    }
}
