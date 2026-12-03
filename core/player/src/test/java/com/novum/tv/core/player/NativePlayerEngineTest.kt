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
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.data.settings.PlayerEngineType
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
        val engine = NativePlayerEngine(PlayerEngineType.Mpv, context, { ByteArrayDataSource(byteArrayOf()) }, PlayerEngineOptions()) {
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

    @Test fun clearMediaItemsStopsTheNativeStreamAndSurfaceCallsAfterReleaseAreSafe() {
        val backend = FakeBackend()
        val engine = engine(backend)
        engine.setMediaItem(MediaItem.fromUri("https://emby.invalid/video.ts"))
        engine.prepare()
        engine.clearMediaItems()
        assertNull(engine.currentMediaItem)
        assertEquals(Player.STATE_IDLE, engine.playbackState)
        engine.release()
        engine.setSubtitleSurface(null)
        engine.setAudioDelayMs(0)
        engine.setSubtitleDelayMs(0)
        assertTrue(backend.released)
    }

    private fun engine(backend: FakeBackend) = NativePlayerEngine(
        PlayerEngineType.LibVlc, context, { ByteArrayDataSource(byteArrayOf()) }, PlayerEngineOptions(),
    ) { backend }

    private class FakeBackend : NativeBackend {
        override var changed: () -> Unit = {}
        var current = NativeSnapshot()
        var item: MediaItem? = null
        var playing = false
        var time = 0L
        var rate = 1f
        var released = false
        val selected = mutableListOf<Pair<Int, String?>>()
        override fun load(item: MediaItem, route: (Uri) -> Uri, positionMs: Long, play: Boolean) {
            this.item = item; time = positionMs; playing = play
        }
        override fun play(value: Boolean) { playing = value }
        override fun seek(positionMs: Long) { time = positionMs }
        override fun setSpeed(speed: Float) { this.rate = speed }
        override fun setVolume(volume: Float) = Unit
        override fun setVideoSurface(surface: Surface?) = Unit
        override fun selectTrack(type: Int, id: String?) { selected += type to id }
        override fun setAudioDelayMs(delayMs: Long) = Unit
        override fun setSubtitleDelayMs(delayMs: Long) = Unit
        override fun snapshot() = current
        override fun stop() { playing = false }
        override fun release() { released = true }
    }
}
