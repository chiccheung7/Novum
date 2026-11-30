package com.novum.tv.data.line

import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.emby.addEmbySessionAuthentication
import com.novum.tv.data.remote.emby.parseMediaContentRange
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume

enum class MediaRangeProbeOutcome { Success, Unsupported, Unauthorized, InvalidRange, HttpError, Timeout, NetworkError, SessionChanged, Busy }

/**
 * A bounded sample of this media resource, not a measurement of the TV/line's maximum capacity.
 * Rates are bits/second. Whole-request average includes connection and response wait; sustained rate
 * starts at first body byte; the minimum uses only complete one-second windows (null if too short).
 * No signed URL, path, credential or exception text is exposed to presentation/logging.
 */
data class MediaRangeProbeResult(
    val outcome: MediaRangeProbeOutcome,
    val bytesRead: Long = 0,
    val elapsedMs: Long = 0,
    val timeToFirstByteMs: Long? = null,
    val averageBitsPerSecond: Long? = null,
    val sustainedBitsPerSecond: Long? = null,
    val minimumWindowBitsPerSecond: Long? = null,
    val finalOrigin: String? = null,
    val httpStatus: Int? = null,
    /** True only when the validated requested range was read in full; Timeout may carry partial rates. */
    val sampleComplete: Boolean = false,
)

/** Explicit user/failure-diagnostic API only; never called by auto line selection. */
@Singleton
class MediaRangeProbe @Inject constructor(private val sessionHolder: SessionHolder) {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addEmbySessionAuthentication(sessionHolder)
        .addCleartextOriginGuard(sessionHolder)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val owner = request.tag(SessionSnapshot::class.java)
            if (sessionHolder.capture() !== owner) throw IOException("Playback session changed")
            if (request.tag(ProbeOrigin::class.java)?.https == true && !request.url.isHttps) {
                throw IOException("Media HTTPS downgrade refused")
            }
            chain.proceed(request)
        }
        .build()

    suspend fun probe(
        plan: PlaybackPlan,
        startByte: Long = 0L,
        maxBytes: Long = 8L * 1024 * 1024,
        timeoutMs: Long = 8_000L,
    ): MediaRangeProbeResult {
        val owner = sessionHolder.capture()
        if (plan.accountNamespace == null || plan.accountNamespace != owner.playbackPrefsNamespace()) {
            return MediaRangeProbeResult(MediaRangeProbeOutcome.Unauthorized)
        }
        val url = plan.url.toHttpUrlOrNull()
        if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            plan.method == PlayMethod.Transcode || url.encodedPath.endsWith(".m3u8", true) ||
            url.encodedPath.endsWith(".mpd", true) || startByte < 0 || maxBytes <= 0 || timeoutMs <= 0
        ) return MediaRangeProbeResult(MediaRangeProbeOutcome.Unsupported)
        if (!sessionHolder.isCleartextAllowed(plan.url)) return MediaRangeProbeResult(MediaRangeProbeOutcome.Unauthorized)
        val limit = maxBytes.coerceAtMost(16L * 1024 * 1024)
        if (startByte > Long.MAX_VALUE - limit) return MediaRangeProbeResult(MediaRangeProbeOutcome.Unsupported)
        if (!running.compareAndSet(false, true)) return MediaRangeProbeResult(MediaRangeProbeOutcome.Busy)
        try {
            val request = Request.Builder().url(url)
                .header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=$startByte-${startByte + limit - 1}")
                .tag(SessionSnapshot::class.java, owner)
                .tag(ProbeOrigin::class.java, ProbeOrigin(url.isHttps))
                .build()
            val call = client.newCall(request)
            val budgetMs = timeoutMs.coerceAtMost(15_000L)
            call.timeout().timeout(budgetMs, TimeUnit.MILLISECONDS)
            val start = System.nanoTime()
            return suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val outcome = when {
                            sessionHolder.capture() !== owner -> MediaRangeProbeOutcome.SessionChanged
                            e is InterruptedIOException -> MediaRangeProbeOutcome.Timeout
                            else -> MediaRangeProbeOutcome.NetworkError
                        }
                        continuation.resume(MediaRangeProbeResult(outcome, elapsedMs = elapsedMs(start)))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = try {
                            sample(response, owner, startByte, limit, start, start + budgetMs * 1_000_000L) { continuation.isActive }
                        } finally {
                            // Never let response.close() drain an ignored Range/full movie to reuse a socket.
                            call.cancel()
                            response.close()
                        }
                        continuation.resume(result)
                    }
                })
            }
        } finally {
            running.set(false)
        }
    }

    private fun sample(
        response: Response,
        owner: SessionSnapshot,
        requestedStart: Long,
        limit: Long,
        start: Long,
        deadline: Long,
        isActive: () -> Boolean,
    ): MediaRangeProbeResult {
        val origin = response.request.url.originForDisplay()
        var bytes = 0L
        var firstByte: Long? = null
        var firstChunkBytes = 0L
        var minimum: Long? = null
        fun result(outcome: MediaRangeProbeOutcome): MediaRangeProbeResult {
            val elapsed = elapsedMs(start)
            val successful = outcome == MediaRangeProbeOutcome.Success
            val usableSample = bytes > 0L && (successful || outcome == MediaRangeProbeOutcome.Timeout)
            return MediaRangeProbeResult(outcome, bytes, elapsed, firstByte?.let { elapsedMs(start, it) },
                if (usableSample) rate(bytes, System.nanoTime() - start) else null,
                if (usableSample && firstByte != null && bytes > firstChunkBytes)
                    rate(bytes - firstChunkBytes, System.nanoTime() - firstByte!!) else null,
                if (usableSample) minimum else null, origin, response.code, successful)
        }
        if (sessionHolder.capture() !== owner) return result(MediaRangeProbeOutcome.SessionChanged)
        if (response.code != 206) return result(when {
            response.code == 401 || response.code == 403 -> MediaRangeProbeOutcome.Unauthorized
            response.isSuccessful -> MediaRangeProbeOutcome.InvalidRange
            else -> MediaRangeProbeOutcome.HttpError
        })
        val range = response.header("Content-Range")?.let(::parseMediaContentRange)
            ?: return result(MediaRangeProbeOutcome.InvalidRange)
        val type = response.header("Content-Type").orEmpty().lowercase()
        if (range.start != requestedStart || range.endInclusive >= requestedStart + limit ||
            type.contains("multipart/") || type.contains("html") || type.contains("json") ||
            type.contains("mpegurl") || type.contains("dash+xml") ||
            response.header("Content-Encoding")?.let { !it.equals("identity", true) } == true
        ) return result(MediaRangeProbeOutcome.InvalidRange)
        val expected = range.endInclusive - range.start + 1
        val body = response.body
        if (body.contentLength() >= 0 && body.contentLength() != expected) return result(MediaRangeProbeOutcome.InvalidRange)
        try {
            val input = body.byteStream()
            val buffer = ByteArray(32 * 1024)
            var windowStart: Long? = null
            var windowBytes = 0L
            while (bytes < expected && isActive()) {
                if (sessionHolder.capture() !== owner) return result(MediaRangeProbeOutcome.SessionChanged)
                if (System.nanoTime() >= deadline) return result(MediaRangeProbeOutcome.Timeout)
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), expected - bytes).toInt())
                if (count < 0) return result(MediaRangeProbeOutcome.InvalidRange)
                if (count == 0) continue
                val now = System.nanoTime()
                val firstChunk = firstByte == null
                if (firstChunk) { firstByte = now; firstChunkBytes = count.toLong(); windowStart = now }
                bytes += count
                if (!firstChunk) windowBytes += count
                val windowNanos = now - requireNotNull(windowStart)
                if (windowNanos >= 1_000_000_000L) {
                    val windowRate = rate(windowBytes, windowNanos)
                    minimum = minimum?.let { minOf(it, windowRate) } ?: windowRate
                    windowStart = now
                    windowBytes = 0L
                }
            }
            if (sessionHolder.capture() !== owner) return result(MediaRangeProbeOutcome.SessionChanged)
            return result(if (bytes == expected) MediaRangeProbeOutcome.Success else MediaRangeProbeOutcome.NetworkError)
        } catch (error: IOException) {
            return result(when {
                sessionHolder.capture() !== owner -> MediaRangeProbeOutcome.SessionChanged
                error is InterruptedIOException || System.nanoTime() >= deadline -> MediaRangeProbeOutcome.Timeout
                else -> MediaRangeProbeOutcome.NetworkError
            })
        }
    }

    private data class ProbeOrigin(val https: Boolean)
}

private fun elapsedMs(start: Long, end: Long = System.nanoTime()): Long = ((end - start) / 1_000_000L).coerceAtLeast(0)
private fun rate(bytes: Long, nanos: Long): Long = (bytes * 8.0 * 1_000_000_000.0 / nanos.coerceAtLeast(1)).toLong()
private fun HttpUrl.originForDisplay(): String = newBuilder().username("").password("").encodedPath("/")
    .query(null).fragment(null).build().toString().trimEnd('/')
