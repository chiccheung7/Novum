package com.novum.tv.core.player

/** The Flutter host cannot start/respond; this does not prove codec incompatibility. */
class NativeBackendUnavailableException(
    val reason: Reason,
    cause: Throwable? = null,
    /** A fixed diagnostic label; never contains the media URI or native arguments. */
    val operation: String? = null,
) : IllegalStateException(reason.message, cause) {
    enum class Reason(internal val message: String) {
        Timeout("MDK Flutter initialization timed out"),
        RuntimeUnavailable("MDK Flutter runtime is unavailable"),
    }
}
