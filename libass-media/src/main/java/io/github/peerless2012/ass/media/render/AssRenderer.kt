package io.github.peerless2012.ass.media.render

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.NoSampleRenderer
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.assMediaTimeUs

/** Modified from libass-android 0.5.1: use Media3's real per-stream clock offset. */
@UnstableApi
class AssRenderer(private val assHandler: AssHandler) : NoSampleRenderer() {
    private var rendererOffsetUs = 0L

    override fun getName() = "NovumAssRenderer"

    override fun onEnabled(joining: Boolean) {
        assHandler.setClockEnabled(true)
    }

    override fun onRendererOffsetChanged(offsetUs: Long) {
        rendererOffsetUs = offsetUs
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, mayRenderStartOfStream: Boolean) {
        assHandler.resetClock(assMediaTimeUs(positionUs, rendererOffsetUs))
        assHandler.refreshFrame()
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        assHandler.videoTime = assMediaTimeUs(positionUs, rendererOffsetUs)
    }

    override fun onStopped() = assHandler.refreshFrame()

    override fun onDisabled() {
        assHandler.setClockEnabled(false)
    }

    override fun onReset() {
        rendererOffsetUs = 0L
        assHandler.setClockEnabled(false)
    }
}
