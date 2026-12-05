package com.novum.tv.core.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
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
    val diagnostics = NativeCallDiagnostics()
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
    private val diagnostics: NativeCallDiagnostics = NativeCallDiagnostics(),
    private val create: (dispatchEvent: (() -> Unit) -> Unit) -> NativeBackend,
) : NativeBackend {
    @Volatile override var changed: () -> Unit = {}
    @Volatile private var closed = false
    @Volatile private var failed = false
    @Volatile private var cached = NativeSnapshot()
    private val lock = Any()
    private data class Call(val operation: NativeCallOperation, val key: String?, val action: () -> Unit)
    private class ActiveCall(val operation: NativeCallOperation, val started: Long) {
        @Volatile var finished = false
    }
    private val diagnosticOwner = Any()
    private val pending = ArrayDeque<Call>()
    private var scheduled = false
    private var running = false
    private var samplePending = false
    private var requestedSampleAt: Long? = null
    private var waitingSince: Long? = null
    private var activeCall: ActiveCall? = null
    private var mediaRevision = 0L
    private class RetireAck(val action: () -> Unit)
    // Not part of pending: release/failure may discard commands, never ownership acknowledgments.
    private val retireAcks = mutableSetOf<RetireAck>()
    // Access only from worker. No lock is held while calling any delegate/JNI method.
    private var delegate: NativeBackend? = null
    private val drain = Runnable { drainCalls() }

    override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
        synchronized(lock) {
            if (closed || failed) return
            mediaRevision++
            cached = NativeSnapshot(positionMs = positionMs, state = Player.STATE_BUFFERING)
        }
        enqueue(NativeCallOperation.Load, "load") { backend().load(item, route, positionMs, play) }
    }
    override fun play(value: Boolean) = enqueue(NativeCallOperation.Play, "play") { backend().play(value) }
    override fun seek(positionMs: Long) = enqueue(NativeCallOperation.Seek, "seek") { backend().seek(positionMs) }
    override fun setSpeed(speed: Float) = enqueue(NativeCallOperation.Speed, "speed") { backend().setSpeed(speed) }
    override fun setVolume(volume: Float) = enqueue(NativeCallOperation.Volume, "volume") { backend().setVolume(volume) }
    // A destroyed/recreated SurfaceHolder may reuse the same Surface Java identity. Keep
    // detach then attach ordering; coalescing those calls can preserve a dead native binding.
    override fun setVideoSurface(surface: Surface?) = enqueue(NativeCallOperation.Surface, null) {
        backend().setVideoSurface(surface?.takeIf { it.isValid })
    }
    override fun setSurfaceSize(width: Int, height: Int) = enqueue(NativeCallOperation.SurfaceSize, "surface-size") { backend().setSurfaceSize(width, height) }
    override fun setDirectRenderingTargets(targets: DirectRenderingTargets) = enqueue(NativeCallOperation.DirectTargets, null) {
        backend().setDirectRenderingTargets(targets)
    }
    override fun setDirectVideoScaleMode(mode: DirectVideoScaleMode) = enqueue(NativeCallOperation.DirectScale, "direct-scale") {
        backend().setDirectVideoScaleMode(mode)
    }
    override fun retireDirectRenderingTargets(generation: Long, onRetired: () -> Unit) {
        val ack = RetireAck(onRetired)
        synchronized(lock) {
            retireAcks += ack
            if (!closed && !failed) {
                // Preserve ordering with target attachment, and never construct a core merely to retire it.
                if (pending.size >= 32) failLocked(unavailableFailure(
                    NativeBackendUnavailableException.Reason.QueueFull, operation = NativeCallOperation.DirectRetire.label,
                )) else pending.addLast(Call(NativeCallOperation.DirectRetire, null) {
                    val native = delegate
                    if (native == null) completeAck(ack)
                    else native.retireDirectRenderingTargets(generation) { completeAck(ack) }
                })
            }
            scheduleLocked()
        }
    }
    override fun selectTrack(type: Int, id: String?) = enqueue(NativeCallOperation.Track, "track-$type") { backend().selectTrack(type, id) }
    override fun setAudioDelayMs(delayMs: Long) = enqueue(NativeCallOperation.AudioDelay, "audio-delay") { backend().setAudioDelayMs(delayMs) }
    override fun setSubtitleDelayMs(delayMs: Long) = enqueue(NativeCallOperation.SubtitleDelay, "subtitle-delay") { backend().setSubtitleDelayMs(delayMs) }
    override fun setHighQuality(enabled: Boolean) = enqueue(NativeCallOperation.Quality, "quality") { backend().setHighQuality(enabled) }
    override fun setSubtitleStyle(sizeLevel: Int, weightLevel: Int, offsetLevel: Int) = enqueue(NativeCallOperation.SubtitleStyle, "subtitle-style") {
        backend().setSubtitleStyle(sizeLevel, weightLevel, offsetLevel)
    }

    override fun snapshot(): NativeSnapshot {
        if (closed) return NativeSnapshot()
        val timeout = synchronized(lock) {
            val active = activeCall
            val started = if (active != null) active.started.takeUnless { active.finished } else waitingSince
            if (!failed && started != null && now() - started >= callTimeoutMs && active?.finished != true) {
                val label = diagnostics.label(diagnosticOwner, waiting = active == null)
                    ?: active?.operation?.label
                unavailableFailure(NativeBackendUnavailableException.Reason.Timeout, operation = label)
                    .takeIf { failLocked(it) }
            } else null
        }
        if (timeout != null) {
            val reason = timeout.cause as NativeBackendUnavailableException
            Log.w("NovumMpvWorker", "Native timeout operation=${reason.operation}")
            changed()
        }
        requestSample(force = false)
        return cached
    }

    override fun stop() {
        synchronized(lock) {
            if (closed || failed) return
            mediaRevision++
            cached = NativeSnapshot(positionMs = cached.positionMs)
        }
        enqueue(NativeCallOperation.Stop, "load") { delegate?.stop() }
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
            if (!running && delegate == null && retireAcks.isEmpty() && scheduled && worker.remove(drain)) {
                scheduled = false
                waitingSince = null
            } else if (!running) {
                scheduleLocked()
            }
        }
    }

    private fun backend(): NativeBackend = delegate ?: diagnostics.step(NativeCallStep.Create) { create { event -> enqueue(NativeCallOperation.Event, null, event) } }.also { native ->
        delegate = native
        // Construction itself may have been blocked while UI retired this generation.
        check(!closed && !failed) { "MPV generation has retired" }
        native.changed = { requestSample(force = true) }
    }

    private fun enqueue(operation: NativeCallOperation, key: String?, action: () -> Unit) {
        synchronized(lock) {
            if (closed || failed) return
            if (key != null) pending.removeAll { it.key == key }
            if (pending.size >= 32) {
                failLocked(unavailableFailure(NativeBackendUnavailableException.Reason.QueueFull,
                    operation = operation.label))
                return
            }
            pending.addLast(Call(operation, key, action))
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
            failLocked(unavailableFailure(NativeBackendUnavailableException.Reason.WorkerUnavailable, error,
                operation = pending.peekFirst()?.operation?.label))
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
                        Call(NativeCallOperation.Snapshot, null) { sample() }
                    } else null
                } ?: return
                val active = ActiveCall(call.operation, now())
                val token = synchronized(lock) {
                    activeCall = active
                    diagnostics.begin(diagnosticOwner, call.operation)
                }
                try { call.action() }
                catch (error: NativeBackendUnavailableException) {
                    fail(PlaybackException(error.message, error, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK))
                }
                catch (error: LinkageError) {
                    fail(PlaybackException("The selected native engine is unavailable for this ABI", error, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
                } catch (error: Exception) {
                    fail(PlaybackException("MPV native operation failed", error, PlaybackException.ERROR_CODE_DECODING_FAILED))
                } finally {
                    // Publish completion before contending for the UI lock. A watchdog that
                    // wins that lock must not time out an operation that has already returned.
                    active.finished = true
                    synchronized(lock) {
                        if (activeCall === active) activeCall = null
                        diagnostics.end(token)
                    }
                }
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
                val token = diagnostics.begin(diagnosticOwner, NativeCallOperation.Release)
                var detached = false
                try { retire.release(); detached = true }
                catch (error: Throwable) { Log.w("NovumMpvWorker", "Native retirement failed; retaining rendering targets", error) }
                finally { diagnostics.end(token) }
                if (detached) delegate = null
                synchronized(lock) { running = false }
                // A failed detach cannot safely transfer SurfaceTexture ownership to UI.
                if (detached) completeAllAcks()
            } else {
                val safeToAcknowledge = synchronized(lock) { (closed || failed) && delegate == null && !running }
                if (safeToAcknowledge) completeAllAcks()
            }
        }
    }

    private fun completeAck(ack: RetireAck) {
        val removed = synchronized(lock) { retireAcks.remove(ack) }
        if (removed) runCatching(ack.action)
    }

    private fun completeAllAcks() {
        val callbacks = synchronized(lock) { retireAcks.toList().also { retireAcks.clear() } }
        callbacks.forEach { runCatching(it.action) }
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

    private fun unavailableFailure(
        reason: NativeBackendUnavailableException.Reason,
        cause: Throwable? = null,
        operation: String? = null,
    ): PlaybackException {
        val unavailable = NativeBackendUnavailableException(reason, cause, operation)
        return PlaybackException(unavailable.message, unavailable, PlaybackException.ERROR_CODE_TIMEOUT)
    }

    private fun failLocked(error: PlaybackException): Boolean {
        if (closed || failed) return false
        failed = true
        cached = cached.copy(state = Player.STATE_IDLE, failure = error, runtimeStats = EngineRuntimeStats.EMPTY)
        pending.clear()
        samplePending = false
        // If queued behind a blocked native generation, discard all work for this unstarted one.
        if (!running && delegate == null && retireAcks.isEmpty() && scheduled && worker.remove(drain)) {
            scheduled = false
            waitingSince = null
        }
        return true
    }
}
