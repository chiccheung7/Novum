package com.novum.tv.core.player

import java.io.InterruptedIOException

/** Only the shared MPV worker may call this; it never waits on the application looper. */
internal fun createMpvCoreAfterShutdown(
    timeoutMs: Long = 4_000,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    pauseMs: (Long) -> Unit = Thread::sleep,
    create: () -> Unit,
) {
    require(timeoutMs > 0)
    val started = nowMs()
    while (true) {
        try {
            create()
            return
        } catch (error: RuntimeException) {
            // FongMi destroy() submits shutdown. Native create() rejects replacements until
            // its SHUTDOWN callback has returned AND the old bridge cleared managed state.
            // A callback latch alone is too early; this exact native guard is the barrier.
            if (error.message != "mpv shutdown is still in progress") throw error
            if (nowMs() - started >= timeoutMs) {
                throw IllegalStateException("MPV shutdown did not complete before replacement", error)
            }
        }
        try {
            pauseMs(10)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("MPV replacement interrupted").apply { initCause(error) }
        }
    }
}
