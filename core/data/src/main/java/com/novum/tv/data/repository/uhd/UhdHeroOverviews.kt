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

/** MediaSummary omits description; only the selected Hero items need detail requests. */
internal class UhdHeroOverviews(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
) {
    private data class Cached(val overview: String?, val fetchedAtMs: Long)
    private val mutex = Mutex()
    private var owner: SessionSnapshot? = null
    private val cache = LinkedHashMap<String, Cached>()

    suspend fun enrich(entries: List<HomeEntry>, identity: UhdIdentity): List<HomeEntry> = mutex.withLock {
        if (sessions.capture() !== identity.owner) return@withLock entries
        if (owner !== identity.owner) {
            cache.clear()
            owner = identity.owner
        }
        val now = System.nanoTime() / 1_000_000
        val targets = entries.mapNotNull { entry ->
            // An episode's title/artwork represents the show in Hero, so its synopsis
            // must also come from the whole series rather than reveal episode events.
            when {
                entry.type == "Episode" -> entry.seriesId
                entry.overview.isNullOrBlank() -> entry.id
                else -> null
            }
        }.distinct().filter { id -> cache[id]?.let { now - it.fetchedAtMs in 0 until CACHE_TTL_MS } != true }
        val permits = Semaphore(4)
        val fetched = coroutineScope {
            targets.map { id -> async {
                permits.withPermit {
                    try {
                        val ref = uhdRef(id, "movie", "tv")
                        val endpoint = if (ref.kind == "movie") "movies" else "tv"
                        val detail = client.get(nativePath(endpoint, ref.rawId), identity = identity).asObject()
                        id to Cached(detail.text("description"), now)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (error is UhdHttpException && error.status == 401) throw error
                        // An unavailable synopsis must not hide the rest of the home feed.
                        null
                    }
                }
            } }.awaitAll().filterNotNull()
        }
        if (sessions.capture() !== identity.owner) return@withLock entries
        fetched.forEach { (id, synopsis) ->
            cache.remove(id)
            cache[id] = synopsis
        }
        while (cache.size > CACHE_LIMIT) cache.remove(cache.keys.first())
        entries.map { entry ->
            val id = if (entry.type == "Episode") entry.seriesId else entry.id
            entry.copy(overview = if (entry.type == "Episode") cache[id]?.overview else {
                entry.overview?.takeIf { it.isNotBlank() } ?: cache[id]?.overview
            })
        }
    }

    private companion object {
        const val CACHE_TTL_MS = 30 * 60 * 1_000L
        const val CACHE_LIMIT = 64
    }
}
