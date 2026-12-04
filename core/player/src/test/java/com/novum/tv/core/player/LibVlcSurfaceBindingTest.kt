package com.novum.tv.core.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.videolan.libvlc.AWindow

/** Exercises the actual Maven AWindow implementation, without mocking its state machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class LibVlcSurfaceBindingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun upstreamTwoRawSurfacesReproduceTheInvalidStateCrash() {
        val fixture = Fixture()
        val otherTexture = SurfaceTexture(0)
        val other = Surface(otherTexture)
        try {
            assertTrue(fixture.video.isValid)
            assertTrue(other.isValid)
            fixture.window.setVideoSurface(fixture.video, null)
            fixture.window.setSubtitlesSurface(other, null)
            val crash = assertThrows(IllegalArgumentException::class.java) { fixture.window.attachViews() }
            assertEquals("invalid state", crash.message)
        } finally {
            fixture.close()
            other.release()
            otherTexture.release()
        }
    }

    @Test fun videoThenRealSubtitleViewAttachWithoutDuplicateReadyTransition() {
        Fixture().use { fixture ->
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            assertTrue(fixture.window.areViewsAttached())
            assertEquals(2, fixture.created)
            assertEquals(1, fixture.destroyed)
            assertEquals(1, callbacks(fixture.subtitles).size)
        }
    }

    @Test fun realSubtitleViewThenVideoAlsoAttachOnce() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            assertFalse(fixture.window.areViewsAttached())
            fixture.binding.setVideoSurface(fixture.video)
            assertTrue(fixture.window.areViewsAttached())
            assertEquals(1, fixture.created)
            assertEquals(1, callbacks(fixture.subtitles).size)
        }
    }

    @Test fun lateOldSubtitleDestroyedCallbackCannotDetachTheReplacementVideoOutput() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            val alreadyDispatched = callbacks(fixture.subtitles)
            // UI's callback removes the subtitle view first. Android may still invoke
            // the old AWindow callback from its snapshot of this same dispatch.
            fixture.binding.setSubtitleSurfaceView(null)
            alreadyDispatched.forEach { it.surfaceDestroyed(fixture.subtitles.holder) }
            assertFalse(fixture.window.areViewsAttached())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(fixture.window.areViewsAttached())
            assertTrue(callbacks(fixture.subtitles).isEmpty())

            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            assertTrue(fixture.window.areViewsAttached())
            assertEquals(1, callbacks(fixture.subtitles).size)
        }
    }

    @Test fun sameVideoSurfaceCanReattachAfterAWindowAutomaticallyDetached() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            callbacks(fixture.subtitles).forEach { it.surfaceDestroyed(fixture.subtitles.holder) }
            assertFalse(fixture.window.areViewsAttached())
            fixture.binding.setVideoSurface(fixture.video)
            assertTrue(fixture.window.areViewsAttached())
            assertEquals(2, fixture.created)
        }
    }

    @Test fun recreatedSubtitleViewReattachesBothOutputsWithoutIntermediateVideoOnlyOutput() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            callbacks(fixture.subtitles).forEach { it.surfaceDestroyed(fixture.subtitles.holder) }
            assertFalse(fixture.window.areViewsAttached())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(fixture.window.areViewsAttached())
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            assertTrue(fixture.window.areViewsAttached())
            assertEquals(2, fixture.created)
            assertEquals(1, callbacks(fixture.subtitles).size)
        }
    }

    @Test fun videoSurfaceRecreationKeepsTheRealSubtitleView() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.setVideoSurface(null)
            assertFalse(fixture.window.areViewsAttached())
            val texture = SurfaceTexture(0)
            val replacement = Surface(texture)
            try {
                fixture.binding.setVideoSurface(replacement)
                assertTrue(fixture.window.areViewsAttached())
                assertEquals(1, callbacks(fixture.subtitles).size)
                assertEquals(2, fixture.created)
            } finally {
                fixture.binding.setVideoSurface(null)
                replacement.release()
                texture.release()
            }
        }
    }

    @Test fun videoWithoutSubtitlesAndRepeatedUpdatesAreSafeAfterRelease() {
        Fixture().use { fixture ->
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.setSubtitleSurfaceView(null)
            fixture.binding.attach()
            assertEquals(1, fixture.created)
            fixture.binding.release()
            fixture.binding.release()
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.attach()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(fixture.window.areViewsAttached())
            assertTrue(callbacks(fixture.subtitles).isEmpty())
            assertEquals(1, fixture.created)
            assertEquals(1, fixture.destroyed)
        }
    }

    @Test fun releaseCancelsAQueuedReattachAfterSubtitleRemoval() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.setSubtitleSurfaceView(null)
            fixture.binding.release()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(fixture.window.areViewsAttached())
            assertEquals(1, fixture.created)
        }
    }

    @Test fun readinessFollowsBothRealSurfaceCallbacksAndRelease() {
        Fixture().use { fixture ->
            assertFalse(fixture.binding.isReady)
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            assertTrue(fixture.binding.isReady)
            assertEquals(1, fixture.readyNotifications)
            callbacks(fixture.subtitles).forEach { it.surfaceDestroyed(fixture.subtitles.holder) }
            assertFalse(fixture.binding.isReady)
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            assertTrue(fixture.binding.isReady)
            assertEquals(2, fixture.readyNotifications)
            fixture.binding.setVideoSurface(null)
            assertFalse(fixture.binding.isReady)
            fixture.binding.release()
            fixture.binding.setVideoSurface(fixture.video)
            assertFalse(fixture.binding.isReady)
            assertEquals(2, fixture.readyNotifications)
        }
    }

    @Test fun replacementWaitsUntilThePreviousNativeOutputHasRetired() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            assertTrue(fixture.binding.isReady)
            fixture.waitForRetirementOnDestroy = true
            fixture.binding.setVideoSurface(null)
            assertFalse(fixture.window.areViewsAttached())
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.attach()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("A valid Java surface must not bypass native vout retirement", fixture.window.areViewsAttached())
            assertFalse(fixture.binding.isReady)
            assertEquals(1, fixture.created)

            fixture.allowAttach = true
            fixture.binding.attach()
            assertTrue(fixture.binding.isReady)
            assertEquals(2, fixture.created)
            assertEquals(1, callbacks(fixture.subtitles).size)
        }
    }

    @Test fun releaseWhileWaitingForNativeRetirementDoesNotPublishSurfacesLater() {
        Fixture().use { fixture ->
            fixture.binding.setSubtitleSurfaceView(fixture.subtitles)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.waitForRetirementOnDestroy = true
            fixture.binding.setVideoSurface(null)
            fixture.binding.setVideoSurface(fixture.video)
            fixture.binding.release()
            fixture.allowAttach = true
            fixture.binding.attach()
            assertFalse(fixture.window.areViewsAttached())
            assertFalse(fixture.binding.isReady)
            assertEquals(1, fixture.created)
            assertTrue(callbacks(fixture.subtitles).isEmpty())
        }
    }

    private fun callbacks(view: SurfaceView): List<SurfaceHolder.Callback> =
        shadowOf(view).fakeSurfaceHolder.callbacks.toList()

    private inner class Fixture : AutoCloseable {
        var created = 0
        var destroyed = 0
        var readyNotifications = 0
        var allowAttach = true
        var waitForRetirementOnDestroy = false
        val texture = SurfaceTexture(0)
        val video = Surface(texture)
        private val subtitleTexture = SurfaceTexture(0)
        private val subtitleSurface = Surface(subtitleTexture)
        val subtitles = ReadySurfaceView(context, subtitleSurface)
        val window = AWindow(object : AWindow.SurfaceCallback {
            override fun onSurfacesCreated(vout: AWindow) { created++ }
            override fun onSurfacesDestroyed(vout: AWindow) { destroyed++ }
        })
        val binding = LibVlcSurfaceBinding(
            window,
            canAttach = { allowAttach },
            onDestroyed = { if (waitForRetirementOnDestroy) allowAttach = false },
            onReady = { readyNotifications++ },
        )
        override fun close() {
            binding.release()
            // Baseline reproduction configures AWindow directly, outside the binding.
            window.detachViews()
            video.release()
            texture.release()
            subtitleSurface.release()
            subtitleTexture.release()
        }
    }

    // Robolectric's default holder returns null, unlike an Android SurfaceHolder.
    // Supply only this platform primitive; AWindow and its callback state machine stay real.
    private class ReadySurfaceView(context: Context, private val renderingSurface: Surface) : SurfaceView(context) {
        private val readyHolder by lazy { createReadyHolder() }
        private fun createReadyHolder(): SurfaceHolder {
            val original = super.getHolder()
            return object : SurfaceHolder by original {
                override fun getSurface(): Surface = this@ReadySurfaceView.renderingSurface
            }
        }
        override fun getHolder(): SurfaceHolder = readyHolder
    }
}
