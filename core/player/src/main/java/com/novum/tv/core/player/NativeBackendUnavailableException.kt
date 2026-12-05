package com.novum.tv.core.player

/** A native worker cannot accept or finish work; this does not prove codec incompatibility. */
class NativeBackendUnavailableException(
    val reason: Reason,
    cause: Throwable? = null,
    /** A fixed diagnostic label; never contains the media URI or native arguments. */
    val operation: String? = null,
) : IllegalStateException(reason.message, cause) {
    enum class Reason(internal val message: String) {
        Timeout("MPV native operation timed out"),
        QueueFull("MPV command queue is full"),
        WorkerUnavailable("MPV worker is unavailable"),
        RenderingTargetsUnavailable("MPV Direct video/OSD targets are unavailable"),
    }
}
