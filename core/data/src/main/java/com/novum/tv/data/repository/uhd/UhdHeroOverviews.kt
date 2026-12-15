package com.novum.tv.data.repository.uhd

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdIdentity
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.model.HomeEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Share one lightweight movie/series detail request across Hero and visible resume cards. */
internal class UhdHeroOverviews(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
) {
    private data class Cached(val overview: String?, val logoUrl: String?, val fetchedAtMs: Long)
    private class Slot(val mutex: Mutex = Mutex(), var value: Cached? = null)
    private val permits = Semaphore(4)
    private var owner: SessionSnapshot? = null
    private var server: String? = null
    private val cache = LinkedHashMap<String, Slot>(CACHE_LIMIT, 0.75f, true)

    suspend fun logo(id: String, identity: UhdIdentity): String? = detail(id, identity)?.logoUrl

    suspend fun enrich(entries: List<HomeEntry>, identity: UhdIdentity): List<HomeEntry> {
        if (sessions.capture() !== identity.owner) return entries
        val targets = entries.mapNotNull { entry ->
            // An episode's title/artwork represents the show in Hero, so its synopsis
            // must also come from the whole series rather than reveal episode events.
            when {
                entry.type == "Episode" -> entry.seriesId
                entry.overview.isNullOrBlank() -> entry.id
                else -> null
            }
        }.distinct()
        val fetched = coroutineScope {
            targets.map { id -> async { id to detail(id, identity) } }.awaitAll().toMap()
        }
        if (sessions.capture() !== identity.owner) return entries
        return entries.map { entry ->
            val id = if (entry.type == "Episode") entry.seriesId else entry.id
            val data = fetched[id]
            entry.copy(
                overview = if (entry.type == "Episode") data?.overview else {
                    entry.overview?.takeIf { it.isNotBlank() } ?: data?.overview
                },
                logoUrl = entry.logoUrl ?: data?.logoUrl,
            )
        }
    }

    private suspend fun detail(id: String, identity: UhdIdentity): Cached? {
        val slot = synchronized(cache) {
            if (sessions.capture() !== identity.owner) return null
            if (owner !== identity.owner || server != identity.server) {
                cache.clear()
                owner = identity.owner
                server = identity.server
            }
            cache.getOrPut(id) { Slot() }.also {
                if (cache.size > CACHE_LIMIT) cache.remove(cache.keys.first())
            }
        }
        // Only requests for the same ID wait for one another. Empty successful responses also
        // have a TTL. Failures and cancellation leave the slot available for a later retry.
        return slot.mutex.withLock {
            if (sessions.capture() !== identity.owner) return@withLock null
            val now = System.nanoTime() / 1_000_000
            slot.value?.takeIf { now - it.fetchedAtMs in 0 until CACHE_TTL_MS }?.let { return@withLock it }
            try {
                val ref = uhdRef(id, "movie", "tv")
                val endpoint = if (ref.kind == "movie") "movies" else "tv"
                val detail = permits.withPermit {
                    client.get(nativePath(endpoint, ref.rawId), identity = identity).asObject()
                }
                if (sessions.capture() !== identity.owner) return@withLock null
                Cached(detail.text("description"), detail.resource(identity.server, "logo_url"), now)
                    .also { slot.value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error is UhdHttpException && error.status == 401) throw error
                // Preserve a previous synopsis on transient failures without extending its TTL.
                slot.value
            }
        }
    }

    private companion object {
        const val CACHE_TTL_MS = 30 * 60 * 1_000L
        const val CACHE_LIMIT = 64
    }
}
