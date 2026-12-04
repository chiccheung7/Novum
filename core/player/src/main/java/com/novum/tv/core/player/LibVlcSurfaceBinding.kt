package com.novum.tv.core.player

import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceView
import org.videolan.libvlc.interfaces.IVLCVout

/** Keeps the real subtitle view so VLC can wait for each surface independently. */
internal class LibVlcSurfaceBinding(
    private val vout: IVLCVout,
    private val canAttach: () -> Boolean = { true },
    private val onDestroyed: () -> Unit = {},
    private val onReady: () -> Unit = {},
) {
    private var videoSurface: Surface? = null
    private var subtitleView: SurfaceView? = null
    private var released = false
    private val handler = Handler(Looper.getMainLooper())
    private val reattach = Runnable { attach() }
    private var ready = false
    val isReady: Boolean get() = !released && ready && vout.areViewsAttached() &&
        videoSurface?.isValid == true && (subtitleView == null || subtitleView?.holder?.surface?.isValid == true)
    private val callback = object : IVLCVout.Callback {
        override fun onSurfacesCreated(vlcVout: IVLCVout) {
            ready = true
            if (isReady) onReady()
        }
        override fun onSurfacesDestroyed(vlcVout: IVLCVout) {
            ready = false
            onDestroyed()
        }
    }

    init { vout.addCallback(callback) }

    fun setVideoSurface(surface: Surface?) {
        if (released) return
        if (videoSurface !== surface) {
            detach()
            videoSurface = surface
        }
        attach()
    }

    fun setSubtitleSurfaceView(view: SurfaceView?) {
        if (released) return
        if (subtitleView !== view) {
            detach()
            subtitleView = view
            if (view == null) {
                // The old AWindow holder callback can still be in Android's current
                // surfaceDestroyed dispatch. Let it finish before attaching video alone.
                handler.removeCallbacks(reattach)
                handler.post(reattach)
                return
            }
        }
        attach()
    }

    fun attach() {
        handler.removeCallbacks(reattach)
        if (released || vout.areViewsAttached() || !canAttach()) return
        val video = videoSurface?.takeIf { it.isValid } ?: return
        vout.setVideoSurface(video, null)
        // In AWindow 3.7.8 two raw Surface helpers both report ready before attachment.
        // The second attach then throws "invalid state". A SurfaceView helper waits for
        // its holder callback instead, and preserves VLC's separate subtitle output.
        subtitleView?.let(vout::setSubtitlesView)
        vout.attachViews()
    }

    private fun detach() {
        ready = false
        if (vout.areViewsAttached()) vout.detachViews()
    }

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacks(reattach)
        detach()
        vout.removeCallback(callback)
        videoSurface = null
        subtitleView = null
    }
}
