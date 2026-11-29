package com.novum.tv.data.remote.emby

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Safe display metadata only: signed paths, queries and user information never leave this class. */
data class MediaRouteStatus(val active: Boolean = false, val origin: String? = null, val reused: Boolean = false)

/**
 * One in-memory route for one exact parent URL in one active playback plan. The owner must activate
 * the plan before preparing media, and clear it on disposal. No URLs are persisted or shared across
 * plan identities, session snapshots, fallback streams or resources. Range and all query bytes are
 * preserved by substituting only the confirmed final URL as a whole.
 */
class PlanMediaUrlReuse(
    private val sessionHolder: SessionHolder,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Binding(val identity: Any, val parent: HttpUrl, val owner: SessionSnapshot) {
        var finalUrl: HttpUrl? = null
        var confirmedAtMs: Long = 0L
    }

    private val lock = Any()
    private var binding: Binding? = null
    private val mutableStatus = MutableStateFlow(MediaRouteStatus())
    val status: StateFlow<MediaRouteStatus> = mutableStatus.asStateFlow()

    fun activate(planIdentity: Any, parentUrl: String) = synchronized(lock) {
        val url = parentUrl.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        val owner = sessionHolder.capture()
        val old = binding
        if (url == null || owner.playbackPrefsNamespace() == null) {
            binding = null
            mutableStatus.value = MediaRouteStatus()
        } else if (old == null || old.identity !== planIdentity || old.parent != url || old.owner !== owner) {
            binding = Binding(planIdentity, url, owner)
            mutableStatus.value = MediaRouteStatus(active = true)
        }
    }

    fun clear() = synchronized(lock) {
        binding = null
        mutableStatus.value = MediaRouteStatus()
    }

    internal fun verifyOwner(owner: SessionSnapshot) {
        if (sessionHolder.capture() !== owner) {
            synchronized(lock) {
                if (binding?.owner === owner) {
                    binding = null
                    mutableStatus.value = MediaRouteStatus()
                }
            }
            throw IOException("Playback session changed")
        }
    }

    internal val interceptor = Interceptor { chain ->
        val original = chain.request()
        val active = synchronized(lock) {
            binding?.takeIf { it.parent == original.url && original.method == "GET" && original.body == null }
        }
        if (active == null) return@Interceptor chain.proceed(original)
        checkOwner(active)
        val cached = synchronized(lock) {
            active.finalUrl?.takeIf { nowMs() - active.confirmedAtMs in 0 until MAX_REUSE_MS }
                .also { if (it == null) active.finalUrl = null }
        }
        fun request(url: HttpUrl): Request = original.newBuilder()
            .url(url)
            .tag(SessionSnapshot::class.java, active.owner)
            .tag(MediaRequestOrigin::class.java, MediaRequestOrigin(active.parent, active.owner))
            .apply { if (!url.sameMediaOrigin(active.parent)) stripMediaCredentials() }
            .build()

        var reused = cached != null && cached != active.parent
        var response = try {
            chain.proceed(request(cached ?: active.parent))
        } catch (error: IOException) {
            if (!reused || chain.call().isCanceled()) throw error
            checkOwner(active)
            synchronized(lock) { active.finalUrl = null }
            reused = false
            chain.proceed(request(active.parent))
        }
        if (reused && response.code in setOf(401, 403, 404, 410)) {
            response.close()
            checkOwner(active)
            synchronized(lock) { active.finalUrl = null }
            reused = false
            response = chain.proceed(request(active.parent))
        }
        checkOwner(active, response)
        synchronized(lock) {
            if (binding === active) {
                mutableStatus.value = MediaRouteStatus(true, response.request.url.mediaOrigin(), reused)
                if (response.confirmsMedia(original) &&
                    !(active.parent.isHttps && !response.request.url.isHttps) &&
                    response.request.url.username.isEmpty() && response.request.url.password.isEmpty()
                ) {
                    active.finalUrl = response.request.url
                    if (!reused) active.confirmedAtMs = nowMs()
                }
            }
        }
        response
    }

    private fun checkOwner(active: Binding, response: Response? = null) {
        if (sessionHolder.capture() !== active.owner) {
            response?.close()
            synchronized(lock) {
                if (binding === active) {
                    binding = null
                    mutableStatus.value = MediaRouteStatus()
                }
            }
            throw IOException("Playback session changed")
        }
    }

    private fun Response.confirmsMedia(original: Request): Boolean {
        val type = header("Content-Type").orEmpty().substringBefore(';').lowercase()
        if (type.contains("mpegurl") || type.contains("dash+xml") || type.contains("html") || type.contains("json")) return false
        if (code == 206) {
            val requestedStart = original.header("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
                ?: return false
            val range = header("Content-Range")?.let { parseMediaContentRange(it) } ?: return false
            val requestedEnd = original.header("Range")?.substringAfter('-')?.toLongOrNull()
            return range.start == requestedStart && (requestedEnd == null || range.endInclusive <= requestedEnd) &&
                (body.contentLength() < 0 || body.contentLength() == range.endInclusive - range.start + 1)
        }
        return code == 200 && original.header("Range") == null &&
            (type.startsWith("video/") || type.startsWith("audio/") || type == "application/octet-stream")
    }

    private companion object { const val MAX_REUSE_MS = 60_000L }
}

/** Install before or after Emby authentication; the original credential origin remains authoritative. */
fun OkHttpClient.Builder.addPlanMediaUrlReuse(reuse: PlanMediaUrlReuse): OkHttpClient.Builder =
    addInterceptor(reuse.interceptor).addNetworkInterceptor { chain ->
        val request = chain.request()
        val scope = request.tag(MediaRequestOrigin::class.java)
        if (scope == null) chain.proceed(request) else {
            reuse.verifyOwner(scope.owner)
            if (scope.origin.isHttps && !request.url.isHttps) throw IOException("Media HTTPS downgrade refused")
            val guarded = request.newBuilder().apply {
                if (!scope.origin.sameMediaOrigin(request.url)) stripMediaCredentials()
            }.build()
            chain.proceed(guarded)
        }
    }

internal class MediaRequestOrigin(val origin: HttpUrl, val owner: SessionSnapshot) {
    override fun toString(): String = "MediaRequestOrigin(redacted)"
}
internal fun HttpUrl.sameMediaOrigin(other: HttpUrl): Boolean = scheme == other.scheme && host == other.host && port == other.port
internal fun HttpUrl.mediaOrigin(): String = newBuilder().username("").password("").encodedPath("/")
    .query(null).fragment(null).build().toString().trimEnd('/')
internal fun Request.Builder.stripMediaCredentials() {
    listOf("X-Emby-Token", "X-Emby-Authorization", "Authorization", "Proxy-Authorization", "Cookie")
        .forEach { removeHeader(it) }
}

/** A single byte range; malformed, wildcard and multipart ranges are deliberately rejected. */
data class MediaContentRange(val start: Long, val endInclusive: Long, val totalBytes: Long)
fun parseMediaContentRange(value: String): MediaContentRange? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE).matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    return MediaContentRange(start, end, total).takeIf { start >= 0 && end >= start && total > end }
}
