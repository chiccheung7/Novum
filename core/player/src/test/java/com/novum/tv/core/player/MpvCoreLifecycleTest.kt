package com.novum.tv.core.player

import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class MpvCoreLifecycleTest {
    @Test fun replacementWaitsOnlyForTheExactNativeShutdownTransition() {
        var time = 0L
        var calls = 0
        createMpvCoreAfterShutdown(nowMs = { time }, pauseMs = { time += it }) {
            if (++calls < 3) throw IllegalStateException("mpv shutdown is still in progress")
        }
        assertEquals(3, calls)
        assertEquals(20L, time)
    }

    @Test fun anUnrelatedCreationFailureIsNotRetried() {
        val failure = IllegalStateException("mpv is already initialized")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            createMpvCoreAfterShutdown(nowMs = { 0 }, pauseMs = { fail("Unexpected retry") }) { throw failure }
        })
    }

    @Test fun aShutdownThatNeverFinishesHasABoundedWaitAndKeepsItsCause() {
        var time = 0L
        val failure = IllegalStateException("mpv shutdown is still in progress")
        val timeout = assertThrows(IllegalStateException::class.java) {
            createMpvCoreAfterShutdown(timeoutMs = 30, nowMs = { time }, pauseMs = { time += it }) { throw failure }
        }
        assertSame(failure, timeout.cause)
        assertEquals(30L, time)
    }

    @Test fun interruptionStopsTheReplacementWait() {
        try {
            assertThrows(InterruptedIOException::class.java) {
                createMpvCoreAfterShutdown(nowMs = { 0 }, pauseMs = { throw InterruptedException("cancelled") }) {
                    throw IllegalStateException("mpv shutdown is still in progress")
                }
            }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
