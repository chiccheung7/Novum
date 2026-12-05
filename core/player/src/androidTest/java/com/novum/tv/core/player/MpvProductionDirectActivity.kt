package com.novum.tv.core.player

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.MpvVideoOutput
import com.novum.tv.data.settings.PlayerEngineType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Test host for the real factory, authenticated-transport boundary and production dual-layer View. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MpvProductionDirectActivity : Activity() {
    lateinit var direct: DirectRenderingView
        private set
    private lateinit var container: FrameLayout
    var engine: IEmbyPlayerEngine? = null
        private set
    val requestedUris = CopyOnWriteArrayList<String>()
    val openedSources = AtomicInteger()
    val closedSources = AtomicInteger()
    val videoCreated = AtomicInteger()
    val videoDestroyed = AtomicInteger()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        container = FrameLayout(this)
        setContentView(container)
    }

    /** No local native file route: MPV receives only NativeMediaProxy's opaque loopback URLs. */
    fun start(fixture: ByteArray) {
        check(engine == null)
        val subtitle = ("1\n00:00:00,000 --> 00:00:29,500\n" +
            "DIRECT OSD 4K TEST\nSUBTITLE ON SURFACE\n").toByteArray(Charsets.UTF_8)
        val sources = DataSource.Factory {
            object : DataSource {
                private val lock = Any()
                private var source: ByteArrayDataSource? = null
                private var closed = false
                private var counted = false
                private var contentType = "application/octet-stream"
                private val listeners = mutableListOf<TransferListener>()
                override fun addTransferListener(listener: TransferListener) = synchronized(lock) {
                    listeners += listener
                    source?.addTransferListener(listener)
                    Unit
                }
                override fun open(dataSpec: DataSpec): Long = synchronized(lock) {
                    check(!closed && source == null)
                    val bytes = when (dataSpec.uri.toString()) {
                        VIDEO_URI -> fixture.also { contentType = MimeTypes.VIDEO_MP4 }
                        SUBTITLE_URI -> subtitle.also { contentType = MimeTypes.APPLICATION_SUBRIP }
                        else -> error("Unexpected fixture upstream")
                    }
                    requestedUris += dataSpec.uri.toString()
                    val selected = ByteArrayDataSource(bytes)
                    source = selected
                    listeners.forEach(selected::addTransferListener)
                    selected.open(dataSpec).also { openedSources.incrementAndGet(); counted = true }
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
                    checkNotNull(source).read(buffer, offset, length)
                }
                override fun getUri(): Uri? = synchronized(lock) { source?.uri }
                override fun getResponseHeaders(): Map<String, List<String>> = synchronized(lock) {
                    mapOf("Content-Type" to listOf(contentType))
                }
                override fun close() = synchronized(lock) {
                    if (!closed) {
                        closed = true
                        try { source?.close() } finally {
                            source = null
                            if (counted) { counted = false; closedSources.incrementAndGet() }
                        }
                    }
                }
            }
        }
        val created = PlayerEngineFactory.create(
            PlayerEngineType.Mpv, this, sources,
            PlayerEngineOptions(
                passthrough = false, mpvDecodeMode = MpvDecodeMode.Auto,
                mpvVideoOutput = MpvVideoOutput.DirectExperimental,
            ),
        ) { error("The production Direct factory must never construct ExoPlayer") }
        engine = created
        check(created is NativePlayerEngine && created.usesDirectRendering)
        direct = DirectRenderingView(this, created)
        direct.video.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { videoCreated.incrementAndGet() }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) { videoDestroyed.incrementAndGet() }
        })
        container.addView(direct, FrameLayout.LayoutParams(-1, -1))
        direct.update(DirectVideoScaleMode.Fit, 30f)
        created.setSubtitleStyle(sizeLevel = 3, weightLevel = 2, offsetLevel = 1)
        val external = MediaItem.SubtitleConfiguration.Builder(Uri.parse(SUBTITLE_URI))
            .setMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("en")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        created.player.setMediaItem(MediaItem.Builder().setUri(VIDEO_URI)
            .setMimeType(MimeTypes.VIDEO_MP4).setSubtitleConfigurations(listOf(external)).build())
        // Start paused so the first green segment remains deterministic even on a slow device.
        created.player.pause()
        created.player.prepare()
    }

    fun detachOverlay() { direct.removeView(direct.overlay) }
    fun restoreOverlay() { direct.addView(direct.overlay, FrameLayout.LayoutParams(-1, -1)) }

    /** All UI/engine cleanup is on Main; callback proves native retirement, not just API return. */
    fun stopPlayback(onRetired: () -> Unit = {}): IEmbyPlayerEngine? {
        val retiring = engine ?: return null.also { onRetired() }
        val generation = retiring.directRenderingSnapshot()?.generation ?: 0L
        direct.release()
        retiring.release()
        // Register after release so an early successful detach cannot hide a later destroy stall.
        // Production forwards this ownership acknowledgment even after the adapter is closed.
        retiring.retireDirectRenderingTargets(generation, onRetired)
        engine = null
        container.removeView(direct)
        return retiring
    }

    override fun onDestroy() { stopPlayback(); super.onDestroy() }

    companion object {
        const val VIDEO_URI = "https://fixture.invalid/production-direct-main10-4k.mp4"
        const val SUBTITLE_URI = "https://fixture.invalid/production-direct-overlay.srt"
    }
}
