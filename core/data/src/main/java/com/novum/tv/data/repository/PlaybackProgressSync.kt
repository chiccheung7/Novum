package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Orders playback writes and makes subsequent media reads wait for their completion. */
@Singleton
class PlaybackProgressSync @Inject constructor(private val sessions: SessionHolder) {
    enum class Event { Started, Progress, Stopped }

    private data class Key(val itemId: String, val playSessionId: String?)
    private class Ticket(var superseded: Boolean = false)
    private class Gate(val owner: SessionSnapshot, val mutex: Mutex = Mutex()) {
        val queuedProgress = mutableMapOf<Key, Ticket>()
    }
    private var activeGate: Gate? = null

    // A new login gets its own gate; it must neither wait for nor reuse the old
    // account's reports. Old callers cannot replace the current account's gate.
    @Synchronized
    private fun gate(owner: SessionSnapshot): Gate? {
        if (sessions.capture() !== owner) return null
        return activeGate?.takeIf { it.owner === owner }
            ?: Gate(owner).also { activeGate = it }
    }

    suspend fun report(
        owner: SessionSnapshot,
        itemId: String? = null,
        playSessionId: String? = null,
        event: Event = Event.Started,
        block: suspend () -> Unit,
    ) {
        val gate = gate(owner) ?: return
        val key = itemId?.let { Key(it, playSessionId) }
        val ticket = Ticket()
        synchronized(gate) {
            if (key != null) {
                when (event) {
                    Event.Progress -> gate.queuedProgress.put(key, ticket)?.let { it.superseded = true }
                    // A start is an ordering boundary. A later progress event must
                    // not supersede the last progress belonging before this start.
                    Event.Started -> gate.queuedProgress.remove(key)
                    Event.Stopped -> gate.queuedProgress.remove(key)?.let { it.superseded = true }
                }
            }
        }
        try {
            gate.mutex.withLock {
                val execute = synchronized(gate) {
                    // An in-flight report leaves the pending map. Superseding a
                    // queued progress event must never cancel an HTTP write that
                    // could otherwise reach the server after the final stop.
                    if (key != null && gate.queuedProgress[key] === ticket) gate.queuedProgress.remove(key)
                    !ticket.superseded
                }
                if (execute && sessions.capture() === owner) block()
            }
        } finally {
            synchronized(gate) {
                if (key != null && gate.queuedProgress[key] === ticket) gate.queuedProgress.remove(key)
            }
        }
    }

    suspend fun awaitReports(owner: SessionSnapshot) {
        gate(owner)?.mutex?.withLock { }
    }
}
