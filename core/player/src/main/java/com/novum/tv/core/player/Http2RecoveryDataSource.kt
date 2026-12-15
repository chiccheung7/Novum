package com.novum.tv.core.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException

/**
 * A single HTTP/2 PROTOCOL_ERROR or INTERNAL_ERROR stream reset may retry through the same
 * protected playback client using HTTP/1.1. Delivered bytes require a verified finite entity.
 * Other I/O failures retain their normal behavior. This does not alter the app's other clients.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Http2RecoveryDataSource private constructor(private val factory: Factory) : HttpDataSource {
    class Factory internal constructor(
        internal val primary: HttpDataSource.Factory,
        internal val http1: HttpDataSource.Factory,
    ) : HttpDataSource.Factory {
        constructor(protectedClient: OkHttpClient) : this(
            CancelableOkHttpDataSourceFactory(protectedClient, singleUse = true),
            CancelableOkHttpDataSourceFactory(
                protectedClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build(),
                singleUse = true,
            ),
        )

        @Volatile internal var defaults = emptyMap<String, String>()
            private set

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory = apply {
            defaults = defaultRequestProperties.toMap()
        }

        override fun createDataSource(): HttpDataSource = Http2RecoveryDataSource(this)
    }

    private val lock = Any()
    private val properties = HttpDataSource.RequestProperties()
    private val listeners = mutableListOf<TransferListener>()
    private var closed = true
    private var generation = 0L
    private var active: HttpDataSource? = null
    private var original: DataSpec? = null
    private var response: Response? = null
    private var entity: Entity? = null
    private var delivered = 0L
    private var recovered = false
    private var openingGeneration: Long? = null
    private var readingGeneration: Long? = null

    override fun addTransferListener(transferListener: TransferListener) {
        if (!listeners.contains(transferListener)) listeners += transferListener
    }
    override fun setRequestProperty(name: String, value: String) = properties.set(name, value)
    override fun clearRequestProperty(name: String) = properties.remove(name)
    override fun clearAllRequestProperties() = properties.clear()

    override fun open(dataSpec: DataSpec): Long {
        // Freeze defaults for this logical request, preserving the normal case-insensitive
        // factory < source < DataSpec header precedence on both physical attempts.
        val headers = linkedMapOf<String, Pair<String, String>>()
        listOf(factory.defaults, properties.snapshot, dataSpec.httpRequestHeaders).forEach { entries ->
            entries.forEach { (name, value) -> headers[name.lowercase()] = name to value }
        }
        val spec = dataSpec.buildUpon().setHttpRequestHeaders(headers.values.toMap()).build()
        val current = synchronized(lock) {
            check(closed) { "Close the previous media request before reopening it" }
            closed = false
            original = spec
            response = null
            entity = null
            delivered = 0
            recovered = false
            ++generation
            openingGeneration = generation
            generation
        }
        try {
            val source = install(factory.primary, current)
            try {
                val length = source.open(spec)
                val observed = Response.capture(source, length)
                synchronized(lock) {
                    ensureOpen(current)
                    response = observed
                    entity = observed.entity(spec)
                }
                return length
            } catch (error: IOException) {
                return recover(error, current).second
            }
        } catch (error: RuntimeException) {
            // open may itself read (Media3 skips bytes when a server ignores Range). Its
            // stream, or the response sampled immediately afterward, can race close too.
            throwIfRetired(error, current)
        } finally {
            synchronized(lock) { if (openingGeneration == current) openingGeneration = null }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        // Capture both under the same lock without allocating a Pair per media read.
        val current: Long
        val source: HttpDataSource
        synchronized(lock) {
            ensureOpen(generation)
            source = checkNotNull(active)
            readingGeneration = generation
            current = generation
        }
        try {
            val count = try { source.read(buffer, offset, length) }
            catch (error: IOException) {
                // This second read deliberately has no retry loop. A second failure is terminal.
                recover(error, current).first.read(buffer, offset, length)
            }
            return synchronized(lock) {
                ensureOpen(current)
                if (count > 0) delivered += count
                count
            }
        } catch (error: RuntimeException) {
            // Media3 clears its response stream/DataSpec during close. A racing read may
            // consequently throw NPE, including while it wraps a cancelled socket read.
            // Normalize only retired work; an active delegate's real bug must remain visible.
            throwIfRetired(error, current)
        } finally {
            synchronized(lock) { if (readingGeneration == current) readingGeneration = null }
        }
    }

    // An unsuccessful open (401/403, for example) may still have response metadata on the
    // delegate. Keep HttpDataSource's error-response contract until the caller closes it.
    override fun getUri(): Uri? = synchronized(lock) { response?.uri ?: active?.uri }
    override fun getResponseCode(): Int = synchronized(lock) { response?.code ?: active?.responseCode ?: -1 }
    override fun getResponseHeaders(): Map<String, List<String>> = synchronized(lock) { response?.headers ?: active?.responseHeaders ?: emptyMap() }

    override fun close() {
        val (source, ioInFlight) = synchronized(lock) {
            val ioInFlight = readingGeneration == generation || openingGeneration == generation
            closed = true
            ++generation
            original = null
            response = null
            entity = null
            active.also { active = null } to ioInFlight
        }
        try { source?.close() }
        catch (error: AssertionError) {
            // Okio's timeout queue can assert while its response-body cleanup races a
            // cancelled socket read. The call has already been retired above; keep this
            // narrow to in-flight I/O so unrelated close assertions remain visible.
            if (!ioInFlight) throw error
            Log.i(TAG, "HTTP close completed with retired_io_cleanup")
        }
        catch (error: RuntimeException) {
            // Okio may race its response-body cleanup against the cancelled read's timeout
            // bookkeeping. The actual Call has already been cancelled by our physical source.
            if (!ioInFlight) throw error
            Log.i(TAG, "HTTP close completed with retired_io_cleanup")
        }
    }

    private fun install(upstream: HttpDataSource.Factory, current: Long): HttpDataSource {
        synchronized(lock) { ensureOpen(current) }
        val source = upstream.createDataSource()
        try {
            listeners.forEach(source::addTransferListener)
            synchronized(lock) {
                ensureOpen(current)
                active = source
            }
            return source
        } catch (error: Exception) {
            closeRetiredSource(source)
            throw error
        }
    }

    private fun recover(error: IOException, current: Long): Pair<HttpDataSource, Long> {
        if (!isRecoverableHttp2Reset(error)) throw error
        val attempt = synchronized(lock) {
            ensureOpen(current)
            val spec = checkNotNull(original)
            if (recovered || spec.httpMethod != DataSpec.HTTP_METHOD_GET || spec.httpBody != null ||
                spec.uri.scheme !in setOf("http", "https")) throw error
            val identity = entity
            if (delivered > 0 && (identity == null || delivered >= identity.length)) {
                Log.i(TAG, "HTTP/2 recovery skipped reason=unverified_entity")
                throw error
            }
            recovered = true
            Attempt(spec, delivered, response, identity, active.also { active = null })
        }
        closeRetiredSource(attempt.old)
        val request = if (attempt.bytes == 0L) attempt.spec else attempt.spec.subrange(attempt.bytes).buildUpon()
            .setHttpRequestHeaders(attempt.spec.httpRequestHeaders.filterKeys { !it.equals("If-Match", true) } +
                ("If-Match" to checkNotNull(attempt.entity).etag)).build()
        Log.i(TAG, "HTTP/2 recovery started path=${if (attempt.bytes == 0L) "initial" else "validated_range"}")
        var source: HttpDataSource? = null
        var opened = false
        try {
            source = install(factory.http1, current)
            val length = source.open(request)
            opened = true
            val observed = Response.capture(source, length)
            if (attempt.bytes > 0) {
                val expected = checkNotNull(attempt.entity)
                val resumed = observed.entity(request)
                if (resumed == null || resumed.uri != expected.uri || resumed.etag != expected.etag ||
                    resumed.total != expected.total || resumed.length != expected.length - attempt.bytes)
                    throw IOException("Media representation changed during HTTP protocol recovery")
            } else if (attempt.response != null && !observed.matchesUnconsumed(attempt.response)) {
                // A native proxy may already have advertised these headers, even though its
                // demuxer has received zero body bytes. Do not change the response shape.
                throw IOException("Media response changed during HTTP protocol recovery")
            }
            synchronized(lock) {
                ensureOpen(current)
                if (response == null) {
                    response = observed
                    entity = observed.entity(attempt.spec)
                }
            }
            Log.i(TAG, "HTTP/2 recovery completed")
            return source to length
        } catch (failure: IOException) {
            // A failed recovery open can itself have an HTTP error response. Snapshot it
            // before cleanup so 401/403 metadata is not replaced with -1 or stale 200 headers.
            val errorResponse = if (!opened) source?.let { Response.capture(it, C.LENGTH_UNSET.toLong()) } else null
            closeRetiredSource(source)
            synchronized(lock) {
                if (!isRetired(current) && active === source) {
                    if (errorResponse != null && errorResponse.code >= 100) {
                        response = errorResponse
                        entity = null
                    }
                    active = null
                }
            }
            if (failure !== error) failure.addSuppressed(error)
            throw failure
        }
    }

    private fun ensureOpen(current: Long) {
        if (isRetired(current)) throw InterruptedIOException("Media request closed")
    }

    private fun closeRetiredSource(source: HttpDataSource?) {
        try { source?.close() } catch (_: Throwable) {
            // Cleanup must not replace the original failure or prevent protocol recovery.
        }
    }

    private fun isRetired(current: Long): Boolean = closed || generation != current || Thread.currentThread().isInterrupted

    private fun throwIfRetired(error: RuntimeException, current: Long): Nothing {
        if (!synchronized(lock) { isRetired(current) }) throw error
        throw InterruptedIOException("Media request closed").apply { initCause(error) }
    }

    private data class Attempt(val spec: DataSpec, val bytes: Long, val response: Response?, val entity: Entity?, val old: HttpDataSource?)
    private data class Entity(val uri: Uri, val etag: String, val total: Long, val length: Long)
    private data class Response(val uri: Uri?, val code: Int, val headers: Map<String, List<String>>, val length: Long) {
        fun matchesUnconsumed(other: Response): Boolean = uri == other.uri && code == other.code &&
            length == other.length && mediaHeader(headers, "Content-Type") == mediaHeader(other.headers, "Content-Type") &&
            mediaHeader(headers, "Content-Range") == mediaHeader(other.headers, "Content-Range") &&
            mediaHeader(headers, "Content-Encoding") == mediaHeader(other.headers, "Content-Encoding") &&
            validators("ETag") == other.validators("ETag") && validators("Last-Modified") == other.validators("Last-Modified")

        // Compare the full exposed values, including presence and ambiguous duplicates:
        // retaining an old validator above a different body would mislead range prefetch.
        private fun validators(name: String): List<String> = headers.entries
            .filter { it.key.equals(name, true) }.flatMap { it.value }

        fun entity(spec: DataSpec): Entity? {
            if (spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP) || !hasIdentityMediaEncoding(headers) ||
                !isMediaFileType(mediaHeader(headers, "Content-Type").orEmpty()) ||
                spec.httpRequestHeaders.any { (name, value) ->
                    name.equals("Range", true) || name.equals("Accept-Encoding", true) && !value.equals("identity", true) ||
                        name.startsWith("If-", true) && !name.equals("If-Match", true)
                }) return null
            val etag = mediaHeader(headers, "ETag")?.takeIf(::isStrongMediaEtag) ?: return null
            if (spec.httpRequestHeaders.any { (name, value) -> name.equals("If-Match", true) && value != etag }) return null
            val finalUri = uri ?: return null
            val contentLength = mediaHeader(headers, "Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val total = when (code) {
                200 -> if (spec.position == 0L) contentLength else return null
                206 -> {
                    val range = mediaHeader(headers, "Content-Range")?.let(::parseMediaByteRange) ?: return null
                    val remaining = range.total - spec.position
                    val expected = if (spec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(remaining, spec.length)
                    if (remaining <= 0 || range.start != spec.position || range.end - range.start + 1 != expected || contentLength != expected)
                        return null
                    range.total
                }
                else -> return null
            }
            val expected = if (spec.length == C.LENGTH_UNSET.toLong()) total - spec.position else minOf(total - spec.position, spec.length)
            if (expected <= 0 || length != expected) return null
            return Entity(finalUri, etag, total, expected)
        }

        companion object {
            fun capture(source: HttpDataSource, length: Long) = Response(source.uri, source.responseCode,
                source.responseHeaders.mapValues { it.value.toList() }, length)
        }
    }

    companion object {
        private const val TAG = "NovumMediaHttp"
        private fun isRecoverableHttp2Reset(error: IOException): Boolean {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
            return causes.none { it is InterruptedIOException || it is HttpDataSource.InvalidResponseCodeException } &&
                causes.any { it is StreamResetException &&
                    (it.errorCode == ErrorCode.PROTOCOL_ERROR || it.errorCode == ErrorCode.INTERNAL_ERROR) }
        }
    }
}
