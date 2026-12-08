package io.github.peerless2012.ass.media.widget

import android.annotation.SuppressLint
import android.content.Context
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import io.github.peerless2012.ass.media.AssHandler

/**
 * Independent transparent subtitle TextureView; the video's SurfaceView is never replaced.
 * Created programmatically with the active media session's handler; XML inflation cannot supply it.
 */
@UnstableApi
@SuppressLint("ViewConstructor")
class AssSubtitleView(context: Context, private val assHandler: AssHandler) : FrameLayout(context) {
    private val overlay = AssSubtitleTextureView(context, assHandler)
    private val requestFrame: (Long) -> Unit = { overlay.requestRender(it) }

    init {
        isFocusable = false
        isClickable = false
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        assHandler.frameCallback = requestFrame
        assHandler.requestRender()
    }

    override fun onDetachedFromWindow() {
        if (assHandler.frameCallback === requestFrame) assHandler.frameCallback = null
        super.onDetachedFromWindow()
    }
}
