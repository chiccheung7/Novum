package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.FlagSet
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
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

    @Test fun simultaneousDefaultCuesAreStackedForBilingualSubtitles() {
        val cues = listOf(
            Cue.Builder().setText("中文").build(),
            Cue.Builder().setText("English").build(),
        )
        val normalized = normalizeDefaultSubtitleCues(cues)
        assertEquals(1, normalized.size)
        assertEquals("中文\nEnglish", normalized.single().text.toString())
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

    @Test fun bilingualCuesRenderOnSeparateLinesAndKeepTheirStyles() {
        fun styled(text: String, color: Int) = SpannableString(text).apply {
            setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val first = Cue.Builder().setText(styled("First language", Color.RED)).setSize(0.8f).build()
        val second = Cue.Builder().setText(styled("Second language", Color.GREEN)).setSize(0.8f).build()
        val normalized = normalizeDefaultSubtitleCues(listOf(first, second))
        assertEquals(first.size, normalized.single().size)
        val view = SubtitleView(ApplicationProvider.getApplicationContext<Context>())
        configureSubtitleView(view, normalized, CaptionStyleCompat.DEFAULT, 32f, 0.08f)
        view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1280, 720)
        val frame = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        val redRows = mutableSetOf<Int>()
        val greenRows = mutableSetOf<Int>()
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val pixel = frame.getPixel(x, y)
            if (Color.red(pixel) > 160 && Color.green(pixel) < 100 && Color.blue(pixel) < 100) redRows += y
            if (Color.green(pixel) > 160 && Color.red(pixel) < 100 && Color.blue(pixel) < 100) greenRows += y
        }
        assertTrue("First-language span must be rendered", redRows.isNotEmpty())
        assertTrue("Second-language span must be rendered", greenRows.isNotEmpty())
        assertTrue("The two language rows must not overlap", redRows.max() < greenRows.min())
    }

    @Test fun positionedBilingualCuesAreMergedWhenAssPlacesBothRowsTogether() {
        fun styled(text: String, color: Int) = SpannableString(text).apply {
            setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val cues = listOf(
            Cue.Builder().setText(styled("中文", Color.RED))
                .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLine(0.86f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
                .build(),
            Cue.Builder().setText(styled("English", Color.GREEN))
                .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLine(0.86f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
                .build(),
        )

        val normalized = normalizeSubtitleCues(cues)

        assertEquals(1, normalized.size)
        assertEquals("中文\nEnglish", normalized.single().text.toString())
        assertEquals(0.86f, normalized.single().line, 0.001f)

        val view = SubtitleView(ApplicationProvider.getApplicationContext<Context>())
        configureSubtitleView(view, normalized, CaptionStyleCompat.DEFAULT, 32f, 0f)
        view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1280, 720)
        val frame = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        val redRows = mutableSetOf<Int>()
        val secondaryRows = mutableSetOf<Int>()
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val pixel = frame.getPixel(x, y)
            if (Color.red(pixel) > 160 && Color.green(pixel) < 100 && Color.blue(pixel) < 100) redRows += y
            // SubtitleView composites the translucent secondary colour onto the black
            // surface before exposing pixels, so inspect the resulting light-gray glyph
            // rather than the source span's alpha channel.
            if (Color.red(pixel) in 130..220 && Color.green(pixel) in 130..220 &&
                Color.blue(pixel) in 130..220) secondaryRows += y
        }
        assertTrue("ASS-like first row must be rendered", redRows.isNotEmpty())
        assertTrue("ASS-like secondary row must use the translucent metadata colour", secondaryRows.isNotEmpty())
        assertTrue("ASS-like bilingual rows must not overlap", redRows.max() < secondaryRows.min())
    }

    @Test fun positionedCuesAtDifferentLocationsRemainIndependent() {
        val cues = listOf(
            Cue.Builder().setText("top sign")
                .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLine(0.15f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START)
                .build(),
            Cue.Builder().setText("bottom dialogue")
                .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLine(0.86f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
                .build(),
        )

        val normalized = normalizeSubtitleCues(cues)

        assertEquals(cues, normalized)
    }

    @Test fun samePositionCuesAreMergedEvenWhenAnotherPositionIsInterleaved() {
        val top = Cue.Builder().setText("top sign")
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(0.15f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START)
            .build()
        val first = Cue.Builder().setText("中文")
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(0.86f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
            .build()
        val second = Cue.Builder().setText("English")
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(0.86f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END)
            .build()

        val normalized = normalizeSubtitleCues(listOf(first, top, second))

        assertEquals(2, normalized.size)
        assertEquals("中文\nEnglish", normalized.first().text.toString())
        assertEquals(top, normalized[1])
    }

    @Test fun switchingSubtitleTracksCancelsDelayedCuesFromTheOldTrack() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val old = listOf(Cue.Builder().setText("old track").build())
        val next = listOf(Cue.Builder().setText("new track").build())
        scheduler.onTracksChanged(subtitleTracks(0))
        delivered.clear()
        scheduler.submit(old, 1_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        scheduler.onTracksChanged(subtitleTracks(1))
        assertTrue(delivered.single().isEmpty())
        scheduler.submit(next, 1_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals(listOf(emptyList<Cue>(), next), delivered)
    }

    @Test fun audioTrackChangesDoNotCancelTheCurrentSubtitleQueue() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        scheduler.onTracksChanged(subtitleTracks(0))
        delivered.clear()
        val cues = listOf(Cue.Builder().setText("keep this subtitle").build())
        scheduler.submit(cues, 1_000L)
        val audio = Tracks.Group(TrackGroup("audio", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()),
            false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        scheduler.onTracksChanged(Tracks(subtitleTracks(0).groups + audio))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals(listOf(cues), delivered)
    }

    private fun subtitleTracks(selected: Int): Tracks = Tracks(listOf(Tracks.Group(
        TrackGroup("text", *listOf("first", "second").map {
            Format.Builder().setId(it).setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build()
        }.toTypedArray()),
        false, intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED), BooleanArray(2) { it == selected },
    )))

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

    @Test fun subtitleDelayUsesMediaTimeAtDoubleSpeed() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val cues = listOf(Cue.Builder().setText("one media second later").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.setPlaybackSpeed(2f)
        scheduler.submit(cues, 1_000L)
        looper.idleFor(Duration.ofMillis(100))
        scheduler.submit(emptyList(), 1_000L)
        looper.idleFor(Duration.ofMillis(399))
        assertTrue(delivered.isEmpty())
        looper.idleFor(Duration.ofMillis(1))
        assertSame(cues, delivered.single())
        looper.idleFor(Duration.ofMillis(100))
        assertTrue(delivered.last().isEmpty())
        assertEquals(2, delivered.size)
    }

    @Test fun speedChangeReschedulesOnlyTheRemainingMediaDelay() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val cues = listOf(Cue.Builder().setText("keep the elapsed part").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.submit(cues, 1_000L)
        looper.idleFor(Duration.ofMillis(250))
        scheduler.setPlaybackSpeed(2f)
        looper.idleFor(Duration.ofMillis(374))
        assertTrue(delivered.isEmpty())
        looper.idleFor(Duration.ofMillis(1))
        assertSame(cues, delivered.single())
        looper.idleFor(Duration.ofMillis(1_000))
        assertEquals(1, delivered.size)
    }

    @Test fun speedChangeWhilePausedKeepsTheFrozenMediaDelay() {
        val delivered = mutableListOf<List<Cue>>()
        val scheduler = CueDelayScheduler(Handler(Looper.getMainLooper())) { delivered += it }
        val cues = listOf(Cue.Builder().setText("resume in the new speed").build())
        val looper = shadowOf(Looper.getMainLooper())
        scheduler.setPlaybackSpeed(2f)
        scheduler.submit(cues, 1_000L)
        looper.idleFor(Duration.ofMillis(250))
        scheduler.setRunning(false)
        scheduler.setPlaybackSpeed(0.5f)
        looper.idleFor(Duration.ofMillis(2_000))
        assertTrue(delivered.isEmpty())
        scheduler.setRunning(true)
        looper.idleFor(Duration.ofMillis(999))
        assertTrue(delivered.isEmpty())
        looper.idleFor(Duration.ofMillis(1))
        assertSame(cues, delivered.single())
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
