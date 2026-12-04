package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeCallDiagnosticsTest {
    @Test fun fixedNestedStepsRestoreOperationAfterCompletionAndExceptions() {
        val trace = NativeCallDiagnostics()
        val owner = Any()
        val token = trace.begin(owner, NativeCallOperation.Snapshot)
        trace.step(NativeCallStep.Position) {
            assertEquals("snapshot/get:time-pos", trace.label(owner, waiting = false))
            runCatching {
                trace.step(NativeCallStep.TrackTitle) {
                    assertEquals("snapshot/get:track-list/*/title", trace.label(owner, waiting = false))
                    error("fixture")
                }
            }
            assertEquals("snapshot/get:time-pos", trace.label(owner, waiting = false))
        }
        assertEquals("snapshot", trace.label(owner, waiting = false))
        trace.end(token)
        assertNull(trace.label(owner, waiting = false))
    }

    @Test fun waitingGenerationIdentifiesOldReleaseWithoutTakingOwnershipOfItsTrace() {
        val trace = NativeCallDiagnostics()
        val old = Any()
        val next = Any()
        val oldToken = trace.begin(old, NativeCallOperation.Release)
        trace.step(NativeCallStep.Destroy) {
            assertEquals("waiting-worker/release/destroy", trace.label(next, waiting = true))
            assertNull(trace.label(next, waiting = false))
        }
        val newToken = trace.begin(next, NativeCallOperation.Load)
        trace.end(oldToken)
        assertEquals("load", trace.label(next, waiting = false))
        trace.end(newToken)
        assertEquals("waiting-worker", trace.label(next, waiting = true))
    }
}
