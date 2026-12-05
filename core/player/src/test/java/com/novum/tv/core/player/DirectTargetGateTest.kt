package com.novum.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class DirectTargetGateTest {
    private class Harness {
        var time = 0L
        var ids: Pair<String?, String?> = null to null
        val calls = mutableListOf<String>()
        val gate = DirectTargetGate<String>(
            now = { time }, bind = { calls += "bind:$it" }, readWindowIds = { calls += "probe"; ids },
            activate = { calls += "activate/load" }, detach = { calls += "stop/detach-both" },
        )
    }

    @Test fun targetsMayArriveInEitherOrderWithoutBindingOrLoadingPrematurely() {
        for (first in listOf("video", "osd")) {
            val h = Harness()
            h.gate.update(1, first, ready = false)
            repeat(50) { h.gate.tick() }
            assertEquals(DirectRenderingPhase.WaitingTargets, h.gate.snapshot.phase)
            assertTrue(h.calls.isEmpty())
            h.gate.update(1, "both", ready = true)
            assertEquals(listOf("bind:both", "probe"), h.calls)
            assertEquals(DirectRenderingPhase.WaitingWindowIds, h.gate.snapshot.phase)
            h.ids = "8589934593" to "12884901889"
            h.time += 250
            h.gate.tick()
            assertEquals(DirectRenderingPhase.Active, h.gate.snapshot.phase)
            assertEquals(8589934593L, h.gate.snapshot.videoWindowId)
            assertEquals(12884901889L, h.gate.snapshot.osdWindowId)
            assertEquals("activate/load", h.calls.last())
            repeat(50) { h.gate.tick() }
            assertEquals(1, h.calls.count { it == "activate/load" })
        }
    }

    @Test fun nativePointersMustBothBeValid64BitStrings() {
        for (invalid in listOf(null, "0", "-1", "4294967296.0", "Infinity", "9223372036854775808")) {
            val h = Harness()
            h.ids = "8589934593" to invalid
            h.gate.update(1, "both", true)
            assertEquals(DirectRenderingPhase.WaitingWindowIds, h.gate.snapshot.phase)
            assertFalse(h.calls.contains("activate/load"))
        }
    }

    @Test fun readinessHasABoundedProbeBudgetAndDeadline() {
        val h = Harness()
        h.gate.update(1, "both", true)
        h.time = 5_000
        assertThrows(IllegalStateException::class.java) { h.gate.tick() }
        assertEquals(2, h.calls.count { it == "probe" })
        val budget = Harness()
        budget.gate.update(1, "both", true)
        repeat(18) { budget.time += 250; budget.gate.tick() }
        budget.time += 250
        assertThrows(IllegalStateException::class.java) { budget.gate.tick() }
        assertEquals(20, budget.calls.count { it == "probe" })
        assertFalse(budget.calls.contains("activate/load"))
    }

    @Test fun missingOsdOrVideoTargetCannotLeaveThePlayerBufferingForever() {
        val h = Harness()
        h.gate.awaitTargets()
        h.gate.update(1, null, ready = false)
        h.time = 5_000
        val error = assertThrows(NativeBackendUnavailableException::class.java) { h.gate.tick() }
        assertEquals(NativeBackendUnavailableException.Reason.RenderingTargetsUnavailable, error.reason)
        assertEquals("direct-targets", error.operation)
        assertTrue(h.calls.isEmpty())
    }

    @Test fun backgroundSurfaceRetirementCanWaitForForegroundRecreationWithoutAnInitialReadinessFailure() {
        val h = Harness().apply { ids = "8" to "9" }
        h.gate.update(1, "both", true)
        h.gate.retire(1)
        h.gate.update(2, null, false)
        h.time = 60_000
        h.gate.tick()
        assertEquals(DirectRenderingPhase.WaitingTargets, h.gate.snapshot.phase)
        assertEquals(1, h.calls.count { it == "stop/detach-both" })
        h.gate.update(2, "foreground", true)
        assertEquals(DirectRenderingPhase.Active, h.gate.snapshot.phase)
        assertEquals(2, h.calls.count { it == "activate/load" })
    }

    @Test fun foregroundRebindStillRequiresBothNativeWindowIdsBeforeActivating() {
        val h = Harness().apply { ids = "8" to "9" }
        h.gate.update(1, "both", true)
        h.gate.retire(1)
        h.ids = null to null
        h.gate.update(2, "foreground", true)
        h.time = 5_000
        val error = assertThrows(NativeBackendUnavailableException::class.java) { h.gate.tick() }
        assertEquals("direct-window-ids", error.operation)
        assertEquals(1, h.calls.count { it == "activate/load" })
    }

    @Test fun explicitSurfaceLossBeforeFirstActivationSuspendsTheMissingTargetDeadline() {
        val h = Harness()
        h.gate.update(1, "video-only", false)
        h.gate.retire(1)
        h.gate.update(2, null, false)
        h.gate.awaitTargets()
        h.time = 60_000
        h.gate.tick()
        assertTrue(h.calls.isEmpty())
        h.ids = "8" to "9"
        h.gate.update(2, "foreground", true)
        assertEquals(DirectRenderingPhase.Active, h.gate.snapshot.phase)
    }

    @Test fun lifecycleRetirementBeforeDeferredNativeConstructionSuspendsTheInitialDeadline() {
        val h = Harness()
        h.gate.retire(4)
        h.gate.awaitTargets()
        h.gate.update(5, null, false)
        h.time = 60_000
        h.gate.tick()
        assertEquals(5L, h.gate.snapshot.generation)
        assertEquals(DirectRenderingPhase.WaitingTargets, h.gate.snapshot.phase)
    }

    @Test fun eventBurstsCannotExhaustReadinessProbeBudgetBeforeNativeRepliesHaveTimeToArrive() {
        val h = Harness()
        h.gate.update(1, "both", true)
        repeat(1_000) { h.gate.tick() }
        assertEquals(1, h.calls.count { it == "probe" })
        h.time = 250
        h.ids = "8" to "9"
        h.gate.tick()
        assertEquals(DirectRenderingPhase.Active, h.gate.snapshot.phase)
    }

    @Test fun targetReplacementRetiresBeforeBindingAndIgnoresStaleGenerations() {
        val h = Harness().apply { ids = "8" to "9" }
        h.gate.update(3, "old", true)
        h.gate.update(4, "new", true)
        assertEquals(listOf("bind:old", "probe", "activate/load", "stop/detach-both", "bind:new", "probe", "activate/load"), h.calls)
        h.gate.retire(3) // A late UI destroy must not detach the replacement.
        h.gate.update(3, "stale", true)
        assertEquals(DirectRenderingPhase.Active, h.gate.snapshot.phase)
        assertEquals(4L, h.gate.snapshot.generation)
        h.gate.retire(4)
        val count = h.calls.size
        h.gate.update(4, "resurrect", true)
        h.gate.tick()
        assertEquals(count, h.calls.size)
        assertEquals(DirectRenderingPhase.Retiring, h.gate.snapshot.phase)
    }

    @Test fun releaseDuringReadinessDetachesBothBeforeRetiring() {
        val h = Harness()
        h.gate.update(1, "both", true)
        h.gate.release()
        h.gate.release()
        assertEquals(1, h.calls.count { it == "stop/detach-both" })
        assertEquals(DirectRenderingPhase.Retiring, h.gate.snapshot.phase)
        assertFalse(h.calls.contains("activate/load"))
    }

    @Test fun nativeGeometryAllowsCropAndRejectsMalformedOrUnboundedCoordinates() {
        assertEquals(DirectVideoRect(1920, 1080, 0, 140, 1920, 940), DirectVideoRect.parse("1920:1080:0:140:1920:940"))
        assertEquals(DirectVideoRect(1920, 1080, -320, 0, 2240, 1080), DirectVideoRect.parse("1920:1080:-320:0:2240:1080"))
        for (invalid in listOf(null, "", "NaN:1080:0:0:1920:1080", "0:1080:0:0:1920:1080", "1920:1080:0:0:0:1080", "1920:1080:-2147483648:0:2147483647:1080", "1920:1080:1920:0:2000:100", "1920:1080:0:0:1920:1080:0")) {
            assertNull(invalid, DirectVideoRect.parse(invalid))
        }
    }
}
