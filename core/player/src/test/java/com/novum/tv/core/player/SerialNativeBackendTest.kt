package com.novum.tv.core.player

import android.net.Uri
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SerialNativeBackendTest {
    @Test fun blockedConstructionNeverBlocksControlsOrReleaseAndCannotLoadAfterRetirement() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend()
        val serial = SerialNativeBackend(worker, now = { 1 }) {
            entered.countDown()
            assertTrue(unblock.await(5, TimeUnit.SECONDS))
            native
        }
        try {
            serial.load(item(), { it }, 123, true)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withoutWaitingForNative {
                assertEquals(123L, serial.snapshot().positionMs)
                serial.play(false)
                serial.seek(5_000)
                serial.setVideoSurface(null)
                serial.release()
                assertEquals(NativeSnapshot(), serial.snapshot())
            }
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
        assertEquals(0, native.loads.get())
        assertEquals(1, native.releases.get())
        assertTrue(native.threads.all { it == "test-mpv-native" })
    }

    @Test fun stalledSnapshotKeepsCachedStateResponsiveCoalescesPollingAndDiscardsRetiredResult() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val clock = AtomicLong(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot(positionMs = 999) }
        }
        val serial = SerialNativeBackend(worker, now = clock::get) { native }
        val changes = AtomicInteger()
        serial.changed = { changes.incrementAndGet() }
        try {
            serial.load(item(), { it }, 123, true)
            idle(worker)
            serial.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withoutWaitingForNative {
                repeat(1_000) { serial.snapshot() }
                // Even requests outside the polling interval coalesce behind the active sample.
                clock.set(700)
                repeat(1_000) { serial.snapshot(); serial.seek(it.toLong()) }
                assertEquals(123L, serial.snapshot().positionMs)
                serial.release()
            }
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
        assertEquals(1, native.samples.get())
        assertEquals(0, changes.get())
        assertEquals(NativeSnapshot(), serial.snapshot())
        assertEquals(1, native.releases.get())
    }

    @Test fun sampleTimeoutBecomesPlaybackFailureWhileReleaseStaysResponsive() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val clock = AtomicLong(10)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot(positionMs = 9_999) }
        }
        val serial = SerialNativeBackend(worker, now = clock::get) { native }
        try {
            serial.load(item(), { it }, 123, true)
            idle(worker)
            serial.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            clock.addAndGet(5_001)
            withoutWaitingForNative {
                val failure = serial.snapshot()
                assertEquals(Player.STATE_IDLE, failure.state)
                assertEquals(PlaybackException.ERROR_CODE_DECODING_FAILED, failure.failure?.errorCode)
                assertEquals(EngineRuntimeStats.EMPTY, failure.runtimeStats)
                serial.release()
            }
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
        assertEquals(1, native.releases.get())
    }

    @Test fun replacementConstructionCannotOvertakeOldNativeRelease() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val order = CopyOnWriteArrayList<String>()
        val oldNative = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot() }
            onRelease = { order += "old-release" }
        }
        val newNative = FakeBackend().apply { onLoad = { order += "new-load" } }
        val old = SerialNativeBackend(worker, now = { 1 }) { oldNative }
        val next = SerialNativeBackend(worker, now = { 1 }) { order += "new-create"; newNative }
        try {
            old.load(item(), { it }, 0, true)
            idle(worker)
            old.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withoutWaitingForNative { old.release(); next.load(item(), { it }, 22, true) }
            assertTrue(order.isEmpty())
            unblock.countDown()
            idle(worker)
            assertEquals(listOf("old-release", "new-create", "new-load"), order.toList())
        } finally { old.release(); next.release(); unblock.countDown() }
        idle(worker)
        assertEquals(1, oldNative.releases.get())
        assertEquals(1, newNative.releases.get())
    }

    @Test fun repeatedUnstartedSessionsDoNotAccumulateBehindStuckNativeHandle() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot() }
        }
        val old = SerialNativeBackend(worker, now = { 1 }) { native }
        val creations = AtomicInteger()
        try {
            old.load(item(), { it }, 0, true)
            idle(worker)
            old.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withoutWaitingForNative {
                repeat(100) {
                    val retired = SerialNativeBackend(worker, now = { 1 }) { creations.incrementAndGet(); FakeBackend() }
                    retired.load(item(), { it }, 0, true)
                    retired.release()
                }
                assertEquals(0, worker.queue.size)
            }
        } finally { old.release(); unblock.countDown() }
        idle(worker)
        assertEquals(0, creations.get())
    }

    @Test fun newSessionWaitingBehindBlockedHandleFailsWithoutConstructingAnotherHandle() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot() }
        }
        val clock = AtomicLong(10)
        val old = SerialNativeBackend(worker, now = clock::get) { native }
        val creations = AtomicInteger()
        val next = SerialNativeBackend(worker, now = clock::get) { creations.incrementAndGet(); FakeBackend() }
        try {
            old.load(item(), { it }, 0, true)
            idle(worker)
            old.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            next.load(item(), { it }, 0, true)
            clock.addAndGet(5_001)
            withoutWaitingForNative {
                assertEquals(PlaybackException.ERROR_CODE_DECODING_FAILED, next.snapshot().failure?.errorCode)
                assertEquals(0, worker.queue.size)
            }
        } finally { old.release(); next.release(); unblock.countDown() }
        idle(worker)
        assertEquals(0, creations.get())
    }

    @Test fun nativeEventCallbackOnlyQueuesAndRetiredCallbacksNeverReachNative() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot() }
        }
        var dispatch: ((() -> Unit) -> Unit)? = null
        val serial = SerialNativeBackend(worker, now = { 1 }) { event -> dispatch = event; native }
        val events = AtomicInteger()
        try {
            serial.load(item(), { it }, 0, true)
            idle(worker)
            serial.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withoutWaitingForNative {
                // Simulates event_thread holding MPVLib's observer lock during the callback.
                synchronized(native) { dispatch!! { events.incrementAndGet() } }
                serial.release()
                dispatch!! { events.incrementAndGet() }
            }
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
        assertEquals(0, events.get())
    }

    @Test fun previousMediaSampleCannotOverwriteLoadOrStopState() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot(positionMs = 9_999, state = Player.STATE_READY) }
        }
        val serial = SerialNativeBackend(worker, now = { 1 }) { native }
        try {
            serial.load(item(), { it }, 0, true)
            idle(worker)
            serial.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            serial.load(item(), { it }, 456, false)
            serial.stop()
            unblock.countDown()
            idle(worker)
            assertEquals(456L, serial.snapshot().positionMs)
            assertEquals(Player.STATE_IDLE, serial.snapshot().state)
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
    }

    @Test fun unavailableNativeLibraryIsReportedAsynchronouslyAndDoesNotEscapeToUi() = withWorker { worker ->
        val serial = SerialNativeBackend(worker, now = { 1 }) { throw UnsatisfiedLinkError("test unavailable native ABI") }
        try {
            withoutWaitingForNative { serial.load(item(), { it }, 0, true) }
            idle(worker)
            assertEquals(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, serial.snapshot().failure?.errorCode)
        } finally { serial.release() }
    }

    @Test fun uiPollingDoesNotCreateFeedbackLoopOfSynchronousSamples() = withWorker { worker ->
        val clock = AtomicLong(10)
        val native = FakeBackend()
        val serial = SerialNativeBackend(worker, now = clock::get) { native }
        try {
            serial.load(item(), { it }, 0, true)
            idle(worker)
            serial.changed = { serial.snapshot() }
            serial.snapshot()
            idle(worker)
            repeat(100) { serial.snapshot() }
            idle(worker)
            assertEquals(1, native.samples.get())
            clock.addAndGet(500)
            serial.snapshot()
            idle(worker)
            assertEquals(2, native.samples.get())
        } finally { serial.release() }
        idle(worker)
    }

    @Test fun surfaceDetachAndAttachRemainOrderedEvenWhenTheSameJavaSurfaceIsReused() = withWorker { worker ->
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val native = FakeBackend().apply {
            read = { entered.countDown(); assertTrue(unblock.await(5, TimeUnit.SECONDS)); NativeSnapshot() }
        }
        val serial = SerialNativeBackend(worker, now = { 1 }) { native }
        try {
            serial.load(item(), { it }, 0, true)
            idle(worker)
            serial.snapshot()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            // Null is enough to prove no identity-key coalescing; the real native tests
            // exercise a valid holder through destroy/recreate on both Android targets.
            serial.setVideoSurface(null)
            serial.setVideoSurface(null)
            unblock.countDown()
            idle(worker)
            assertEquals(2, native.surfaces.size)
        } finally { serial.release(); unblock.countDown() }
        idle(worker)
    }

    private fun item() = MediaItem.fromUri("https://fixture.invalid/video.mkv")
    private fun idle(worker: ThreadPoolExecutor) { worker.submit {}.get(3, TimeUnit.SECONDS) }

    private fun withoutWaitingForNative(block: () -> Unit) {
        val controls = Executors.newSingleThreadExecutor()
        try { controls.submit(block).get(750, TimeUnit.MILLISECONDS) }
        finally { controls.shutdownNow() }
    }

    private fun withWorker(block: (ThreadPoolExecutor) -> Unit) {
        val worker = ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, ArrayBlockingQueue(32),
            { task -> Thread(task, "test-mpv-native").apply { isDaemon = true } })
        try { block(worker) }
        finally { worker.shutdownNow(); assertTrue("Test native worker must retire", worker.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    private class FakeBackend : NativeBackend {
        override var changed: () -> Unit = {}
        val threads = CopyOnWriteArrayList<String>()
        val loads = AtomicInteger()
        val releases = AtomicInteger()
        val samples = AtomicInteger()
        val surfaces = CopyOnWriteArrayList<String>()
        var read: () -> NativeSnapshot = { NativeSnapshot(state = Player.STATE_READY) }
        var onRelease: () -> Unit = {}
        var onLoad: () -> Unit = {}
        private fun call() { threads += Thread.currentThread().name }
        override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) { call(); loads.incrementAndGet(); onLoad() }
        override fun play(value: Boolean) = call()
        override fun seek(positionMs: Long) = call()
        override fun setSpeed(speed: Float) = call()
        override fun setVolume(volume: Float) = call()
        override fun setVideoSurface(surface: Surface?) { call(); surfaces += if (surface == null) "detach" else "attach" }
        override fun selectTrack(type: Int, id: String?) = call()
        override fun setAudioDelayMs(delayMs: Long) = call()
        override fun setSubtitleDelayMs(delayMs: Long) = call()
        override fun snapshot(): NativeSnapshot { call(); samples.incrementAndGet(); return read() }
        override fun stop() = call()
        override fun release() { call(); releases.incrementAndGet(); onRelease() }
    }
}
