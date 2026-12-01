package com.novum.tv.core.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.peerless2012.ass.AssTexType
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real Media3 sidecar loading, JNI, clock updates and ASS -> SRT -> off handover. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibassPlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun embeddedAssReceivesRawMatroskaSamplesRatherThanLosingItsDialogue() {
        val directory = File(context.cacheDir, "novum-matroska-test-${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "embedded.mkv").apply {
            // The private header contains no Dialogue: line, so pixels prove raw block delivery.
            writeBytes(MinimalAssMatroska.create(ASS.substringBefore("Dialogue:")))
        }
        lateinit var player: ExoPlayer
        lateinit var session: LibassSession
        var ownedPlayer: ExoPlayer? = null
        var emittedCues = 0
        try {
            instrumentation.runOnMainSync {
                session = checkNotNull(LibassSession.createIfAvailable())
                player = session.buildPlayer(ExoPlayer.Builder(context), DefaultDataSource.Factory(context), DefaultRenderersFactory(context))
                ownedPlayer = player
                player.addListener(object : Player.Listener {
                    override fun onCues(cueGroup: CueGroup) { emittedCues += cueGroup.cues.size }
                })
                player.setMediaItem(MediaItem.Builder().setUri(android.net.Uri.fromFile(file))
                    .setMimeType(MimeTypes.VIDEO_MATROSKA).build())
                player.prepare()
            }
            await(player) { it.playbackState == Player.STATE_READY && LibassSession.isAssSelected(it.currentTracks) && session.handler.track != null }
            instrumentation.runOnMainSync {
                val renderer = checkNotNull(session.handler.render)
                assertNotNull(session.handler.track)
                renderer.setStorageSize(640, 360)
                renderer.setFrameSize(640, 360)
                assertFalse("Raw S_TEXT/ASS block must become actual native glyphs",
                    renderer.renderFrame(800, AssTexType.BITMAP_RGBA)?.images.isNullOrEmpty())
                assertEquals("Embedded ASS must not emit a second Media3 subtitle image", 0, emittedCues)
            }
        } finally {
            instrumentation.runOnMainSync { ownedPlayer?.let { it.release(); session.release(it) } }
            directory.deleteRecursively()
        }
    }

    @Test
    fun externalAssIsNativeOnlyAndSeekingThenSwitchingToSrtLeavesNoNativeTrack() {
        val directory = File(context.cacheDir, "novum-libass-test-${System.nanoTime()}").apply { mkdirs() }
        val audio = File(directory, "silence.wav").apply { writeBytes(silentWav()) }
        val ass = File(directory, "styled.ass").apply { writeText(ASS) }
        val srt = File(directory, "plain.srt").apply { writeText("1\n00:00:00,000 --> 00:00:03,000\nPlain subtitle\n") }
        lateinit var player: ExoPlayer
        lateinit var session: LibassSession
        var ownedPlayer: ExoPlayer? = null
        var textCueCount = 0
        try {
            instrumentation.runOnMainSync {
                session = checkNotNull(LibassSession.createIfAvailable()) { "Packaged libass JNI must load on Android" }
                player = session.buildPlayer(
                    ExoPlayer.Builder(context), DefaultDataSource.Factory(context), DefaultRenderersFactory(context),
                )
                ownedPlayer = player
                assertSame(session, LibassSession.forPlayer(player))
                player.addListener(object : Player.Listener {
                    override fun onCues(cueGroup: CueGroup) {
                        if (cueGroup.cues.any { !it.text.isNullOrEmpty() || it.bitmap != null }) textCueCount++
                    }
                })
                player.setMediaItem(item(audio, ass, MimeTypes.TEXT_SSA, "ass"))
                player.prepare()
            }
            await(player) { it.playbackState == Player.STATE_READY && LibassSession.isAssSelected(it.currentTracks) && session.handler.track != null }
            instrumentation.runOnMainSync {
                assertNotNull("Raw ASS parser must select a native track", session.handler.track)
                assertEquals("ASS overlay must not also emit Media3 cues", 0, textCueCount)
                player.seekTo(1_000)
            }
            await(player) { it.playbackState == Player.STATE_READY && it.currentPosition == 1_000L }
            instrumentation.runOnMainSync {
                session.setSubtitleDelayMs(200)
                session.setFontScale(1.25f)
                assertEquals(200_000L, session.handler.subtitleDelayUs)
                assertEquals("Paused refresh uses media time, not uptime", 1_000_000L, session.handler.videoTime)
                val renderer = checkNotNull(session.handler.render)
                renderer.setFrameSize(640, 360)
                val frame = renderer.renderFrame(800, AssTexType.BITMAP_RGBA)
                assertFalse("Actual libass/JNI must produce subtitle pixels", frame?.images.isNullOrEmpty())
                context.assets.open("licenses/libass/FriBidi-LGPL-2.1.txt").use {
                    assertTrue("APK must contain native dependency licenses", it.readBytes().size > 20_000)
                }
                player.setMediaItem(item(audio, srt, MimeTypes.APPLICATION_SUBRIP, "srt"))
                player.prepare()
            }
            await(player) { it.playbackState == Player.STATE_READY && it.currentTracks.groups.any { group -> group.type == C.TRACK_TYPE_TEXT && group.isSelected } }
            instrumentation.runOnMainSync {
                assertFalse(LibassSession.isAssSelected(player.currentTracks))
                assertNull("Switching to SRT must detach the old native track", session.handler.track)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
            await(player) { it.currentTracks.groups.none { group -> group.type == C.TRACK_TYPE_TEXT && group.isSelected } }
        } finally {
            instrumentation.runOnMainSync {
                ownedPlayer?.let { owner ->
                    owner.release()
                    session.release(owner)
                    assertNull(LibassSession.forPlayer(owner))
                }
            }
            directory.deleteRecursively()
        }
    }

    private fun await(player: ExoPlayer, ready: (ExoPlayer) -> Boolean) {
        val latch = CountDownLatch(1)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        // External subtitles can finish loading after the audio has already reached READY.
        // Native completion does not necessarily emit a new Media3 Player event.
        val poll = object : Runnable {
            override fun run() {
                if (ready(player) || player.playerError != null) latch.countDown()
                else main.postDelayed(this, 20)
            }
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (ready(player as ExoPlayer) || player.playerError != null) latch.countDown()
            }
        }
        instrumentation.runOnMainSync { player.addListener(listener); poll.run() }
        val completed = latch.await(20, TimeUnit.SECONDS)
        instrumentation.runOnMainSync {
            main.removeCallbacks(poll)
            player.removeListener(listener)
            assertTrue("Timed out waiting for Media3 subtitle handover", completed)
            assertNull("Media3 playback error", player.playerError)
            assertTrue("Media3 did not reach the expected subtitle state", ready(player))
        }
    }

    private fun item(audio: File, subtitle: File, mime: String, id: String): MediaItem =
        MediaItem.Builder().setUri(android.net.Uri.fromFile(audio)).setMediaId(id)
            .setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(subtitle))
                    .setId("external-$id").setMimeType(mime).setLanguage("en")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
            )).build()

    private fun silentWav(): ByteArray {
        val size = 16_000 * 2 * 3
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(16_000); putInt(32_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(size)
        }.array()
    }

    private companion object {
        val ASS = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 640
            PlayResY: 360
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Roboto,36,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,16,1
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:00.00,0:00:03.00,Default,,0,0,0,,Native ASS subtitle
        """.trimIndent()
    }
}
