package com.novum.tv.core.player

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.PixelCopy
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novum.tv.data.settings.PlayerEngineType
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual factory -> proxy -> native VLC -> two SurfaceViews, using locally generated MJPEG. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibVlcPlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test(timeout = 90_000)
    fun factoryPlaysVideoWithSubtitlesSurvivesSurfaceRecreationAndReleases() {
        val context = instrumentation.targetContext
        val clip = File(context.cacheDir, "vlc-surface-${System.nanoTime()}.mkv").apply {
            writeBytes(localVideo())
        }
        var activity: LibVlcSmokeActivity? = null
        var playbackFailure: Throwable? = null
        try {
            activity = instrumentation.startActivitySync(
                Intent(context, LibVlcSmokeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as LibVlcSmokeActivity
            val host = activity
            instrumentation.runOnMainSync {
                host.start(clip)
                assertEquals(PlayerEngineType.LibVlc, host.engine?.type)
            }
            awaitGreen(host, phase = "initial")
            // Repeat detach/attach while playback is active: delayed retirement of an old
            // VLC output must not leave the replacement surface permanently without frames.
            repeat(4) { cycle ->
                var subtitleCreations = 0
                instrumentation.runOnMainSync {
                    // Keep the 24-second fixture away from EOF on slower devices.
                    if (host.engine!!.player.currentPosition > 8_000) host.engine!!.player.seekTo(1_000)
                    subtitleCreations = host.subtitleCreations
                    host.recreateSubtitleSurface()
                }
                awaitGreen(host, afterSubtitleCreations = subtitleCreations, phase = "cycle-$cycle.subtitle")
                var videoCreations = 0
                instrumentation.runOnMainSync { videoCreations = host.videoCreations; host.recreateVideoSurface() }
                awaitGreen(host, afterVideoCreations = videoCreations, phase = "cycle-$cycle.video")
            }
            instrumentation.runOnMainSync {
                assertNull(host.engine?.player?.playerError)
                assertTrue("Real LibVLC must advance the local video clock", host.engine!!.player.currentPosition > 0)
                host.stopPlayback()
                assertNull(host.engine)
            }
        } catch (failure: Throwable) {
            playbackFailure = failure
            throw failure
        } finally {
            // A TV cache cleaner may already have removed the clip. More importantly, cleanup
            // must not replace the playback assertion that explains a failed native run.
            val cleanupFailures = listOfNotNull(
                runCatching {
                    instrumentation.runOnMainSync { activity?.let { it.stopPlayback(); it.finish() } }
                }.exceptionOrNull(),
                runCatching { assertTrue("Remove generated video", !clip.exists() || clip.delete()) }.exceptionOrNull(),
            )
            val primary = playbackFailure ?: cleanupFailures.firstOrNull()
            cleanupFailures.filter { it !== primary }.forEach { primary?.addSuppressed(it) }
            if (playbackFailure == null && primary != null) throw primary
        }
    }

    private fun awaitGreen(host: LibVlcSmokeActivity, afterVideoCreations: Int = 0, afterSubtitleCreations: Int = 0,
        phase: String = "frame") {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        var lastCapture = "No focused, visible video surface"
        var greenSamples = 0
        var greenSince = 0L
        var greenStartPosition = 0L
        var phaseStartPosition = 0L
        instrumentation.runOnMainSync { phaseStartPosition = host.engine?.player?.currentPosition ?: 0L }
        while (SystemClock.elapsedRealtime() < deadline) {
            val viewport = Rect()
            val display = Point()
            var readyForCapture = false
            instrumentation.runOnMainSync {
                val player = host.engine?.player
                player?.playerError?.let { throw AssertionError("Native VLC playback failed", it) }
                readyForCapture = host.videoCreations > afterVideoCreations &&
                    host.subtitleCreations > afterSubtitleCreations && host.hasWindowFocus() &&
                    !host.isFinishing && !host.isDestroyed && host.video.isShown &&
                    host.video.holder.surface.isValid && player != null && player.playbackState == Player.STATE_READY &&
                    player.playWhenReady && abs(player.currentPosition - phaseStartPosition) > 50 &&
                    host.video.getGlobalVisibleRect(viewport)
                if (readyForCapture) {
                    // getGlobalVisibleRect is in the root view's coordinates. Translate it to
                    // the physical display before scaling to UiAutomation's screenshot size.
                    val rootLocation = IntArray(2)
                    host.video.rootView.getLocationOnScreen(rootLocation)
                    viewport.offset(rootLocation[0], rootLocation[1])
                    @Suppress("DEPRECATION")
                    host.windowManager.defaultDisplay.getRealSize(display)
                    readyForCapture = display.x > 0 && display.y > 0 &&
                        viewport.intersect(0, 0, display.x, display.y) && !viewport.isEmpty
                }
            }
            if (readyForCapture) {
                // Verify the composed display, which is what the viewer sees. On the MT5879
                // television PixelCopy succeeds for VLC's YUV surface but its sampled buffer
                // disagrees with a correctly presented green frame. A raw-surface copy is not
                // the visual assertion here; a missing/black displayed frame must still fail.
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                if (screenshot == null) {
                    greenSamples = 0
                    lastCapture = "UiAutomation returned no screenshot; viewport=$viewport display=$display"
                } else {
                    val pixels = try {
                        // Keep samples near the center: the square video can be letterboxed,
                        // and the independent subtitle surface draws near the lower edge.
                        listOf(.45f to .45f, .55f to .45f, .5f to .5f, .45f to .55f, .55f to .55f).map { (x, y) ->
                            val screenX = viewport.left + viewport.width() * x
                            val screenY = viewport.top + viewport.height() * y
                            screenshot.getPixel(
                                (screenX * screenshot.width / display.x).toInt().coerceIn(0, screenshot.width - 1),
                                (screenY * screenshot.height / display.y).toInt().coerceIn(0, screenshot.height - 1),
                            )
                        }
                    } finally { screenshot.recycle() }
                    var stillVisible = false
                    var presentedPosition = 0L
                    instrumentation.runOnMainSync {
                        stillVisible = host.hasWindowFocus() && host.video.isShown &&
                            host.video.holder.surface.isValid && host.videoCreations > afterVideoCreations &&
                            host.subtitleCreations > afterSubtitleCreations
                        presentedPosition = host.engine?.player?.currentPosition ?: 0L
                    }
                    lastCapture = "viewport=$viewport display=$display focused=$stillVisible pixels=${pixels.joinToString { Integer.toHexString(it) }}"
                    if (stillVisible && pixels.all { Color.green(it) > 160 && Color.red(it) < 80 && Color.blue(it) < 80 }) {
                        if (greenSamples == 0) {
                            greenSince = SystemClock.elapsedRealtime()
                            greenStartPosition = presentedPosition
                        }
                        greenSamples++
                        // One screenshot can capture the old layer while SurfaceFlinger is
                        // still committing its replacement. Require a sustained presented
                        // image and a progressing playback clock before the next teardown.
                        if (greenSamples >= 3 && SystemClock.elapsedRealtime() - greenSince >= 350 &&
                            abs(presentedPosition - greenStartPosition) >= 250) {
                            Log.i("VlcIntegration", "Presented sustained green during $phase samples=$greenSamples; $lastCapture")
                            return
                        }
                    } else {
                        greenSamples = 0
                    }
                }
            } else {
                greenSamples = 0
            }
            SystemClock.sleep(50)
        }
        var diagnostics = ""
        instrumentation.runOnMainSync { diagnostics = host.diagnostics() }
        fail("Real VLC did not present the green MJPEG fixture during $phase; $lastCapture; ${rawSurfaceDiagnostic(host)}; $diagnostics")
    }

    /** Diagnostic only: a raw copy never substitutes for a correct composed display. */
    private fun rawSurfaceDiagnostic(host: LibVlcSmokeActivity): String {
        val completed = CountDownLatch(1)
        val observation = AtomicReference("Raw PixelCopy did not complete")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            try {
                PixelCopy.request(host.video, bitmap, { result ->
                    try {
                        val pixel = if (result == PixelCopy.SUCCESS) Integer.toHexString(bitmap.getPixel(16, 16)) else "unavailable"
                        observation.set("Raw PixelCopy result=$result center=$pixel videoIdentity=${System.identityHashCode(host.video.holder.surface)}")
                    } finally {
                        bitmap.recycle()
                        completed.countDown()
                    }
                }, Handler(Looper.getMainLooper()))
            } catch (error: IllegalArgumentException) {
                observation.set("Raw PixelCopy unavailable: ${error.javaClass.simpleName}")
                bitmap.recycle()
                completed.countDown()
            }
        }
        completed.await(1, TimeUnit.SECONDS)
        return observation.get()
    }

    private fun localVideo(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        bitmap.recycle()
        val ebml = element(0x1A45DFA3, number(0x4286, 1) + number(0x42F7, 1) + number(0x42F2, 4) +
            number(0x42F3, 8) + text(0x4282, "matroska") + number(0x4287, 4) + number(0x4285, 2))
        val info = element(0x1549A966, number(0x2AD7B1, 1_000_000) +
            element(0x4489, ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(24_000.0).array()))
        val video = element(0xAE, number(0xD7, 1) + number(0x73C5, 1) + number(0x83, 1) +
            text(0x86, "V_MJPEG") + number(0x23E383, 250_000_000) + element(0xE0, number(0xB0, 64) + number(0xBA, 64)))
        val subtitles = element(0xAE, number(0xD7, 2) + number(0x73C5, 2) + number(0x83, 17) +
            number(0x88, 1) + text(0x86, "S_TEXT/UTF8") + text(0x22B59C, "eng"))
        val clusters = ByteArrayOutputStream()
        repeat(96) { index ->
            val subtitle = if (index == 0) element(0xA0,
                element(0xA1, byteArrayOf(0x82.toByte(), 0, 0, 0) + "VLC surface regression".toByteArray()) + number(0x9B, 24_000)) else byteArrayOf()
            clusters.write(element(0x1F43B675, number(0xE7, index * 250L) + subtitle +
                element(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte()) + jpeg)))
        }
        return ebml + element(0x18538067, info + element(0x1654AE6B, video + subtitles) + clusters.toByteArray())
    }
    private fun text(id: Int, value: String) = element(id, value.toByteArray())
    private fun number(id: Int, value: Long): ByteArray {
        val size = (1..8).first { it == 8 || value < (1L shl (8 * it)) }
        return element(id, ByteArray(size) { (value ushr ((size - it - 1) * 8)).toByte() })
    }
    private fun element(id: Int, data: ByteArray): ByteArray {
        val count = (1..4).first { it == 4 || (id ushr (8 * it)) == 0 }
        val identifier = ByteArray(count) { (id ushr ((count - it - 1) * 8)).toByte() }
        val length = (1..4).first { data.size.toLong() < (1L shl (7 * it)) - 1 }
        val encoded = ByteArray(length) { (data.size ushr ((length - it - 1) * 8)).toByte() }
        encoded[0] = (encoded[0].toInt() or (1 shl (8 - length))).toByte()
        return identifier + encoded + data
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibVlcSmokeActivity : Activity() {
    lateinit var video: SurfaceView
    private lateinit var subtitles: SurfaceView
    private lateinit var container: FrameLayout
    var engine: IEmbyPlayerEngine? = null
        private set
    var videoCreations = 0
        private set
    var subtitleCreations = 0
        private set
    private var videoDestructions = 0
    private var subtitleDestructions = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this)
        video = SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { videoCreations++ }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) { videoDestructions++ }
            })
        }
        subtitles = SurfaceView(this).apply {
            setZOrderMediaOverlay(true)
            holder.setFormat(PixelFormat.TRANSLUCENT)
            val view = this
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    subtitleCreations++
                    engine?.setSubtitleSurfaceView(view)
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    engine?.setSubtitleSurfaceView(view)
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) { subtitleDestructions++ }
            })
        }
        container.addView(video, FrameLayout.LayoutParams(-1, -1))
        container.addView(subtitles, FrameLayout.LayoutParams(-1, -1))
        setContentView(container)
    }
    fun start(clip: File) {
        engine = PlayerEngineFactory.create(PlayerEngineType.LibVlc, this, DataSource.Factory { ByteArrayDataSource(clip.readBytes()) },
            PlayerEngineOptions(passthrough = false)) { error("The VLC factory must not construct ExoPlayer") }
        engine!!.player.setVideoSurfaceView(video)
        if (subtitles.holder.surface.isValid) engine!!.setSubtitleSurfaceView(subtitles)
        // Exercise the production HTTP(S)-only proxy without external network or credentials.
        engine!!.player.setMediaItem(MediaItem.Builder().setUri("https://fixture.invalid/vlc-surface.mkv")
            .setMimeType(MimeTypes.VIDEO_MATROSKA).build())
        engine!!.player.prepare()
        engine!!.player.play()
    }
    fun recreateSubtitleSurface() {
        container.removeView(subtitles)
        container.addView(subtitles, FrameLayout.LayoutParams(-1, -1))
    }
    fun recreateVideoSurface() {
        container.removeView(video)
        container.addView(video, 0, FrameLayout.LayoutParams(-1, -1))
    }

    fun diagnostics(): String {
        val player = engine?.player
        return "video=$videoCreations/$videoDestructions valid=${video.holder.surface.isValid} identity=${System.identityHashCode(video.holder.surface)} " +
            "subtitles=$subtitleCreations/$subtitleDestructions valid=${subtitles.holder.surface.isValid} " +
            "state=${player?.playbackState} play=${player?.playWhenReady} time=${player?.currentPosition}/${player?.duration} " +
            "suppression=${player?.playbackSuppressionReason} stats=${engine?.runtimeStats()}"
    }

    fun stopPlayback() { engine?.release(); engine = null }
    override fun onDestroy() { stopPlayback(); super.onDestroy() }
}
