package com.novum.tv.core.player

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.PlayerEngineType
import `is`.xyz.mpv.MPVLib
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real factory -> protected proxy -> packaged MPV JNI -> SurfaceView, with original H.264 pixels.
 * These low-resolution functional checks do not establish television hardware-decoding performance.
 * Native-library or renderer failure is a failure, including on an emulator; never an assumption/skip.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MpvPlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test(timeout = 90_000)
    fun autoRendersSeeksRecreatesSurfaceAndReleasesBeforeCopyBack() =
        exerciseLifecycle(MpvDecodeMode.Auto, MpvDecodeMode.Copy)

    @Test(timeout = 90_000)
    fun copyBackRendersSeeksRecreatesSurfaceAndReleasesBeforeSoftware() =
        exerciseLifecycle(MpvDecodeMode.Copy, MpvDecodeMode.Software)

    @Test(timeout = 90_000)
    fun softwareRendersSeeksRecreatesSurfaceAndReleasesBeforeAuto() =
        exerciseLifecycle(MpvDecodeMode.Software, MpvDecodeMode.Auto)

    private fun exerciseLifecycle(mode: MpvDecodeMode, nextMode: MpvDecodeMode) {
        val bytes = instrumentation.context.assets.open("mpv/h264-color-seek.mp4").use { it.readBytes() }
        assertTrue("Packaged H.264 fixture must be present", bytes.isNotEmpty())
        var activity: MpvSmokeActivity? = null
        try {
            val host = instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, MpvSmokeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MpvSmokeActivity
            activity = host
            onMain { host.start(bytes, mode) }
            awaitFrame(host, Color.GREEN)
            await(host, "MPV must expose the 30-second H.264 timeline") {
                it.playbackState == Player.STATE_READY && it.duration in 29_000L..31_000L
            }
            val firstPath = verifyNativeTransportAndDecoder(host, mode)
            val initialTime = onMain { checkNotNull(MPVLib.getPropertyDouble("time-pos")) }
            await(host, "Native MPV clock must advance, not only the Media3 adapter estimate") {
                (MPVLib.getPropertyDouble("time-pos") ?: 0.0) > initialTime + 0.2
            }

            onMain { host.engine!!.player.pause(); host.engine!!.player.seekTo(12_000) }
            awaitFrame(host, Color.RED)
            await(host, "Paused native seek must reach the red segment at 12 seconds") {
                MPVLib.getPropertyBoolean("pause") == true &&
                    abs((MPVLib.getPropertyDouble("time-pos") ?: -1.0) * 1_000 - 12_000) < 1_000
            }
            val (creations, destructions) = onMain { host.videoCreations to host.videoDestructions }
            onMain { host.recreateVideoSurface() }
            awaitFrame(host, Color.RED, afterCreations = creations, afterDestructions = destructions)

            // A different color after handover proves the replacement surface receives new frames.
            onMain { host.engine!!.player.seekTo(22_000); host.engine!!.player.play() }
            awaitFrame(host, Color.BLUE)
            await(host, "Native MPV playback must resume after seek and surface handover") {
                MPVLib.getPropertyBoolean("pause") == false &&
                    (MPVLib.getPropertyDouble("time-pos") ?: 0.0) >= 22.1
            }
            verifyNativeTransportAndDecoder(host, mode)

            val openedBeforeRelease = host.openedSources.get()
            onMain {
                val retired = checkNotNull(host.engine)
                host.stopPlayback()
                assertNull(host.engine)
                assertEquals("Released MPV engine must clear diagnostics", EngineRuntimeStats.EMPTY, retired.runtimeStats())
                retired.release() // A late second release must not double-destroy the singleton JNI handle.
            }
            awaitClosedSources(host)
            assertProxyReleased(firstPath)
            onMain { host.start(bytes, nextMode) }
            awaitFrame(host, Color.GREEN)
            val secondPath = verifyNativeTransportAndDecoder(host, nextMode)
            assertNotEquals("Replacement engine must own a new opaque proxy route", firstPath, secondPath)
            assertTrue("Replacement MPV must reopen through the protected DataSource", host.openedSources.get() > openedBeforeRelease)
            onMain { host.stopPlayback() }
            awaitClosedSources(host)
            assertProxyReleased(secondPath)
        } finally {
            onMain { activity?.let { it.stopPlayback(); it.finish() } }
        }
    }

    private fun verifyNativeTransportAndDecoder(host: MpvSmokeActivity, mode: MpvDecodeMode): String {
        await(host, "MPV adapter must publish the decoded H.264 video dimensions") {
            it.playbackState == Player.STATE_READY && it.videoSize.width == 160 && it.videoSize.height == 90
        }
        return onMain {
            val engine = checkNotNull(host.engine)
            assertEquals(PlayerEngineType.Mpv, engine.type)
            assertNull("Factory-created native MPV must report no playback error", engine.player.playerError)
            assertEquals(160, engine.player.videoSize.width)
            assertEquals(90, engine.player.videoSize.height)
            assertTrue("Packaged libmpv must answer a native property", !MPVLib.getPropertyString("mpv-version").isNullOrBlank())
            assertEquals("h264", MPVLib.getPropertyString("video-format"))
            val path = checkNotNull(MPVLib.getPropertyString("path"))
            assertTrue("MPV must receive only a loopback proxy URL: $path", path.startsWith("http://127.0.0.1:"))
            assertFalse(path.contains("fixture.invalid"))
            assertTrue("MPV must read media through the production proxy", host.requestedUris.isNotEmpty())
            assertTrue("Protected upstream must remain the original HTTPS fixture URI",
                host.requestedUris.all { it == MpvSmokeActivity.FIXTURE_URI })
            val configured = checkNotNull(MPVLib.getPropertyString("hwdec"))
            val expected = when (mode) {
                MpvDecodeMode.Auto -> if (Build.VERSION.SDK_INT >= 26) "mediacodec,mediacodec-copy" else "mediacodec-copy"
                MpvDecodeMode.Copy -> "mediacodec-copy"
                MpvDecodeMode.Software -> "no"
            }
            assertEquals("Requested mode must reach the actual native MPV option", expected, configured)
            val hwdec = checkNotNull(MPVLib.getPropertyString("hwdec-current"))
            if (mode == MpvDecodeMode.Software) assertEquals("Software option must disable native hardware decoding", "no", hwdec)
            // An emulator can use a software MediaCodec implementation or fall back to ffmpeg.
            // Preserve the observed decoder path instead of claiming that it proves TV acceleration.
            val observation = "requested=$mode hwdec=$configured hwdec-current=$hwdec " +
                "video-codec=${MPVLib.getPropertyString("video-codec")} " +
                "video-decoder=${MPVLib.getPropertyString("video-decoder")} " +
                "drops=${MPVLib.getPropertyInt("frame-drop-count")} " +
                "decoder-drops=${MPVLib.getPropertyInt("decoder-frame-drop-count")}"
            Log.i("MpvIntegration", observation)
            instrumentation.sendStatus(0, Bundle().apply { putString("mpv_decode_observation", observation) })
            path
        }
    }

    private fun awaitFrame(host: MpvSmokeActivity, expected: Int, afterCreations: Int = 0, afterDestructions: Int = -1) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var lastResult = -1
        var lastPixel = Color.BLACK
        while (SystemClock.elapsedRealtime() < deadline) {
            onMain { host.engine?.player?.playerError?.let { throw AssertionError("Native MPV playback failed", it) } }
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val copied = CountDownLatch(1)
            lastResult = -1
            try {
                onMain {
                    if (host.videoCreations > afterCreations && host.videoDestructions > afterDestructions &&
                        host.video.holder.surface.isValid) {
                        PixelCopy.request(host.video, bitmap, { result -> lastResult = result; copied.countDown() },
                            Handler(Looper.getMainLooper()))
                    } else copied.countDown()
                }
                assertTrue("SurfaceView PixelCopy must call back", copied.await(3, TimeUnit.SECONDS))
                lastPixel = if (lastResult == PixelCopy.SUCCESS) bitmap.getPixel(32, 32) else Color.BLACK
                if (lastResult == PixelCopy.SUCCESS && matchesColor(lastPixel, expected)) return
            } finally { bitmap.recycle() }
            SystemClock.sleep(50)
        }
        fail("Real MPV did not render color=${Integer.toHexString(expected)}; " +
            "PixelCopy=$lastResult pixel=${Integer.toHexString(lastPixel)} " +
            "surface-created=${host.videoCreations} surface-destroyed=${host.videoDestructions}")
    }

    private fun matchesColor(pixel: Int, expected: Int): Boolean =
        listOf(Color.red(pixel) to Color.red(expected), Color.green(pixel) to Color.green(expected),
            Color.blue(pixel) to Color.blue(expected)).all { (actual, target) ->
            if (target > 128) actual > 170 else actual < 80
        }

    private fun await(host: MpvSmokeActivity, description: String, ready: (Player) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain {
                    val player = checkNotNull(host.engine).player
                    player.playerError?.let { throw AssertionError("Native MPV playback failed: $description", it) }
                    ready(player)
                }) return
            SystemClock.sleep(50)
        }
        fail(description)
    }

    private fun awaitClosedSources(host: MpvSmokeActivity) {
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (host.closedSources.get() != host.openedSources.get() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20)
        }
        assertEquals("Release must close every opened protected DataSource", host.openedSources.get(), host.closedSources.get())
    }

    private fun assertProxyReleased(path: String) {
        val port = URI(path).port
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 1_000)
                fail("Release must close the protected proxy listener")
            }
        } catch (_: IOException) {
            // The retired proxy's listening socket must be gone before its replacement starts.
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
