package com.novum.tv.core.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.data.settings.PlayerEngineType
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativePlayerEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun nativeConstructionIsDeferredUntilPrepareAndMissingAbiBecomesPlayerError() {
        var attempts = 0
        val engine = NativePlayerEngine(PlayerEngineType.MdkExperimental, context, { ByteArrayDataSource(byteArrayOf()) }, PlayerEngineOptions()) {
            attempts++
            throw UnsatisfiedLinkError("test ABI is intentionally absent")
        }
        try {
            engine.setMediaItem(MediaItem.fromUri("https://emby.invalid/video.mkv"), 43_000)
            assertEquals(0, attempts)
            engine.prepare()
            assertEquals(1, attempts)
            assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, engine.playerError?.errorCode)
            assertEquals(43_000, engine.currentPosition)
        } finally { engine.release() }
    }

    @Test fun bridgeKeepsMediaTagSeekPausedIntentSpeedAndTracksWithoutAnExoPlayer() {
        val backend = FakeBackend()
        val engine = engine(backend)
        val marker = Any()
        val item = MediaItem.Builder().setUri("https://emby.invalid/video.mkv").setTag(marker).build()
        val seeks = mutableListOf<Int>()
        engine.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) { seeks += reason }
        })
        try {
            engine.playWhenReady = false
            engine.setMediaItem(item, 42_000)
            engine.prepare()
            assertSame(item, backend.item)
            assertFalse(backend.playing)
            assertEquals(42_000, backend.time)
            assertSame(marker, engine.currentMediaItem?.localConfiguration?.tag)
            backend.current = NativeSnapshot(42_000, 120_000, 50_000, Player.STATE_READY,
                tracks = listOf(
                    NativeTrack("audio:2", C.TRACK_TYPE_AUDIO, "Original", "en", MimeTypes.AUDIO_RAW, 6, true),
                    NativeTrack("audio:7", C.TRACK_TYPE_AUDIO, "Dub", "ja", MimeTypes.AUDIO_RAW, 2, false),
                    NativeTrack("text:4", C.TRACK_TYPE_TEXT, "Simplified", "zh-Hans", MimeTypes.APPLICATION_SUBRIP, selected = true),
                ))
            backend.changed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Player.STATE_READY, engine.playbackState)
            assertEquals(120_000, engine.duration)
            assertEquals(3, engine.currentTracks.groups.size)
            val audio = engine.currentTracks.groups.first { it.mediaTrackGroup.id == "audio:7" }
            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(audio.mediaTrackGroup, 0)).build()
            assertEquals(C.TRACK_TYPE_AUDIO to "audio:7", backend.selected.last())
            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            assertEquals(C.TRACK_TYPE_TEXT to null, backend.selected.last())
            engine.seekTo(68_000)
            assertEquals(68_000, backend.time)
            assertTrue(seeks.contains(Player.DISCONTINUITY_REASON_SEEK))
            engine.setPlaybackSpeed(1.5f)
            assertEquals(1.5f, backend.rate, 0.001f)
            assertFalse(engine.playWhenReady)
        } finally { engine.release() }
        assertTrue(backend.released)
    }

    @Test fun clearMediaItemsStopsTheNativeStreamAndControlsAfterReleaseAreSafe() {
        val backend = FakeBackend()
        val engine = engine(backend)
        engine.setMediaItem(MediaItem.fromUri("https://emby.invalid/video.ts"))
        engine.prepare()
        engine.clearMediaItems()
        assertNull(engine.currentMediaItem)
        assertEquals(Player.STATE_IDLE, engine.playbackState)
        engine.release()
        engine.setAudioDelayMs(0)
        engine.setSubtitleDelayMs(0)
        assertTrue(backend.released)
    }

    @Test fun volumeSurvivesDeferredBackendCreationAndItemReplacement() {
        val backend = FakeBackend()
        val engine = engine(backend)
        try {
            engine.volume = 0.35f
            assertEquals(0.35f, engine.volume, 0.001f)
            engine.setMediaItem(MediaItem.fromUri("https://emby.invalid/video.mkv"))
            engine.prepare()
            assertEquals(0.35f, backend.volumeLevel, 0.001f)
            engine.volume = 0.7f
            assertEquals(0.7f, engine.volume, 0.001f)
            assertEquals(0.7f, backend.volumeLevel, 0.001f)
            engine.setMediaItem(MediaItem.fromUri("https://emby.invalid/next.mkv"))
            engine.prepare()
            assertEquals(0.7f, backend.volumeLevel, 0.001f)
            assertEquals(0.7f, engine.volume, 0.001f)
        } finally { engine.release() }
    }

    @Test fun runtimeStatsReuseTheNativeSampleAndResetBetweenPlaybackAttempts() {
        val backend = FakeBackend()
        val engine = engine(backend)
        val measured = EngineRuntimeStats(decoderName = "h264", decoderMode = VideoDecoderMode.Hardware,
            hardwareDecoder = "AMediaCodec", droppedFrames = 7, decoderDroppedFrames = 2, cacheAheadMs = 12_000)
        try {
            assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
            engine.setMediaItem(MediaItem.fromUri("https://private.invalid/movie?api_key=never-in-stats"))
            engine.prepare()
            backend.current = NativeSnapshot(state = Player.STATE_READY, runtimeStats = measured)
            backend.changed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(measured, engine.runtimeStats())
            val snapshots = backend.snapshotCount
            repeat(100) { assertEquals(measured, engine.runtimeStats()) }
            assertEquals(snapshots, backend.snapshotCount)
            assertFalse(engine.runtimeStats().toString().contains("never-in-stats"))
            engine.stop()
            backend.changed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
            engine.setMediaItem(MediaItem.fromUri("https://private.invalid/next"))
            assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
            backend.current = NativeSnapshot(state = Player.STATE_BUFFERING)
            engine.prepare()
            backend.changed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
            engine.clearMediaItems()
            assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
        } finally { engine.release() }
        assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
    }

    @Test fun nativeEventBurstsQueueOnlyOneRefresh() {
        val backend = FakeBackend()
        val engine = engine(backend)
        try {
            shadowOf(Looper.getMainLooper()).idle()
            engine.setMediaItem(MediaItem.fromUri("https://example.invalid/video"))
            engine.prepare()
            backend.current = NativeSnapshot(state = Player.STATE_READY)
            val before = backend.snapshotCount
            repeat(10_000) { backend.changed() }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(before + 1, backend.snapshotCount)
        } finally { engine.release() }
    }

    @Test fun externalSubtitleFailureKeepsReadyVideoAndNeverUsesItsSuffixForClassification() {
        val backend = FakeBackend()
        val source = ByteArrayDataSource(byteArrayOf(0))
        val engine = NativePlayerEngine(PlayerEngineType.MdkExperimental, context, { object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long = throw IOException("private source URL must not be logged")
        } }, PlayerEngineOptions()) { backend }
        val video = Uri.parse("https://emby.invalid/video.srt")
        val subtitle = Uri.parse("https://emby.invalid/download?api_key=private")
        try {
            engine.setMediaItem(MediaItem.Builder().setUri(video).setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(subtitle).setMimeType(MimeTypes.APPLICATION_SUBRIP).build(),
            )).build())
            engine.prepare()
            backend.current = NativeSnapshot(state = Player.STATE_READY)
            backend.changed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(502, responseCode(backend.route!!(subtitle)))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("An optional external subtitle must not poison the playing video", engine.playerError)
            assertEquals(Player.STATE_READY, engine.playbackState)
            assertEquals(502, responseCode(backend.route!!(video)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED, engine.playerError?.errorCode)
        } finally { engine.release() }
    }

    @Test fun aMainMediaUriDuplicatedInSubtitleMetadataStillRemainsRequired() {
        val backend = FakeBackend()
        val source = ByteArrayDataSource(byteArrayOf(0))
        val engine = NativePlayerEngine(PlayerEngineType.MdkExperimental, context, { object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long = throw IOException("fixture unavailable")
        } }, PlayerEngineOptions()) { backend }
        val uri = Uri.parse("https://emby.invalid/resource")
        try {
            engine.setMediaItem(MediaItem.Builder().setUri(uri).setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(MimeTypes.APPLICATION_SUBRIP).build(),
            )).build())
            engine.prepare()
            assertEquals(502, responseCode(backend.route!!(uri)))
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(engine.playerError)
        } finally { engine.release() }
    }

    private fun responseCode(uri: Uri): Int {
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        connection.connectTimeout = 1_000
        connection.readTimeout = 2_000
        return try { connection.responseCode } finally { connection.disconnect() }
    }

    private fun engine(backend: FakeBackend) = NativePlayerEngine(
        PlayerEngineType.MdkExperimental, context, { ByteArrayDataSource(byteArrayOf()) }, PlayerEngineOptions(),
    ) { backend }

    private class FakeBackend : NativeBackend {
        override var changed: () -> Unit = {}
        var current = NativeSnapshot()
        var item: MediaItem? = null
        var playing = false
        var time = 0L
        var rate = 1f
        var volumeLevel = 1f
        var released = false
        var snapshotCount = 0
        val selected = mutableListOf<Pair<Int, String?>>()
        var loads = 0
        var route: ((Uri) -> Uri)? = null
        override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
            this.item = item; this.route = route; time = positionMs; playing = play; loads++
        }
        override fun play(value: Boolean) { playing = value }
        override fun seek(positionMs: Long) { time = positionMs }
        override fun setSpeed(speed: Float) { this.rate = speed }
        override fun setVolume(volume: Float) { this.volumeLevel = volume }
        override fun setVideoSurface(surface: Surface?) = Unit
        override fun selectTrack(type: Int, id: String?) { selected += type to id }
        override fun setAudioDelayMs(delayMs: Long) = Unit
        override fun setSubtitleDelayMs(delayMs: Long) = Unit
        override fun snapshot(): NativeSnapshot { snapshotCount++; return current }
        override fun stop() { playing = false }
        override fun release() { released = true }
    }
}
