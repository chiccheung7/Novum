package com.novum.tv.core.player

import android.app.Activity
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.PlayerEngineType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Test-only host: the same factory, protected transport and native surface API as the player screen. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MpvSmokeActivity : Activity() {
    lateinit var video: SurfaceView
        private set
    private lateinit var container: FrameLayout
    var engine: IEmbyPlayerEngine? = null
        private set
    @Volatile var videoCreations = 0
        private set
    @Volatile var videoDestructions = 0
        private set
    val requestedUris = CopyOnWriteArrayList<String>()
    val openedSources = AtomicInteger()
    val closedSources = AtomicInteger()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        container = FrameLayout(this)
        video = newVideoSurface()
        container.addView(video, FrameLayout.LayoutParams(-1, -1))
        setContentView(container)
    }

    private fun newVideoSurface() = SurfaceView(this).apply {
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { videoCreations++ }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) { videoDestructions++ }
        })
    }

    fun start(fixture: ByteArray, mode: MpvDecodeMode, highQuality: Boolean = false) {
        check(engine == null) { "Release the previous engine before changing decode mode" }
        val sources = DataSource.Factory {
            val source = ByteArrayDataSource(fixture)
            val opened = AtomicBoolean()
            object : DataSource by source {
                override fun open(dataSpec: DataSpec): Long {
                    requestedUris += dataSpec.uri.toString()
                    val length = source.open(dataSpec)
                    if (opened.compareAndSet(false, true)) openedSources.incrementAndGet()
                    return length
                }
                override fun close() {
                    try { source.close() } finally {
                        if (opened.compareAndSet(true, false)) closedSources.incrementAndGet()
                    }
                }
            }
        }
        engine = PlayerEngineFactory.create(PlayerEngineType.Mpv, this, sources,
            PlayerEngineOptions(passthrough = false, mpvDecodeMode = mode, highQuality = highQuality)) {
            error("The MPV factory must not construct ExoPlayer")
        }
        engine!!.player.setVideoSurfaceView(video)
        engine!!.player.setMediaItem(MediaItem.Builder().setUri(FIXTURE_URI).setMimeType(MimeTypes.VIDEO_MP4).build())
        engine!!.player.prepare()
        engine!!.player.play()
    }

    fun recreateVideoSurface() {
        val previous = video
        engine?.player?.clearVideoSurfaceView(previous)
        container.removeView(previous)
        video = newVideoSurface()
        container.addView(video, FrameLayout.LayoutParams(-1, -1))
        engine?.player?.setVideoSurfaceView(video)
    }

    fun stopPlayback() { engine?.release(); engine = null }

    override fun onDestroy() { stopPlayback(); super.onDestroy() }

    companion object {
        const val FIXTURE_URI = "https://fixture.invalid/mpv-h264-color-seek.mp4"
    }
}
