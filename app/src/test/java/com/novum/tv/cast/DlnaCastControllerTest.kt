package com.novum.tv.cast

import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.cast.CastTransportState
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DlnaCastControllerTest {
    private fun receiver() = DlnaCastController(ApplicationProvider.getApplicationContext()).apply {
        setMedia("http://192.168.1.45:9000/movie.mp4", "Movie", "video/mp4")
    }

    @Test
    fun uiIgnoresRoutineProgressButStillGetsRemoteSeekAndStop() = runTest {
        val controller = receiver()
        val positions = mutableListOf<Long?>()
        val model = CastViewModel(controller)
        backgroundScope.launch { model.activeSession.collect { positions.add(it?.positionMs) } }
        yield()
        controller.play()
        yield()
        repeat(10) { tick ->
            controller.updatePlayer(requireNotNull(controller.session.value), (tick + 1) * 1000L, 60000L, true)
            yield()
        }
        assertEquals(10_000L, controller.session.value?.positionMs)
        controller.seek(25_000L)
        yield()
        controller.stop()
        yield()
        assertEquals(listOf(null, 0L, 25_000L, null), positions)
    }

    @Test
    fun stagingDoesNotStartPlaybackAndEarlySeekSurvivesPlayAndPause() {
        val controller = receiver()
        val staged = requireNotNull(controller.session.value)
        assertFalse(staged.started)
        controller.updatePlayer(staged, 500L, 1_000L, true)
        assertEquals(staged, controller.session.value)
        controller.seek(30_000L)
        controller.play()
        controller.pause()
        val paused = requireNotNull(controller.session.value)
        assertTrue(paused.started)
        assertEquals(CastTransportState.PAUSED, paused.transportState)
        assertEquals(30_000L, paused.positionMs)
        assertEquals(1L, paused.seekRevision)
    }

    @Test
    fun stalePositionCannotUndoNewSeekOrPause() {
        val controller = receiver()
        controller.play()
        val playing = requireNotNull(controller.session.value)
        controller.updatePlayer(playing, 200L, 8_000L, true)
        controller.seek(12_000L)
        controller.pause()
        controller.updatePlayer(playing, 500L, 8_000L, true)
        val paused = requireNotNull(controller.session.value)
        assertEquals(8_000L, paused.positionMs)
        assertEquals(CastTransportState.PAUSED, paused.transportState)
        controller.updatePlayer(paused, 3_000L, 8_000L, true)
        assertEquals(CastTransportState.PLAYING, controller.session.value?.transportState)
    }

    @Test
    fun lateEventsFromOldPlayerCannotModifyNewSessionOrResurrectStoppedMedia() {
        val controller = receiver()
        controller.play()
        val old = requireNotNull(controller.session.value)
        controller.setMedia("https://media.example/movie.mp4", "New", "video/mp4")
        controller.play()
        val next = requireNotNull(controller.session.value)
        controller.updatePlayer(old, 5_000L, 6_000L, false)
        controller.playbackFailed(old.id, 800L)
        assertFalse(controller.requestPlay(old.id))
        assertFalse(controller.seek(2_000L, old.id))
        assertFalse(controller.pause(old.id))
        controller.stopPlayer(old.id)
        assertEquals(next, controller.session.value)
        controller.stop()
        controller.stop()
        controller.updatePlayer(next, 800L, 900L, true)
        controller.play()
        assertNull(controller.session.value)
    }

    @Test
    fun failedMediaOnlyRestartsOnExplicitRetryOrPlay() {
        val controller = receiver()
        controller.play()
        val source = requireNotNull(controller.session.value)
        controller.playbackFailed(source.id, 2_000L)
        controller.updatePlayer(source, 0L, null, true)
        assertEquals(CastTransportState.ERROR, controller.session.value?.transportState)
        controller.play()
        val retry = requireNotNull(controller.session.value)
        assertEquals(CastTransportState.PLAYING, retry.transportState)
        assertEquals(2_000L, retry.positionMs)
        assertEquals(1L, retry.retryRevision)
    }
}
