package io.github.peerless2012.ass.media

import java.util.concurrent.atomic.AtomicLong

/** Logical subtitle changes invalidate in-flight GL frames without waiting for EGL presentation. */
internal class AssFrameRevision {
    private val value = AtomicLong()

    fun snapshot(): Long = value.get()
    fun isCurrent(snapshot: Long): Boolean = value.get() == snapshot
    fun invalidate() { value.incrementAndGet() }
}
