package com.novum.tv.core.player

import android.view.Surface

/** Both dimensions describe the full viewport, never the laid-out video rectangle. */
data class DirectRenderingTargets(
    val generation: Long,
    val videoSurface: Surface? = null,
    val osdSurface: Surface? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val osdWidth: Int = 0,
    val osdHeight: Int = 0,
)

enum class DirectRenderingPhase { WaitingTargets, Binding, WaitingWindowIds, Active, Retiring }
enum class DirectVideoScaleMode { Fit, Crop, Stretch }

data class DirectVideoRect(
    val viewportWidth: Int, val viewportHeight: Int,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    companion object {
        /** Reject corrupt/unbounded geometry while retaining legitimate negative Crop offsets. */
        fun parse(value: String?): DirectVideoRect? {
            val parts = value?.split(':')?.takeIf { it.size == 6 } ?: return null
            val n = parts.map { it.toIntOrNull() ?: return null }
            if (n[0] !in 1..32768 || n[1] !in 1..32768) return null
            if (n.drop(2).any { it !in -262144..262144 }) return null
            if (n[4] <= n[2] || n[5] <= n[3]) return null
            if (n[4] - n[2] > 262144 || n[5] - n[3] > 262144) return null
            if (n[4] <= 0 || n[5] <= 0 || n[2] >= n[0] || n[3] >= n[1]) return null
            return DirectVideoRect(n[0], n[1], n[2], n[3], n[4], n[5])
        }
    }
}

data class DirectRenderingSnapshot(
    val generation: Long = 0,
    val phase: DirectRenderingPhase = DirectRenderingPhase.WaitingTargets,
    val videoWindowId: Long? = null,
    val osdWindowId: Long? = null,
    val videoRect: DirectVideoRect? = null,
)

/** Worker-owned readiness gate. A tick makes at most one probe and never sleeps or waits. */
internal class DirectTargetGate<T : Any>(
    private val now: () -> Long,
    private val bind: (T) -> Unit,
    private val readWindowIds: () -> Pair<String?, String?>,
    private val activate: () -> Unit,
    private val detach: () -> Unit,
    private val timeoutMs: Long = 5_000,
    private val maxProbes: Int = 20,
    private val minProbeIntervalMs: Long = 250,
) {
    var snapshot = DirectRenderingSnapshot()
        private set
    private var targets: T? = null
    private var bound = false
    private var retiredThrough = Long.MIN_VALUE
    private var waitingAt = 0L
    private var probes = 0
    private var nextProbeAt = 0L
    private var waitingTargetsAt: Long? = null
    private var targetsMayBeAbsent = false

    fun awaitTargets() {
        if (!targetsMayBeAbsent && waitingTargetsAt == null) waitingTargetsAt = now()
    }

    fun update(generation: Long, value: T?, ready: Boolean) {
        if (generation < snapshot.generation || generation <= retiredThrough) return
        if (generation != snapshot.generation || value != targets) {
            if (bound) retireBound()
            targets = value
            snapshot = DirectRenderingSnapshot(generation)
            waitingTargetsAt = if (targetsMayBeAbsent) null else now()
        }
        if (!ready || value == null || bound) return
        snapshot = snapshot.copy(phase = DirectRenderingPhase.Binding)
        // Own the surfaces before the first JNI call so partial binding also gets detached.
        bound = true
        bind(value)
        waitingAt = now()
        probes = 0
        nextProbeAt = waitingAt
        snapshot = snapshot.copy(phase = DirectRenderingPhase.WaitingWindowIds)
        tick()
    }

    fun tick() {
        if (snapshot.phase == DirectRenderingPhase.WaitingTargets) {
            val started = waitingTargetsAt ?: return
            if (now() - started >= timeoutMs) readinessFailure("direct-targets")
            return
        }
        if (snapshot.phase != DirectRenderingPhase.WaitingWindowIds) return
        val time = now()
        if (time < nextProbeAt && time - waitingAt < timeoutMs) return
        nextProbeAt = time + minProbeIntervalMs
        val (video, osd) = readWindowIds()
        probes++
        val wid = windowId(video)
        val osdWid = windowId(osd)
        snapshot = snapshot.copy(videoWindowId = wid, osdWindowId = osdWid)
        if (wid != null && osdWid != null) {
            activate()
            targetsMayBeAbsent = true
            snapshot = snapshot.copy(phase = DirectRenderingPhase.Active)
        } else {
            if (time - waitingAt >= timeoutMs || probes >= maxProbes) readinessFailure("direct-window-ids")
        }
    }

    fun retire(generation: Long) {
        retiredThrough = maxOf(retiredThrough, generation)
        if (generation < snapshot.generation) return
        // Surface destruction is an explicit lifecycle signal, including before first frame.
        targetsMayBeAbsent = true
        waitingTargetsAt = null
        if (bound) retireBound()
        targets = null
        snapshot = DirectRenderingSnapshot(generation, DirectRenderingPhase.Retiring)
    }

    fun release() {
        if (bound) retireBound()
        targets = null
        snapshot = snapshot.copy(phase = DirectRenderingPhase.Retiring, videoRect = null)
    }

    fun geometry(value: String?) {
        snapshot = snapshot.copy(videoRect = DirectVideoRect.parse(value))
    }

    private fun retireBound() {
        snapshot = snapshot.copy(phase = DirectRenderingPhase.Retiring)
        detach()
        bound = false
    }

    private fun readinessFailure(operation: String): Nothing = throw NativeBackendUnavailableException(
        NativeBackendUnavailableException.Reason.RenderingTargetsUnavailable, operation = operation,
    )

    companion object {
        fun windowId(value: String?): Long? = value?.toLongOrNull()?.takeUnless { it == 0L || it == -1L }
    }
}
