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
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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

    @Test(timeout = 90_000)
    fun highQualityRendersSeeksAndReplacesWithStandardQuality() =
        exerciseLifecycle(MpvDecodeMode.Auto, MpvDecodeMode.Auto, highQuality = true)

    private fun exerciseLifecycle(mode: MpvDecodeMode, nextMode: MpvDecodeMode, highQuality: Boolean = false) {
        val bytes = instrumentation.context.assets.open("mpv/h264-color-seek.mp4").use { it.readBytes() }
        assertTrue("Packaged H.264 fixture must be present", bytes.isNotEmpty())
        var activity: MpvSmokeActivity? = null
        try {
            val host = instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, MpvSmokeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MpvSmokeActivity
            activity = host
            onMain { host.start(bytes, mode, highQuality) }
            awaitFrame(host, Color.GREEN)
            await(host, "MPV must expose the 30-second H.264 timeline") {
                it.playbackState == Player.STATE_READY && it.duration in 29_000L..31_000L
            }
            val firstPath = verifyNativeTransportAndDecoder(host, mode)
            if (highQuality) {
                assertEquals("lanczos", onNative { MPVLib.getPropertyString("scale") })
                assertEquals("mitchell", onNative { MPVLib.getPropertyString("dscale") })
                val original = onMain { host.engine }
                val opens = host.openedSources.get()
                onMain { host.engine!!.setHighQuality(false) }
                assertEquals("bilinear", onNative { MPVLib.getPropertyString("scale") })
                assertEquals("bilinear", onNative { MPVLib.getPropertyString("dscale") })
                awaitFrame(host, Color.GREEN)
                onMain { host.engine!!.setHighQuality(true) }
                assertEquals("lanczos", onNative { MPVLib.getPropertyString("scale") })
                assertEquals("mitchell", onNative { MPVLib.getPropertyString("dscale") })
                awaitFrame(host, Color.GREEN)
                assertSame("Quality changes must retain the decoder owner", original, onMain { host.engine })
                assertEquals("Quality changes must not reopen the protected source", opens, host.openedSources.get())
            }
            val initialTime = onNative { checkNotNull(MPVLib.getPropertyDouble("time-pos")) }
            awaitNative(host, "Native MPV clock must advance, not only the Media3 adapter estimate") {
                (MPVLib.getPropertyDouble("time-pos") ?: 0.0) > initialTime + 0.2
            }

            onMain { host.engine!!.player.pause(); host.engine!!.player.seekTo(12_000) }
            awaitFrame(host, Color.RED)
            awaitNative(host, "Paused native seek must reach the red segment at 12 seconds") {
                MPVLib.getPropertyBoolean("pause") == true &&
                    abs((MPVLib.getPropertyDouble("time-pos") ?: -1.0) * 1_000 - 12_000) < 1_000
            }
            val (creations, destructions) = onMain { host.videoCreations to host.videoDestructions }
            onMain { host.recreateVideoSurface() }
            awaitFrame(host, Color.RED, afterCreations = creations, afterDestructions = destructions)

            // A different color after handover proves the replacement surface receives new frames.
            onMain { host.engine!!.player.seekTo(22_000); host.engine!!.player.play() }
            awaitFrame(host, Color.BLUE)
            awaitNative(host, "Native MPV playback must resume after seek and surface handover") {
                MPVLib.getPropertyBoolean("pause") == false &&
                    (MPVLib.getPropertyDouble("time-pos") ?: 0.0) >= 22.1
            }
            verifyNativeTransportAndDecoder(host, mode)

            val openedBeforeRelease = host.openedSources.get()
            val firstRetired = onMain {
                val retired = checkNotNull(host.engine)
                host.stopPlayback()
                assertNull(host.engine)
                assertEquals("Released MPV engine must clear diagnostics", EngineRuntimeStats.EMPTY, retired.runtimeStats())
                retired.release() // A late second release must not double-destroy the singleton JNI handle.
                retired as NativePlayerEngine
            }
            awaitClosedSources(host)
            assertProxyReleased(firstPath, firstRetired)
            onMain { host.start(bytes, nextMode) }
            awaitFrame(host, Color.GREEN)
            val secondPath = verifyNativeTransportAndDecoder(host, nextMode)
            assertNotEquals("Replacement engine must own a new opaque proxy route", firstPath, secondPath)
            assertTrue("Replacement MPV must reopen through the protected DataSource", host.openedSources.get() > openedBeforeRelease)
            val secondRetired = onMain {
                val retired = checkNotNull(host.engine) as NativePlayerEngine
                host.stopPlayback()
                retired
            }
            awaitClosedSources(host)
            assertProxyReleased(secondPath, secondRetired)
        } finally {
            onMain { activity?.let { it.stopPlayback(); it.finish() } }
        }
    }

    private fun verifyNativeTransportAndDecoder(host: MpvSmokeActivity, mode: MpvDecodeMode): String {
        await(host, "MPV adapter must publish the decoded H.264 video dimensions") {
            it.playbackState == Player.STATE_READY && it.videoSize.width == 160 && it.videoSize.height == 90
        }
        onMain {
            val engine = checkNotNull(host.engine)
            assertEquals(PlayerEngineType.Mpv, engine.type)
            assertNull("Factory-created native MPV must report no playback error", engine.player.playerError)
            assertEquals(160, engine.player.videoSize.width)
            assertEquals(90, engine.player.videoSize.height)
        }
        // Production serializes every JNI call. Tests must use that same worker;
        // probing JNI on the main looper can itself hang the UI on a slow driver.
        return onNative {
            assertTrue("Packaged libmpv must answer a native property",
                !nativeProbe("get:mpv-version") { MPVLib.getPropertyString("mpv-version") }.isNullOrBlank())
            assertEquals("h264", nativeProbe("get:video-format") { MPVLib.getPropertyString("video-format") })
            val path = checkNotNull(nativeProbe("get:path") { MPVLib.getPropertyString("path") })
            assertTrue("MPV must receive only a loopback proxy URL: $path", path.startsWith("http://127.0.0.1:"))
            assertFalse(path.contains("fixture.invalid"))
            assertTrue("MPV must read media through the production proxy", host.requestedUris.isNotEmpty())
            assertTrue("Protected upstream must remain the original HTTPS fixture URI",
                host.requestedUris.all { it == MpvSmokeActivity.FIXTURE_URI })
            val configured = checkNotNull(nativeProbe("get:hwdec") { MPVLib.getPropertyString("hwdec") })
            val expected = when (mode) {
                MpvDecodeMode.Auto -> if (Build.VERSION.SDK_INT >= 26) "mediacodec,mediacodec-copy" else "mediacodec-copy"
                MpvDecodeMode.Copy -> "mediacodec-copy"
                MpvDecodeMode.Software -> "no"
            }
            assertEquals("Requested mode must reach the actual native MPV option", expected, configured)
            val hwdec = checkNotNull(nativeProbe("get:hwdec-current") { MPVLib.getPropertyString("hwdec-current") })
            if (mode == MpvDecodeMode.Software) assertEquals("Software option must disable native hardware decoding", "no", hwdec)
            val decoder = nativeProbe("get:current-tracks/video/decoder") {
                MPVLib.getPropertyString("current-tracks/video/decoder")
            }
            assertNotNull("Active video must expose a safe FFmpeg decoder identifier, not a vendor component claim",
                safeDecoderIdentifier(decoder))
            // An emulator can use a software MediaCodec implementation or fall back to ffmpeg.
            // Preserve the observed decoder path instead of claiming that it proves TV acceleration.
            val observation = "requested=$mode hwdec=$configured hwdec-current=$hwdec " +
                "decoder=$decoder " +
                "drops=${nativeProbe("get:frame-drop-count") { MPVLib.getPropertyInt("frame-drop-count") }} " +
                "decoder-drops=${nativeProbe("get:decoder-frame-drop-count") { MPVLib.getPropertyInt("decoder-frame-drop-count") }}"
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

    private fun awaitNative(host: MpvSmokeActivity, description: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < deadline) {
            onMain { host.engine?.player?.playerError?.let { throw AssertionError(description, it) } }
            if (onNative(ready)) return
            SystemClock.sleep(50)
        }
        fail(description)
    }

    private fun <T> onNative(block: () -> T): T = try {
        MpvNativeCalls.worker.submit(Callable(block)).get(6, TimeUnit.SECONDS)
    } catch (error: TimeoutException) {
        // Test diagnostics only: do not call JNI again or replace the original timeout.
        // A following case can be blocked behind this call on the process-wide worker.
        runCatching {
            Log.e("MpvNativeProbe", "native-probe-timeout")
            instrumentation.sendStatus(0, Bundle().apply { putString("mpv_native_probe", "timeout") })
            Thread.getAllStackTraces().entries.sortedBy { it.key.name }.forEach { (thread, stack) ->
                val name = thread.name.replace(Regex("https?://\\S+"), "<redacted>")
                Log.e("MpvNativeProbe", "thread=$name state=${thread.state}")
                stack.forEach { frame -> Log.e("MpvNativeProbe", "  $frame") }
            }
        }
        throw error
    }

    private fun <T> nativeProbe(label: String, block: () -> T): T {
        // Call sites supply fixed property labels; property values and media URLs stay private.
        fun report(phase: String) {
            val message = "$phase $label"
            Log.i("MpvNativeProbe", message)
            instrumentation.sendStatus(0, Bundle().apply { putString("mpv_native_probe", message) })
        }
        report("begin")
        val value = block()
        report("end")
        return value
    }

    private fun awaitClosedSources(host: MpvSmokeActivity) {
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (host.closedSources.get() != host.openedSources.get() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20)
        }
        assertEquals("Release must close every opened protected DataSource", host.openedSources.get(), host.closedSources.get())
    }

    private fun assertProxyReleased(path: String, retired: NativePlayerEngine) {
        // A completed TCP handshake does not identify the old listener: Android's blocked
        // accept may still be unwinding, or another socket may already own its ephemeral
        // port. Verify this exact transport's lifecycle and that its old route serves no bytes.
        val deadline = SystemClock.elapsedRealtime() + 3_000
        var state = checkNotNull(onMain { retired.transportSnapshot() })
        while ((!state.acceptorTerminated || !state.workersTerminated) && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20)
            state = checkNotNull(onMain { retired.transportSnapshot() })
        }
        assertTrue("Release must close this exact proxy listener: $state", state.closed && state.listenerClosed)
        assertTrue("Release must terminate the old accept loop: $state", state.acceptorTerminated)
        assertTrue("Release must terminate the protected transport workers: $state", state.workersTerminated)
        assertEquals("Release must close all native client sockets", 0, state.activeClients)
        assertEquals("Release must retire all upstream sources", 0, state.activeSources)
        assertEquals("Release must revoke every opaque route", 0, state.activeRoutes)
        val uri = URI(path)
        try {
            Socket().use { socket ->
                socket.soTimeout = 1_000
                socket.connect(InetSocketAddress("127.0.0.1", uri.port), 1_000)
                socket.getOutputStream().write(("GET ${uri.rawPath} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nRange: bytes=0-0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                val status = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                    ?.split(' ')?.getOrNull(1)?.toIntOrNull()
                assertFalse("The retired opaque route must never return media or a redirect", status != null && status in 200..399)
            }
        } catch (_: IOException) {
            // Refused/reset/EOF is the expected behavior of a revoked local route.
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
