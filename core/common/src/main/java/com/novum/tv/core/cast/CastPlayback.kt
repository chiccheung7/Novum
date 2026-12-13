package com.novum.tv.core.cast

/** The single media item currently sent to the TV by a DLNA controller. */
data class CastSession(
    val id: String,
    val url: String,
    val title: String,
    val mimeType: String,
    val positionMs: Long = 0L,
    val durationMs: Long? = null,
    val transportState: CastTransportState = CastTransportState.STOPPED,
    /** SetAVTransportURI stages an item. Only Play opens a player. */
    val started: Boolean = false,
    /** Reject player samples captured before a newer remote command. */
    val commandRevision: Long = 0L,
    /** Changes only for sender-initiated seeks, so player progress updates cannot replay a seek. */
    val seekRevision: Long = 0L,
    val retryRevision: Long = 0L,
)

enum class CastTransportState { STOPPED, PLAYING, PAUSED, TRANSITIONING, ERROR }
