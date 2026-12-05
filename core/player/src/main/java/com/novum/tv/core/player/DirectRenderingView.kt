package com.novum.tv.core.player

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.concurrent.atomic.AtomicLong

/**
 * Production Direct output: video is a hardware layer, native subtitles use a separate,
 * transparent full-viewport layer. View callbacks submit intents; none enters JNI or waits.
 */
class DirectRenderingView(context: Context, private val engine: IEmbyPlayerEngine) : FrameLayout(context) {
    val video = SurfaceView(context).apply { isFocusable = false }
    val overlay = TextureView(context).apply { isOpaque = false; isFocusable = false }
    private val main = Handler(Looper.getMainLooper())
    private var generation = nextGeneration.incrementAndGet()
    private var videoSurface: Surface? = null
    private var osd: OsdLease? = null
    private var released = false
    private var frameRate = 0f
    private var scaleMode = DirectVideoScaleMode.Fit
    private var submitted: DirectRenderingTargets? = null
    private var appliedRect: DirectVideoRect? = null

    private class OsdLease(val texture: SurfaceTexture) {
        val surface = Surface(texture)
        val retirement = DirectSurfaceRetirement {
            surface.release()
            texture.release()
        }
    }

    private val pollGeometry = object : Runnable {
        override fun run() {
            if (released) return
            val state = engine.directRenderingSnapshot()
            val rect = state?.takeIf { it.generation == generation && it.phase == DirectRenderingPhase.Active }?.videoRect
            // A resize can briefly leave the old cached rectangle. Never fit an obsolete viewport.
            if (rect != null && rect.viewportWidth == width && rect.viewportHeight == height && rect != appliedRect) {
                appliedRect = rect
                video.layoutParams = LayoutParams(rect.width, rect.height).apply {
                    leftMargin = rect.left
                    topMargin = rect.top
                }
            }
            main.postDelayed(this, 250)
        }
    }

    init {
        check(engine.usesDirectRendering)
        setBackgroundColor(Color.BLACK)
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        clipChildren = true
        addView(video, LayoutParams(-1, -1))
        addView(overlay, LayoutParams(-1, -1))
        video.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (released) return
                videoSurface = holder.surface
                applyFrameRate()
                submitTargets()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (released) return
                videoSurface = holder.surface
                applyFrameRate()
                // Deliberately use the host viewport, not the smaller/negative-cropped video layout.
                submitTargets()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (videoSurface == null) return
                videoSurface = null
                retireGeneration()
                if (!released) submitTargets()
            }
        })
        overlay.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                if (released) return
                osd = OsdLease(texture)
                submitTargets()
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                submitTargets()
            }

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                val lease = osd?.takeIf { it.texture === texture } ?: return true
                osd = null
                lease.retirement.detached()
                retireGeneration(lease)
                if (!released) submitTargets()
                // Native retirement owns the final release, even after this View leaves composition.
                return false
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        main.post(pollGeometry)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            appliedRect = null
            video.layoutParams = LayoutParams(-1, -1)
            submitTargets()
        }
    }

    fun update(scale: DirectVideoScaleMode, rate: Float) {
        if (released) return
        if (scaleMode != scale) {
            scaleMode = scale
            engine.setDirectVideoScaleMode(scale)
        }
        if (frameRate != rate) {
            frameRate = rate
            applyFrameRate()
        }
    }

    /** Idempotent; the OSD texture may outlive the View until the native worker detaches it. */
    fun release() {
        if (released) return
        released = true
        main.removeCallbacks(pollGeometry)
        frameRate = 0f
        applyFrameRate()
        retireGeneration(osd)
    }

    private fun submitTargets() {
        if (released) return
        val value = DirectRenderingTargets(
            generation = generation,
            videoSurface = videoSurface?.takeIf { it.isValid },
            osdSurface = osd?.surface?.takeIf { it.isValid },
            videoWidth = width,
            videoHeight = height,
            osdWidth = width,
            osdHeight = height,
        )
        if (value == submitted) return
        submitted = value
        osd?.retirement?.submitted(generation)
        engine.setDirectRenderingTargets(value)
    }

    private fun retireGeneration(lease: OsdLease? = null) {
        val retiring = generation
        val retiringLease = lease ?: osd
        generation = nextGeneration.incrementAndGet()
        submitted = null
        appliedRect = null
        engine.retireDirectRenderingTargets(retiring) {
            main.post {
                retiringLease?.let {
                    it.retirement.retired(retiring)
                }
            }
        }
    }

    private fun applyFrameRate() {
        val surface = videoSurface?.takeIf { it.isValid } ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val compatibility = if (frameRate == 0f) Surface.FRAME_RATE_COMPATIBILITY_DEFAULT else Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) surface.setFrameRate(frameRate, compatibility, Surface.CHANGE_FRAME_RATE_ALWAYS)
            else surface.setFrameRate(frameRate, compatibility)
        }
    }

    companion object {
        private val nextGeneration = AtomicLong()
    }
}
