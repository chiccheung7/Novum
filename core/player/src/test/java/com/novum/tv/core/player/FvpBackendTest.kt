package com.novum.tv.core.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FvpBackendTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val item = MediaItem.fromUri("https://source.invalid/video")
    private val route: (Uri) -> Uri = { Uri.parse("http://127.0.0.1:1234/opaque") }

    @Test fun missingFlutterHandshakeBecomesAnErrorInsteadOfBufferingForever() {
        val backend = FvpBackend(context, PlayerEngineOptions())
        try {
            backend.load(item, route, 43_000, false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FvpBackend.READY_TIMEOUT_MS - 1))
            assertEquals(Player.STATE_BUFFERING, backend.snapshot().state)
            assertNull(backend.snapshot().failure)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            val failed = backend.snapshot()
            assertEquals(Player.STATE_IDLE, failed.state)
            assertEquals(43_000, failed.positionMs)
            assertEquals(PlaybackException.ERROR_CODE_TIMEOUT, failed.failure?.errorCode)
            assertTrue(failed.failure?.cause is NativeBackendUnavailableException)
            assertFalse(failed.failure.toString().contains("source.invalid"))
        } finally { backend.release() }
    }

    @Test fun replacingPendingLoadResetsDeadlineAndOnlyTheCurrentAttemptFails() {
        val backend = FvpBackend(context, PlayerEngineOptions())
        try {
            backend.load(item, route, 1_000, true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(15_000))
            backend.load(item, route, 85_000, false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(15_000))
            assertNull(backend.snapshot().failure)
            assertEquals(85_000, backend.snapshot().positionMs)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_000))
            assertEquals(PlaybackException.ERROR_CODE_TIMEOUT, backend.snapshot().failure?.errorCode)
        } finally { backend.release() }
    }

    @Test fun stoppingOrReleasingCancelsPendingStartupErrors() {
        val backend = FvpBackend(context, PlayerEngineOptions())
        backend.load(item, route, 0, true)
        backend.stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FvpBackend.READY_TIMEOUT_MS))
        assertEquals(Player.STATE_IDLE, backend.snapshot().state)
        assertNull(backend.snapshot().failure)
        backend.load(item, route, 0, true)
        assertEquals(Player.STATE_BUFFERING, backend.snapshot().state)
        backend.release()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FvpBackend.READY_TIMEOUT_MS))
        assertNull(backend.snapshot().failure)
    }

    @Test fun absentOrInvalidBufferIsUnknownWhilePlayerPositionRemainsUsable() {
        listOf(null, -1, Double.NaN, Double.POSITIVE_INFINITY, "invalid").forEach { buffered ->
            val parsed = FvpSnapshotParser.parse(mapOf("state" to "ready", "positionMs" to 10_000, "bufferedPositionMs" to buffered))
            assertEquals(10_000, parsed.bufferedPositionMs)
            assertNull(parsed.runtimeStats.cacheAheadMs)
        }
        val measured = FvpSnapshotParser.parse(mapOf("positionMs" to 10_000, "bufferedPositionMs" to 25_000))
        assertEquals(15_000L, measured.runtimeStats.cacheAheadMs)
    }

    @Test fun runtimeInformationUsesMeasuredFieldsAndNeverInventsDecoderOrDropCounts() {
        val parsed = FvpSnapshotParser.parse(mapOf("state" to "ready", "sourceFps" to 23.976,
            "width" to 3840, "height" to 2160, "videoCodec" to "hevc", "videoOutput" to "SurfaceView"))
        assertEquals(3840, parsed.videoSize.width)
        assertEquals(2160, parsed.videoSize.height)
        assertEquals(23.976, parsed.runtimeStats.sourceFrameRate!!, 0.0001)
        assertEquals("hevc", parsed.runtimeStats.videoCodec)
        assertEquals("SurfaceView", parsed.runtimeStats.videoOutput)
        assertNull(parsed.runtimeStats.decoderName)
        assertNull(parsed.runtimeStats.droppedFrames)
        assertNull(FvpSnapshotParser.parse(mapOf("sourceFps" to Double.NaN)).runtimeStats.sourceFrameRate)
        assertNull(FvpSnapshotParser.parse(mapOf("videoCodec" to "https://private.invalid/token")).runtimeStats.videoCodec)
        assertEquals(0, FvpSnapshotParser.parse(mapOf("width" to Double.POSITIVE_INFINITY, "height" to 2160)).videoSize.width)
        assertNull(FvpSnapshotParser.parse(emptyMap<Any, Any>()).runtimeStats.pausedForCache)
    }

    @Test fun nativeFailureDetailsAreReplacedAndTrackMetadataIsBounded() {
        val parsed = FvpSnapshotParser.parse(mapOf("error" to mapOf("message" to "https://private.invalid/token"),
            "tracks" to listOf(
                mapOf("id" to "0", "type" to C.TRACK_TYPE_AUDIO, "channels" to 6, "mimeType" to "audio/ac3", "selected" to true),
                mapOf("id" to "invalid", "type" to 100),
                mapOf("id" to "x".repeat(100), "type" to C.TRACK_TYPE_TEXT),
                mapOf("id" to "external:1", "type" to C.TRACK_TYPE_TEXT, "label" to "x".repeat(500)))))
        assertEquals(2, parsed.tracks.size)
        assertEquals(6, parsed.tracks.first().channels)
        assertTrue(parsed.tracks.first().selected)
        assertEquals(256, parsed.tracks.last().label?.length)
        assertEquals(PlaybackException.ERROR_CODE_DECODING_FAILED, parsed.failure?.errorCode)
        assertFalse(parsed.failure.toString().contains("private.invalid"))
    }
}
