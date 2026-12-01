package io.github.peerless2012.ass.media.widget

interface AssSubtitleRender {
    /** Presentation time in media microseconds, including the user's subtitle delay. */
    fun requestRender(presentationTimeUs: Long)
}
