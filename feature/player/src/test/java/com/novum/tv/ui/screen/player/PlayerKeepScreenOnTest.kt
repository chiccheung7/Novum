package com.novum.tv.ui.screen.player

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerKeepScreenOnTest {
    @Test
    fun readyPlaybackKeepsScreenOnAndManualPauseReleasesIt() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        assertTrue(view.keepScreenOn)

        player.playWhenReady = false
        player.emit { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        assertFalse(view.keepScreenOn)
        player.playWhenReady = true
        player.emit { onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        assertTrue(view.keepScreenOn)
        remove()
    }

    @Test
    fun bufferingKeepsScreenOnButIdleAndEndedDoNot() {
        val owner = TestOwner()
        val player = FakePlayer(playbackState = Player.STATE_BUFFERING)
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        assertTrue(view.keepScreenOn)

        listOf(Player.STATE_IDLE, Player.STATE_ENDED, Player.STATE_READY).forEach { state ->
            player.playbackState = state
            player.emit { onPlaybackStateChanged(state) }
            if (state == Player.STATE_READY) assertTrue(view.keepScreenOn) else assertFalse(view.keepScreenOn)
        }
        remove()
    }

    @Test
    fun backgroundAndPausedLifecycleReleaseScreenUntilResumed() {
        val owner = TestOwner(Lifecycle.State.CREATED)
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        assertFalse(view.keepScreenOn)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertFalse(view.keepScreenOn)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertTrue(view.keepScreenOn)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        assertFalse(view.keepScreenOn)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(view.keepScreenOn)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertFalse(view.keepScreenOn)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertTrue(view.keepScreenOn)
        remove()
    }

    @Test
    fun stoppedPlayerCannotKeepScreenOnAfterAutomaticFallback() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        player.emit { onIsPlayingChanged(true) }
        assertFalse(view.keepScreenOn)
        remove()
    }

    @Test
    fun suppressedPlaybackReleasesScreenUntilAudioFocusReturns() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        player.suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        player.emit { onPlaybackSuppressionReasonChanged(player.suppressionReason) }
        assertFalse(view.keepScreenOn)
        player.suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        player.emit { onPlaybackSuppressionReasonChanged(player.suppressionReason) }
        assertTrue(view.keepScreenOn)
        remove()
    }

    @Test
    fun fatalPlaybackErrorReleasesScreenEvenBeforeIdleEvent() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        player.error = PlaybackException("Failed", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        player.emit { onPlayerErrorChanged(player.error) }
        assertFalse(view.keepScreenOn)
        remove()
    }

    @Test
    fun disposingRestoresHostAndUnregistersEveryListener() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView()
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        assertTrue(view.keepScreenOn)
        val staleListener = player.listeners.single()
        remove()
        remove()
        assertFalse(view.keepScreenOn)
        assertTrue(player.listeners.isEmpty())
        assertTrue(owner.registry.observerCount == 0)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        staleListener.onIsPlayingChanged(true)
        assertFalse(view.keepScreenOn)
    }

    @Test
    fun hostExistingScreenOnRequestSurvivesPauseAndDisposal() {
        val owner = TestOwner()
        val player = FakePlayer()
        val view = newView().apply { keepScreenOn = true }
        val remove = observePlayerKeepScreenOn(player.instance, owner.lifecycle, view)
        player.playWhenReady = false
        player.emit { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertTrue(view.keepScreenOn)
        remove()
        assertTrue(view.keepScreenOn)
    }

    @Test
    fun replacementPlayerCanAcquireSameHostAfterOldLeaseReleased() {
        val owner = TestOwner()
        val first = FakePlayer()
        val view = newView()
        val removeFirst = observePlayerKeepScreenOn(first.instance, owner.lifecycle, view)
        assertTrue(view.keepScreenOn)
        removeFirst()
        val replacement = FakePlayer(playWhenReady = false)
        val removeReplacement = observePlayerKeepScreenOn(replacement.instance, owner.lifecycle, view)
        assertFalse(view.keepScreenOn)
        replacement.playWhenReady = true
        replacement.emit { onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        assertTrue(view.keepScreenOn)
        removeReplacement()
        assertFalse(view.keepScreenOn)
    }

    @Test
    fun overlappingPausedPageDoesNotInheritOldPagesTemporaryRequest() {
        val owner = TestOwner()
        val first = FakePlayer()
        val replacement = FakePlayer(playWhenReady = false)
        val view = newView()
        val removeFirst = observePlayerKeepScreenOn(first.instance, owner.lifecycle, view)
        val removeReplacement = observePlayerKeepScreenOn(replacement.instance, owner.lifecycle, view)
        assertTrue(view.keepScreenOn)
        removeFirst()
        assertFalse(view.keepScreenOn)
        replacement.playWhenReady = true
        replacement.emit { onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        assertTrue(view.keepScreenOn)
        removeReplacement()
        assertFalse(view.keepScreenOn)
    }

    @Test
    fun overlappingPlayingPagesReleaseOnlyAfterLastActiveRequest() {
        val owner = TestOwner()
        val first = FakePlayer()
        val replacement = FakePlayer()
        val view = newView()
        val removeFirst = observePlayerKeepScreenOn(first.instance, owner.lifecycle, view)
        val removeReplacement = observePlayerKeepScreenOn(replacement.instance, owner.lifecycle, view)
        removeFirst()
        assertTrue(view.keepScreenOn)
        removeReplacement()
        assertFalse(view.keepScreenOn)
    }

    private fun newView() = View(ApplicationProvider.getApplicationContext())

    private class TestOwner(initialState: Lifecycle.State = Lifecycle.State.RESUMED) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle get() = registry
    }

    private class FakePlayer(
        var playWhenReady: Boolean = true,
        var playbackState: Int = Player.STATE_READY,
    ) {
        var suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        var error: PlaybackException? = null
        val listeners = mutableListOf<Player.Listener>()
        val instance: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, arguments ->
            when (method.name) {
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "getPlaybackSuppressionReason" -> suppressionReason
                "getPlayerError" -> error
                "addListener" -> { listeners += arguments!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= arguments!![0] as Player.Listener; null }
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player

        fun emit(block: Player.Listener.() -> Unit) = listeners.toList().forEach(block)
    }
}
