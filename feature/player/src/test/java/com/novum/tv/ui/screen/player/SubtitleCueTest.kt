package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.View
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.FlagSet
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubtitleCueTest {
    @Test fun bitmapCueHasAnActualDrawingPath() {
        val graphic = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val cue = Cue.Builder().setBitmap(graphic)
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(0.9f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setSize(0.2f).setBitmapHeight(0.1f).build()
        assertFalse(usesDefaultSubtitlePosition(cue))
        val view = SubtitleView(ApplicationProvider.getApplicationContext<Context>())
        configureSubtitleView(view, listOf(cue), CaptionStyleCompat.DEFAULT, 24f, 0f)
        view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1280, 720)
        val frame = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        assertTrue("Bitmap subtitle must produce pixels on the output frame", frame.getPixel(640, 600) == Color.MAGENTA)
        assertTrue(frame.getPixel(100, 100) != Color.MAGENTA)
    }

    @Test fun delayedCuesKeepBitmapPositionAndStyledTextWithoutFlattening() {
        val styled = SpannableString("styled text").apply { setSpan(ForegroundColorSpan(Color.RED), 0, 6, 0) }
        val cue = Cue.Builder().setText(styled).setPosition(0.25f).setLine(0.2f, Cue.LINE_TYPE_FRACTION).build()
        var delivered: List<Cue> = emptyList()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered = it }
        val cues = listOf(cue)
        scheduler.submit(cues, 100L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertSame(cues, delivered)
        assertSame(cue, delivered.single())
        assertFalse(usesDefaultSubtitlePosition(cue))
        assertTrue(usesDefaultSubtitlePosition(Cue.Builder().setText("dialogue").build()))
        scheduler.submit(emptyList(), 100L)
        scheduler.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertSame(cues, delivered)
    }

    @Test fun shortCuesRemainVisibleWhenTheirDurationIsShorterThanTheDelay() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val cues = listOf(Cue.Builder().setText("short dialogue").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.submit(cues, 1_000L)
        looper.idleFor(Duration.ofMillis(200))
        scheduler.submit(emptyList(), 1_000L)
        looper.idleFor(Duration.ofMillis(799))
        assertTrue(delivered.isEmpty())
        looper.idleFor(Duration.ofMillis(1))
        assertSame(cues, delivered.single())
        looper.idleFor(Duration.ofMillis(200))
        assertEquals(2, delivered.size)
        assertTrue(delivered.last().isEmpty())
    }

    @Test fun changingDelayCancelsTheOldSubtitleTimeline() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val old = listOf(Cue.Builder().setText("old timeline").build())
        val current = listOf(Cue.Builder().setText("current timeline").build())
        scheduler.submit(old, 1_000L)
        scheduler.submit(current, 100L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertSame(current, delivered.single())
    }

    @Test fun cancellationClearsAllQueuedSubtitleEvents() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        scheduler.submit(listOf(Cue.Builder().setText("first").build()), 1_000L)
        scheduler.submit(emptyList(), 1_000L)
        scheduler.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertTrue(delivered.isEmpty())
    }


    @Test fun pausedQueueKeepsRemainingDelayUntilPlaybackResumes() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val cues = listOf(Cue.Builder().setText("resume after the remaining delay").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.submit(cues, 1_000L)
        looper.idleFor(Duration.ofMillis(250))
        scheduler.setRunning(false)
        looper.idleFor(Duration.ofMillis(2_000))
        assertTrue(delivered.isEmpty())
        scheduler.setRunning(true)
        looper.idleFor(Duration.ofMillis(749))
        assertTrue(delivered.isEmpty())
        looper.idleFor(Duration.ofMillis(1))
        assertSame(cues, delivered.single())
    }

    @Test fun pausingDoesNotClearTheVisibleSubtitleBeforeItsRemainingDelay() {
        val cues = listOf(Cue.Builder().setText("visible while paused").build())
        var displayed: List<Cue> = emptyList()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { displayed = it }
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.submit(cues, 100L)
        looper.idleFor(Duration.ofMillis(100))
        scheduler.submit(emptyList(), 100L)
        looper.idleFor(Duration.ofMillis(40))
        scheduler.setRunning(false)
        looper.idleFor(Duration.ofMillis(2_000))
        assertSame(cues, displayed)
        scheduler.setRunning(true)
        looper.idleFor(Duration.ofMillis(59))
        assertSame(cues, displayed)
        looper.idleFor(Duration.ofMillis(1))
        assertTrue(displayed.isEmpty())
    }

    @Test fun cancelledTimelineCannotReturnAfterASeekWhilePaused() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val current = listOf(Cue.Builder().setText("new seek position").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.submit(listOf(Cue.Builder().setText("before seek").build()), 500L)
        looper.idleFor(Duration.ofMillis(200))
        scheduler.setRunning(false)
        scheduler.cancel()
        scheduler.submit(current, 500L)
        looper.idleFor(Duration.ofMillis(2_000))
        assertTrue(delivered.isEmpty())
        scheduler.setRunning(true)
        looper.idleFor(Duration.ofMillis(500))
        assertSame(current, delivered.single())
        looper.idleFor(Duration.ofMillis(2_000))
        assertEquals(1, delivered.size)
    }

    @Test fun playbackEventsSynchronizeInitialPauseAndHideBufferingWithoutAStateChange() {
        var playWhenReady = true
        var playbackState = Player.STATE_BUFFERING
        var playing = false
        val player = Proxy.newProxyInstance(
            Player::class.java.classLoader, arrayOf(Player::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "isPlaying" -> playing
                else -> null
            }
        } as Player
        var showBuffering = false
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val listener = PlaybackUiListener(
            onPlaying = scheduler::setRunning,
            onBuffering = { showBuffering = it },
        )
        val cues = listOf(Cue.Builder().setText("wait for ready").build())
        listener.synchronize(player)
        scheduler.submit(cues, 100L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(delivered.isEmpty())
        assertTrue(showBuffering)

        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onEvents(player, Player.Events(FlagSet.Builder().add(Player.EVENT_PLAY_WHEN_READY_CHANGED).build()))
        assertFalse("Pausing while still BUFFERING must hide the spinner", showBuffering)

        playWhenReady = true
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onEvents(player, Player.Events(FlagSet.Builder().add(Player.EVENT_PLAY_WHEN_READY_CHANGED).build()))
        assertTrue(showBuffering)
        playbackState = Player.STATE_READY
        playing = true
        listener.onPlaybackStateChanged(playbackState)
        listener.onIsPlayingChanged(playing)
        listener.onEvents(player, Player.Events(FlagSet.Builder().add(Player.EVENT_PLAYBACK_STATE_CHANGED).add(Player.EVENT_IS_PLAYING_CHANGED).build()))
        assertFalse(showBuffering)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertSame(cues, delivered.single())
    }

}
