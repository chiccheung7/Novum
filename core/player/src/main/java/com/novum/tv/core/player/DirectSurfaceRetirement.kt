package com.novum.tv.core.player

/** Main-thread ownership gate: a reused OSD must outlive its last native generation. */
internal class DirectSurfaceRetirement(private val release: () -> Unit) {
    private var lastSubmitted = Long.MIN_VALUE
    private var retiredThrough = Long.MIN_VALUE
    private var detached = false
    private var released = false

    fun submitted(generation: Long) {
        check(!detached && !released)
        lastSubmitted = maxOf(lastSubmitted, generation)
    }

    fun detached() {
        detached = true
        releaseIfSafe()
    }

    fun retired(generation: Long) {
        retiredThrough = maxOf(retiredThrough, generation)
        releaseIfSafe()
    }

    private fun releaseIfSafe() {
        if (released || !detached || retiredThrough < lastSubmitted) return
        released = true
        release()
    }
}
