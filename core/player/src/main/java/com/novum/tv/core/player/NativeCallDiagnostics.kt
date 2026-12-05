package com.novum.tv.core.player

/** Fixed labels only: neither media arguments nor property values enter diagnostics. */
internal enum class NativeCallOperation(val label: String) {
    Load("load"), Play("play"), Seek("seek"), Speed("speed"), Volume("volume"),
    Surface("surface"), SurfaceSize("surface-size"), Track("track"),
    AudioDelay("audio-delay"), SubtitleDelay("subtitle-delay"), SubtitleStyle("subtitle-style"),
    Snapshot("snapshot"), Event("event"), Stop("stop"), Release("release"), Quality("quality"),
    DirectTargets("direct-targets"), DirectRetire("direct-retire"), DirectScale("direct-scale"),
}

internal enum class NativeCallStep(val label: String) {
    Create("create"), Init("init"), Option("set-option"), LoadFile("command:loadfile"),
    Pause("set:pause"), Vo("set:vo"), ForceWindow("set:force-window"),
    AttachSurface("attach-surface"), DetachSurface("detach-surface"), Destroy("destroy"),
    AttachOsdSurface("attach-osd-surface"), DetachOsdSurface("detach-osd-surface"),
    WindowId("get:wid"), OsdWindowId("get:android-osd-wid"), VideoRect("get:android-video-rect"),
    Scale("set:scale"), Downscale("set:dscale"),
    TrackCount("get:track-list/count"), TrackType("get:track-list/*/type"),
    TrackId("get:track-list/*/id"), TrackTitle("get:track-list/*/title"),
    TrackLanguage("get:track-list/*/lang"), TrackCodec("get:track-list/*/codec"),
    TrackChannels("get:track-list/*/demux-channel-count"), TrackSelected("get:track-list/*/selected"),
    Width("get:dwidth"), Height("get:dheight"), Position("get:time-pos"), Duration("get:duration"),
    CacheTime("get:demuxer-cache-time"), VideoFormat("get:video-format"), VideoCodec("get:video-codec"),
    Hwdec("get:hwdec-current"), OutputDrops("get:frame-drop-count"), DecoderDrops("get:decoder-frame-drop-count"),
    CacheDuration("get:demuxer-cache-duration"), VideoOutput("get:current-vo"), SourceFps("get:container-fps"),
    PausedForCache("get:paused-for-cache"), CacheFill("get:cache-buffering-state"),
    FileLoaded("file-loaded"), EndFile("end-file"), SubtitleAdd("command:sub-add"), Eof("get:eof-reached"),
}

/** One trace per native worker, readable without entering JNI or acquiring a native lock. */
internal class NativeCallDiagnostics {
    internal class Token
    private data class Frame(
        val token: Token,
        val owner: Any,
        val operation: NativeCallOperation,
        val step: NativeCallStep? = null,
    ) {
        val label: String get() = operation.label + (step?.let { "/${it.label}" } ?: "")
    }

    @Volatile private var current: Frame? = null

    // Only the serial native worker writes the frame. Tokens keep a late finally from
    // clearing another call, while the UI/watchdog reads a single immutable snapshot.
    fun begin(owner: Any, operation: NativeCallOperation): Token = Token().also {
        current = Frame(it, owner, operation)
    }

    fun end(token: Token) {
        if (current?.token === token) current = null
    }

    fun <T> step(step: NativeCallStep, action: () -> T): T {
        val previous = current
        if (previous != null) current = previous.copy(step = step)
        try { return action() }
        finally {
            if (previous != null && current?.token === previous.token) current = previous
        }
    }

    fun label(owner: Any, waiting: Boolean): String? {
        val frame = current
        return if (waiting) {
            "waiting-worker" + (frame?.takeIf { it.owner !== owner }?.let { "/${it.label}" } ?: "")
        } else frame?.takeIf { it.owner === owner }?.label
    }
}
