package com.novum.tv.core.player

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.PixelCopy
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `is`.xyz.mpv.MPVLib
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real PlayerEngineFactory -> NativePlayerEngine -> NativeMediaProxy -> DirectRenderingView.
 * Run ONE named method per fresh process with -e novumMpvProductionDirectCase <method>.
 * The pinned 4K Main10 SDR fixture has solid colors and NO AUDIO. These are functional route,
 * subtitle and ownership checks; they establish no speed, throughput, A/V-sync or HDR claim.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MpvProductionDirectTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val main = Handler(Looper.getMainLooper())
    private val measurements = mutableListOf<String>()
    private var deadline = 0L
    private var nativeStalled = false
    private var lastProbe = "none"
    private lateinit var evidence: File

    @Test(timeout = 90_000)
    fun productionDirectRendersSeeksAndSubtitles() = exercise("productionDirectRendersSeeksAndSubtitles") { host ->
        awaitColor(host, Color.GREEN, "green-initial")
        verifyProduction(host)
        awaitOverlay(host, visible = true, label = "green-osd-on")
        setSubtitles(host, false)
        awaitOverlay(host, visible = false, label = "green-osd-off")
        setSubtitles(host, true)
        awaitOverlay(host, visible = true, label = "green-osd-restored")
        pauseRed(host)
        val paused = nativeRead("time-pos") { checkNotNull(MPVLib.getPropertyDouble("time-pos")) }
        SystemClock.sleep(350)
        val later = nativeRead("time-pos") { checkNotNull(MPVLib.getPropertyDouble("time-pos")) }
        assertTrue("Paused native clock must remain still", abs(later - paused) < 0.06)
        resumeBlue(host)
    }

    @Test(timeout = 90_000)
    fun productionDirectRecoversVideoSurface() = exercise("productionDirectRecoversVideoSurface") { host ->
        awaitColor(host, Color.GREEN, "green-before-video-recreate")
        verifyProduction(host)
        pauseRed(host)
        val old = onMain { checkNotNull(host.engine!!.directRenderingSnapshot()) }
        val texture = onMain { host.direct.overlay.surfaceTexture }
        val creations = host.videoCreated.get()
        val destructions = host.videoDestroyed.get()
        onMain { host.direct.video.visibility = View.GONE }
        await(host, "real video Surface destruction", 4_000) { host.videoDestroyed.get() > destructions }
        onMain { host.direct.video.visibility = View.VISIBLE }
        awaitActive(host, afterGeneration = old.generation)
        assertTrue("A replacement video Surface must be created", host.videoCreated.get() > creations)
        assertSame("Video recreation must preserve the production OSD texture", texture,
            onMain { host.direct.overlay.surfaceTexture })
        awaitColor(host, Color.RED, "red-video-restored")
        awaitOverlay(host, visible = true, label = "red-video-osd-restored")
        resumeBlue(host)
    }

    @Test(timeout = 90_000)
    fun productionDirectRecoversOsdSurface() = exercise("productionDirectRecoversOsdSurface") { host ->
        awaitColor(host, Color.GREEN, "green-before-osd-recreate")
        verifyProduction(host)
        awaitOverlay(host, visible = true, label = "green-before-osd-detach")
        pauseRed(host)
        val old = onMain { checkNotNull(host.engine!!.directRenderingSnapshot()) }
        val texture = checkNotNull(onMain { host.direct.overlay.surfaceTexture })
        val destructions = host.videoDestroyed.get()
        onMain { host.detachOverlay() }
        await(host, "real TextureView detach", 4_000) { onMain { !host.direct.overlay.isAvailable } }
        onMain { host.restoreOverlay() }
        awaitActive(host, afterGeneration = old.generation)
        val replacement = onMain { host.direct.overlay.surfaceTexture }
        assertNotNull("Replacement OSD texture must exist", replacement)
        assertNotSame("OSD recovery must use a new real SurfaceTexture", texture, replacement)
        assertEquals("OSD recreation must preserve the video Surface", destructions, host.videoDestroyed.get())
        if (Build.VERSION.SDK_INT >= 26) {
            await(host, "old OSD texture retired after native detach", 4_000) { onMain { texture.isReleased } }
        }
        awaitColor(host, Color.RED, "red-osd-restored-video")
        awaitOverlay(host, visible = true, label = "red-osd-restored")
        setSubtitles(host, false)
        awaitOverlay(host, visible = false, label = "red-restored-osd-off")
        setSubtitles(host, true)
        awaitOverlay(host, visible = true, label = "red-restored-osd-on")
        resumeBlue(host)
    }

    private fun exercise(case: String, action: (MpvProductionDirectActivity) -> Unit) {
        assertEquals("Choose one production case explicitly, in a fresh test process", case,
            InstrumentationRegistry.getArguments().getString("novumMpvProductionDirectCase"))
        assertTrue("Never run this native lifecycle matrix in one process", processUsed.compareAndSet(false, true))
        deadline = SystemClock.elapsedRealtime() + 70_000
        val started = SystemClock.elapsedRealtime()
        evidence = File(instrumentation.context.filesDir, "mpv-production-direct-$case").apply {
            check(mkdirs() || isDirectory)
        }
        val fixture = instrumentation.context.assets.open("mpv-direct/hevc-main10-4k-color-seek.mp4").use { it.readBytes() }
        assertEquals("The ignored injected fixture must retain its fixed byte length", 294985, fixture.size)
        assertEquals("Fixture SHA-256", "08ef7d213ca3982ab67d7fdd83aa0f962e7981f80d9354df3c355af84c091615",
            MessageDigest.getInstance("SHA-256").digest(fixture).joinToString("") { "%02x".format(it) })
        var activity: MpvProductionDirectActivity? = null
        var failure: Throwable? = null
        try {
            val host = instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, MpvProductionDirectActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MpvProductionDirectActivity
            activity = host
            onMain { host.start(fixture) }
            awaitActive(host)
            action(host)
            verifyProduction(host)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            var cleanupFailure: Throwable? = null
            try { activity?.let(::releaseAndVerify) }
            catch (error: Throwable) {
                if (failure != null) failure.addSuppressed(error) else cleanupFailure = error
            }
            try { onMain { activity?.finish() } }
            catch (error: Throwable) {
                if (failure != null) failure.addSuppressed(error)
                else if (cleanupFailure != null) cleanupFailure.addSuppressed(error) else cleanupFailure = error
            }
            measurements += "elapsed_ms=${SystemClock.elapsedRealtime() - started}"
            measurements += "last_readonly_native_probe=$lastProbe"
            measurements += "native_probe_timed_out=$nativeStalled"
            measurements += "scope=production factory/proxy/dual Surface; low-complexity 4K Main10 SDR; no-audio; no speed/throughput/A-V-sync/HDR claim"
            val metrics = measurements.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
            File(evidence, "metrics.txt").writeBytes(metrics)
            instrumentation.sendStatus(0, Bundle().apply {
                putString("mpv_direct_metrics_b64", Base64.encodeToString(metrics, Base64.NO_WRAP))
            })
            cleanupFailure?.let { throw it }
        }
        report("PASS-$case")
    }

    private fun awaitActive(host: MpvProductionDirectActivity, afterGeneration: Long = -1L) {
        await(host, "production dual targets active", 12_000) {
            onMain {
                val view = host.direct
                val state = host.engine!!.directRenderingSnapshot()
                state != null && state.phase == DirectRenderingPhase.Active && state.generation > afterGeneration &&
                    DirectTargetGate.windowId(state.videoWindowId?.toString()) != null &&
                    DirectTargetGate.windowId(state.osdWindowId?.toString()) != null &&
                    state.videoRect?.let { rect ->
                        rect.viewportWidth == view.width && rect.viewportHeight == view.height &&
                            view.video.left == rect.left && view.video.top == rect.top &&
                            view.video.width == rect.width && view.video.height == rect.height &&
                            view.overlay.isAvailable && !view.overlay.isOpaque && view.overlay.isShown &&
                            view.overlay.left == 0 && view.overlay.top == 0 &&
                            view.overlay.width == view.width && view.overlay.height == view.height
                    } == true
            }
        }
        val snapshot = onMain { host.engine!!.directRenderingSnapshot() }
        measurements += "active=$snapshot"
    }

    private fun verifyProduction(host: MpvProductionDirectActivity) {
        await(host, "actual direct MediaCodec decoder and VO", 7_000) {
            onMain {
                val engine = host.engine!!
                val stats = engine.runtimeStats()
                engine.player.playbackState == Player.STATE_READY && engine.player.videoSize.width == 3840 &&
                    engine.player.videoSize.height == 2160 && stats.videoOutput == "mediacodec_embed" &&
                    stats.hardwareDecoder == "mediacodec" && stats.videoCodec == "hevc"
            }
        }
        onMain {
            val engine = host.engine!!
            assertTrue("Factory must return the real native engine", engine is NativePlayerEngine)
            assertTrue(engine.usesDirectRendering)
            assertTrue("Fixture must expose its original timeline", engine.player.duration in 29_000L..31_000L)
            measurements += "runtime=${engine.runtimeStats()}"
        }
        val path = nativeRead("path") { checkNotNull(MPVLib.getPropertyString("path")) }
        assertTrue("Native MPV must receive only a protected loopback URL", path.startsWith("http://127.0.0.1:"))
        assertFalse("Original upstream must not reach native MPV", path.contains("fixture.invalid"))
        await(host, "protected upstream opens for both media and external SRT", 4_000) {
            host.requestedUris.contains(MpvProductionDirectActivity.VIDEO_URI) &&
                host.requestedUris.contains(MpvProductionDirectActivity.SUBTITLE_URI)
        }
        assertTrue("DataSource must see only the two original protected HTTPS URIs", host.requestedUris.all {
            it == MpvProductionDirectActivity.VIDEO_URI || it == MpvProductionDirectActivity.SUBTITLE_URI
        })
        measurements += "protected_video_and_srt_opened=true opens=${host.openedSources.get()}"
    }

    private fun pauseRed(host: MpvProductionDirectActivity) {
        onMain { host.engine!!.player.pause(); host.engine!!.player.seekTo(12_000) }
        await(host, "paused native exact seek to 12 seconds", 6_000) {
            nativeRead("pause/time-pos") {
                MPVLib.getPropertyBoolean("pause") == true &&
                    abs((MPVLib.getPropertyDouble("time-pos") ?: -100.0) - 12.0) < 0.4
            }
        }
        awaitColor(host, Color.RED, "red-paused")
        report("paused-exact-12-red")
    }

    private fun resumeBlue(host: MpvProductionDirectActivity) {
        onMain { host.engine!!.player.seekTo(22_000); host.engine!!.player.play() }
        awaitColor(host, Color.BLUE, "blue-playing")
        await(host, "native blue playback advances after exact 22-second seek", 4_000) {
            nativeRead("pause/time-pos") {
                MPVLib.getPropertyBoolean("pause") == false &&
                    (MPVLib.getPropertyDouble("time-pos") ?: -1.0) >= 22.25
            }
        }
        report("resumed-22-blue")
    }

    private fun setSubtitles(host: MpvProductionDirectActivity, enabled: Boolean) = onMain {
        val player = host.engine!!.player
        val builder = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
        if (enabled) {
            val group = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun releaseAndVerify(host: MpvProductionDirectActivity) {
        val texture = onMain { if (host.engine != null) host.direct.overlay.surfaceTexture else null }
        val retired = CountDownLatch(1)
        val engine = onMain { host.stopPlayback { retired.countDown() } } as? NativePlayerEngine ?: return
        assertTrue("Native detach/destroy must acknowledge release without JNI timeout", retired.await(7, TimeUnit.SECONDS))
        val until = SystemClock.elapsedRealtime() + 3_000
        var state = onMain { engine.transportSnapshot() }
        while (SystemClock.elapsedRealtime() < until && (state?.acceptorTerminated != true ||
                state?.workersTerminated != true || host.openedSources.get() != host.closedSources.get())) {
            SystemClock.sleep(30)
            state = onMain { engine.transportSnapshot() }
        }
        val closed = checkNotNull(state)
        assertTrue("Exact production proxy listener and workers must terminate", closed.closed && closed.listenerClosed &&
            closed.acceptorTerminated && closed.workersTerminated)
        assertEquals(0, closed.activeClients)
        assertEquals(0, closed.activeSources)
        assertEquals(0, closed.activeRoutes)
        assertEquals("Every protected source must close", host.openedSources.get(), host.closedSources.get())
        if (Build.VERSION.SDK_INT >= 26 && texture != null) {
            val textureDeadline = SystemClock.elapsedRealtime() + 2_000
            while (!onMain { texture.isReleased } && SystemClock.elapsedRealtime() < textureDeadline) SystemClock.sleep(30)
            assertTrue("Production OSD SurfaceTexture must release after its native owner retires", onMain { texture.isReleased })
        }
        onMain { assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats()); engine.release() }
        report("release-ack-proxy-sources-and-osd-retired")
    }

    private data class Capture(val raw: Bitmap, val overlay: Bitmap, val composite: Bitmap,
        val lowerChanged: Int, val upperChanged: Int, val lowerInk: Int, val whiteInk: Int) {
        fun recycle() { raw.recycle(); overlay.recycle(); composite.recycle() }
    }

    private fun capture(host: MpvProductionDirectActivity): Capture? {
        val geometry = onMain {
            val view = host.direct
            if (!view.video.holder.surface.isValid || !view.overlay.isAvailable || view.width <= 0 || view.height <= 0) null
            else Triple(view.width, view.height, Rect(view.video.left, view.video.top, view.video.right, view.video.bottom))
        } ?: return null
        val width = 960
        val height = (width.toDouble() * geometry.second / geometry.first).roundToInt()
        val video = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        val status = AtomicInteger(-1)
        onMain { PixelCopy.request(host.direct.video, video, { status.set(it); copied.countDown() }, main) }
        check(copied.await(2, TimeUnit.SECONDS)) { "Production video PixelCopy callback timed out" }
        if (status.get() != PixelCopy.SUCCESS) {
            video.recycle()
            if (status.get() == PixelCopy.ERROR_SOURCE_NO_DATA) return null
            error("Production video PixelCopy failed: ${status.get()}")
        }
        val overlay = onMain { host.direct.overlay.getBitmap(width, height) }
        if (overlay == null) { video.recycle(); return null }
        val raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val sx = width.toFloat() / geometry.first
        val sy = height.toFloat() / geometry.second
        val rect = geometry.third
        Canvas(raw).apply {
            drawColor(Color.BLACK)
            drawBitmap(video, null, RectF(rect.left * sx, rect.top * sy, rect.right * sx, rect.bottom * sy), Paint())
        }
        video.recycle()
        val composite = checkNotNull(raw.copy(Bitmap.Config.ARGB_8888, true))
        Canvas(composite).drawBitmap(overlay, 0f, 0f, Paint())
        val before = IntArray(width * height)
        val after = IntArray(width * height)
        val ink = IntArray(width * height)
        raw.getPixels(before, 0, width, 0, 0, width, height)
        composite.getPixels(after, 0, width, 0, 0, width, height)
        overlay.getPixels(ink, 0, width, 0, 0, width, height)
        var lower = 0; var upper = 0; var alpha = 0; var white = 0
        for (index in before.indices) {
            val bottom = index / width >= height * 2 / 3
            val changed = abs(Color.red(before[index]) - Color.red(after[index])) > 24 ||
                abs(Color.green(before[index]) - Color.green(after[index])) > 24 ||
                abs(Color.blue(before[index]) - Color.blue(after[index])) > 24
            if (changed) { if (bottom) lower++ else upper++ }
            if (bottom && Color.alpha(ink[index]) > 64) {
                alpha++
                if (Color.red(ink[index]) > 180 && Color.green(ink[index]) > 180 && Color.blue(ink[index]) > 180) white++
            }
        }
        return Capture(raw, overlay, composite, lower, upper, alpha, white)
    }

    private fun awaitColor(host: MpvProductionDirectActivity, expected: Int, label: String) =
        awaitImage(host, label) { image ->
            (2..4).all { x -> (2..4).all { y ->
                val pixel = image.raw.getPixel(image.raw.width * x / 6, image.raw.height * y / 6)
                listOf(Color.red(pixel) to Color.red(expected), Color.green(pixel) to Color.green(expected),
                    Color.blue(pixel) to Color.blue(expected)).all { (actual, target) ->
                    if (target > 128) actual > 170 else actual < 80
                }
            } }
        }

    private fun awaitOverlay(host: MpvProductionDirectActivity, visible: Boolean, label: String) =
        awaitImage(host, label) { image ->
            if (visible) image.lowerChanged >= 100 && image.lowerInk >= 100 && image.whiteInk >= 75 && image.upperChanged <= 20
            else image.lowerChanged <= 5 && image.lowerInk <= 5 && image.upperChanged <= 5
        }

    private fun awaitImage(host: MpvProductionDirectActivity, label: String, ready: (Capture) -> Boolean) {
        var last: Capture? = null
        try {
            await(host, "$label actual decoded/TextureView pixels", 6_000) {
                last?.recycle(); last = null
                val image = capture(host) ?: return@await false
                last = image
                ready(image).also { if (it) save(image, label) }
            }
        } catch (error: Throwable) {
            try { last?.let { save(it, "$label-failed") } }
            catch (evidenceError: Throwable) { error.addSuppressed(evidenceError) }
            throw error
        } finally { last?.recycle() }
    }

    private fun save(image: Capture, label: String) {
        measurements += "$label lower_changed=${image.lowerChanged} upper_changed=${image.upperChanged} lower_alpha=${image.lowerInk} white=${image.whiteInk}"
        listOf("video" to image.raw, "overlay" to image.overlay, "composite" to image.composite).forEach { (layer, bitmap) ->
            val file = File(evidence, "$label-$layer.png")
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val chunks = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP).chunked(3000)
            chunks.forEachIndexed { index, chunk -> instrumentation.sendStatus(0, Bundle().apply {
                putString("mpv_direct_png", "${file.name}:${index + 1}:${chunks.size}:$chunk")
            }) }
        }
    }

    private fun await(host: MpvProductionDirectActivity, description: String, timeout: Long, ready: () -> Boolean) {
        val until = minOf(deadline, SystemClock.elapsedRealtime() + timeout)
        while (SystemClock.elapsedRealtime() < until) {
            onMain { host.engine?.player?.playerError?.let { throw AssertionError("Production playback failed: $description", it) } }
            if (ready()) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out waiting for $description; last readonly JNI=$lastProbe")
    }

    /** Read-only diagnostics, on the same sole worker as production snapshots; never initialize JNI. */
    private fun <T> nativeRead(label: String, read: () -> T): T {
        check(!nativeStalled) { "No further JNI after a timeout; force-stop before another case" }
        lastProbe = label
        val timeout = minOf(3_000L, deadline - SystemClock.elapsedRealtime())
        check(timeout > 0)
        try { return MpvNativeCalls.worker.submit(Callable(read)).get(timeout, TimeUnit.MILLISECONDS) }
        catch (error: TimeoutException) {
            nativeStalled = true
            throw AssertionError("Read-only native probe timed out at $label; force-stop this test process", error)
        } catch (error: InterruptedException) {
            nativeStalled = true
            Thread.currentThread().interrupt()
            throw AssertionError("Native probe interrupted; ownership unknown; force-stop", error)
        } catch (error: ExecutionException) { throw (error.cause ?: error) }
    }

    private fun <T> onMain(block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        val task = FutureTask(Callable(block))
        check(main.post(task))
        try { return task.get(3, TimeUnit.SECONDS) }
        catch (error: ExecutionException) { throw (error.cause ?: error) }
    }

    private fun report(message: String) {
        measurements += message
        instrumentation.sendStatus(0, Bundle().apply { putString("mpv_production_direct_probe", message) })
    }

    companion object { private val processUsed = AtomicBoolean() }
}
