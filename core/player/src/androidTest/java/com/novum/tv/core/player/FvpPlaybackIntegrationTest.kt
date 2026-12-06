package com.novum.tv.core.player

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in real Dart/FVP/MDK test: no production activity or account is modified.
 *
 * Supply `-e fixtureUrl http://127.0.0.1:8783/video.mp4` through instrumentation.
 * The fixture must contain moving H.264 video and an audio track, last at least
 * 20 seconds, and support HTTP range requests/seek. An optional `subtitleUrl`
 * names a loopback SRT fixture. ADB reverse may expose a host fixture server;
 * it is unrelated to the TV's application installation transport.
 *
 * PixelCopy samples the actual MDK SurfaceView twice. A progressing clock alone
 * does not establish that native video was rendered or changed on screen.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FvpPlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun realVideoSurvivesPauseSeekReloadAndEngineRetirement() {
        val arguments = InstrumentationRegistry.getArguments()
        val fixtureUrl = arguments.getString("fixtureUrl")
        assumeTrue("Explicit loopback video fixture required", fixtureUrl != null)
        val video = loopbackUri(requireNotNull(fixtureUrl))
        val subtitle = arguments.getString("subtitleUrl")?.let(::loopbackUri)
        val item = MediaItem.Builder().setUri(video).apply {
            if (subtitle != null) setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(subtitle)
                    .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                    .setLanguage("en").setLabel("Fixture subtitle").build(),
            ))
        }.build()
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, FvpTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as FvpTestActivity
        var backend: FvpBackend? = null
        try {
            onMain { backend = attach(activity, item, positionMs = 0, play = true) }
            val first = requireNotNull(backend)
            await(first, "initial decoded video") {
                it.state == Player.STATE_READY && it.positionMs >= 1_000 &&
                    it.videoSize.width > 0 && it.videoSize.height > 0
            }
            val initial = snapshot(first)
            assertTrue("Use a >=20 second seekable fixture", initial.durationMs >= 20_000)
            assertTrue("The fixture must expose its real audio track",
                initial.tracks.any { it.type == C.TRACK_TYPE_AUDIO })
            assertEquals("SurfaceView", initial.runtimeStats.videoOutput)
            val image1 = sampleVideo(activity, "before")
            val position1 = snapshot(first).positionMs
            await(first, "continued video clock") { it.positionMs >= position1 + 1_200 }
            val image2 = sampleVideo(activity, "after")
            assertMovingImage(activity, image1, image2)

            onMain { first.play(false) }
            assertPaused(first)
            onMain { first.setSpeed(1.25f); first.seek(8_000) }
            await(first, "paused seek") {
                it.state == Player.STATE_READY && abs(it.positionMs - 8_000) <= 800
            }
            assertPaused(first)
            // Prefer a second audio stream when the fixture provides one so the
            // acknowledgement exercises a change rather than reselecting default.
            val audio = snapshot(first).tracks.filter { it.type == C.TRACK_TYPE_AUDIO }.last()
            onMain { first.selectTrack(C.TRACK_TYPE_AUDIO, audio.id) }
            await(first, "audio selection acknowledgement") {
                it.tracks.any { track -> track.type == C.TRACK_TYPE_AUDIO && track.id == audio.id && track.selected }
            }
            if (subtitle != null) {
                val external = snapshot(first).tracks.first {
                    it.type == C.TRACK_TYPE_TEXT && it.id.startsWith("external:")
                }
                onMain {
                    first.setSubtitleDelayMs(250)
                    first.selectTrack(C.TRACK_TYPE_TEXT, external.id)
                }
                await(first, "external subtitle selection") {
                    it.tracks.any { track -> track.id == external.id && track.selected }
                }
                onMain { first.selectTrack(C.TRACK_TYPE_TEXT, null) }
                await(first, "subtitle off acknowledgement") {
                    it.tracks.none { track -> track.type == C.TRACK_TYPE_TEXT && track.selected }
                }
            }
            val resumedAt = snapshot(first).positionMs
            onMain { first.play(true) }
            await(first, "resume after seek") { it.positionMs >= resumedAt + 1_200 }
            onMain { first.stop(); first.load(item, { it }, positionMs = 12_000, play = false) }
            await(first, "reload at retained paused position") {
                it.state == Player.STATE_READY && abs(it.positionMs - 12_000) <= 800
            }
            assertPaused(first)
            onMain {
                first.setVolume(0.5f)
                first.updateVideoView("4:3", 24f)
                first.release()
                first.release() // Host lifecycle and playback disposal can both retire an engine.
            }
            // release() awaits Dart disposal with a bounded two-second fallback.
            SystemClock.sleep(2_500)
            onMain { backend = attach(activity, item, positionMs = 3_000, play = true) }
            val replacement = requireNotNull(backend)
            await(replacement, "replacement engine playback") {
                it.state == Player.STATE_READY && it.positionMs >= 4_200 && it.videoSize.width > 0
            }
            assertEquals("SurfaceView", snapshot(replacement).runtimeStats.videoOutput)
            sampleVideo(activity, "replacement").recycle()
        } finally {
            onMain { backend?.release(); activity.finish() }
        }
    }

    private fun attach(activity: FvpTestActivity, item: MediaItem, positionMs: Long, play: Boolean): FvpBackend =
        FvpBackend(activity, PlayerEngineOptions(), diagnostics = true,
            diagnosticProfile = InstrumentationRegistry.getArguments().getString("diagnosticProfile") ?: "default",
        ).also { backend ->
            activity.videoHost.removeAllViews()
            activity.videoHost.addView(backend.createVideoView(activity), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            backend.load(item, { it }, positionMs, play)
        }

    private fun snapshot(backend: FvpBackend): NativeSnapshot {
        var value: NativeSnapshot? = null
        onMain { value = backend.snapshot() }
        return requireNotNull(value)
    }

    private fun await(backend: FvpBackend, operation: String, condition: (NativeSnapshot) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var last: NativeSnapshot
        do {
            last = snapshot(backend)
            // Deliberately exclude fixture URLs/native errors from test diagnostics.
            assertTrue("$operation failed with code ${last.failure?.errorCode}", last.failure == null)
            if (condition(last)) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("$operation timed out: state=${last.state}, position=${last.positionMs}, " +
            "duration=${last.durationMs}, video=${last.videoSize.width}x${last.videoSize.height}")
    }

    private fun assertPaused(backend: FvpBackend) {
        // A snapshot is sent every 500 ms; let the pause acknowledgement settle.
        SystemClock.sleep(1_000)
        val pausedAt = snapshot(backend).positionMs
        SystemClock.sleep(1_200)
        val later = snapshot(backend)
        assertTrue("Paused video must remain ready", later.state == Player.STATE_READY)
        assertTrue("Paused video clock advanced", abs(later.positionMs - pausedAt) <= 250)
    }

    private fun sampleVideo(activity: FvpTestActivity, name: String): Bitmap {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        val directory = File(activity.cacheDir, "fvp-render-samples").apply { mkdirs() }
        var attempt = 0
        var result = -1
        do {
            var candidates: List<SurfaceView> = emptyList()
            onMain {
                candidates = videoSurfaces(activity.videoHost)
                if (attempt == 0) for (view in candidates) {
                    println("FVP Surface candidate class=${view.javaClass.name} size=${view.width}x${view.height} " +
                        "tag=${view.tag} parents=${ancestors(view).joinToString()}")
                }
            }
            // The FvpVideoView adapter itself is not an Android View. Its real
            // view is a plain SurfaceView, under Flutter's hybrid-composition
            // FlutterMutatorView. Flutter overlay/image surfaces must not win
            // merely because their bounds are larger than the video.
            val tagged = candidates.filter { it.tag == "com.mediadevkit.fvp/video-surface" }
            val platform = candidates.filter {
                it.javaClass == SurfaceView::class.java &&
                    ancestors(it).any { parent -> parent.endsWith("FlutterMutatorView") }
            }
            val surface = (tagged.ifEmpty { platform }).maxByOrNull { it.width.toLong() * it.height }
            if (surface != null) {
                val bitmap = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888)
                val copied = CountDownLatch(1)
                onMain {
                    PixelCopy.request(surface, bitmap, { status ->
                        result = status
                        copied.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
                assertTrue("SurfaceView screen sample timed out", copied.await(5, TimeUnit.SECONDS))
                // Save the actual sample even when it is blank or invalid.
                File(directory, "$name.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                if (result == PixelCopy.SUCCESS && nonBlackPixels(bitmap) > bitmap.width * bitmap.height / 10) {
                    return bitmap
                }
                bitmap.recycle()
            }
            attempt++
            SystemClock.sleep(200)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("No nonblank FVP platform SurfaceView within 10 seconds, copyStatus=$result, samples=$attempt")
    }

    private fun assertMovingImage(activity: Activity, first: Bitmap, second: Bitmap) {
        try {
            val a = IntArray(first.width * first.height)
            val b = IntArray(a.size)
            first.getPixels(a, 0, first.width, 0, 0, first.width, first.height)
            second.getPixels(b, 0, second.width, 0, 0, second.width, second.height)
            assertTrue("First video sample is blank", nonBlackPixels(first) > a.size / 10)
            assertTrue("Second video sample is blank", nonBlackPixels(second) > b.size / 10)
            val changed = a.indices.count { index ->
                val before = a[index]
                val after = b[index]
                abs((before shr 16 and 255) - (after shr 16 and 255)) +
                    abs((before shr 8 and 255) - (after shr 8 and 255)) +
                    abs((before and 255) - (after and 255)) > 48
            }
            val directory = File(activity.cacheDir, "fvp-render-samples").apply { mkdirs() }
            File(directory, "before.png").outputStream().use { first.compress(Bitmap.CompressFormat.PNG, 100, it) }
            File(directory, "after.png").outputStream().use { second.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("FVP actual SurfaceView samples: changed=$changed/${a.size}")
            assertTrue("Native video remained frozen while its clock advanced", changed > a.size / 200)
        } finally {
            first.recycle()
            second.recycle()
        }
    }

    private fun videoSurfaces(view: View): List<SurfaceView> = buildList {
        if (view is SurfaceView && view.width > 0 && view.height > 0 && view.holder.surface.isValid) add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(videoSurfaces(view.getChildAt(index)))
    }

    private fun ancestors(view: View): List<String> = buildList {
        var parent = view.parent
        while (parent != null) {
            add(parent.javaClass.name)
            parent = parent.parent
        }
    }

    private fun nonBlackPixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { pixel ->
            (pixel shr 16 and 255) > 8 || (pixel shr 8 and 255) > 8 || (pixel and 255) > 8
        }
    }

    private fun loopbackUri(value: String): Uri = Uri.parse(value).also {
        require(it.scheme == "http" && it.host == "127.0.0.1" && it.port > 0 &&
            it.query == null && it.fragment == null && it.userInfo == null) {
            "Instrumentation fixtures must use an explicit opaque loopback HTTP route"
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}

/** Exists only in the instrumented test APK, never the shipping application. */
class FvpTestActivity : Activity(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    lateinit var videoHost: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        videoHost = FrameLayout(this)
        setContentView(videoHost)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }
    override fun onStart() { super.onStart(); registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
    override fun onResume() { super.onResume(); registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
    override fun onPause() { registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE); super.onPause() }
    override fun onStop() { registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP); super.onStop() }
    override fun onDestroy() { registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY); super.onDestroy() }
}
