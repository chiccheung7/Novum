package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded read-ahead for an explicitly eligible, immutable HTTP file. All physical requests use
 * the supplied factory, including its authentication, redirect and cleartext guards. This is an
 * additional byte buffer, not a replacement for a player's demuxer/decoded-frame cache.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ParallelRangeDataSource private constructor(private val factory: Factory) : HttpDataSource {
    class Factory(
        internal val upstreamFactory: HttpDataSource.Factory,
        internal val shouldParallelize: (Uri) -> Boolean,
        internal val enabled: Boolean = true,
    ) : HttpDataSource.Factory {
        private val permits = Semaphore(PARALLELISM)
        private val allocatedChunks = AtomicInteger()
        private val peakChunks = AtomicInteger()
        @Volatile internal var defaults = emptyMap<String, String>()
            private set
        private val unsupported = LinkedHashMap<Uri, Unit>()
        // Idle playback factories must not retain permanent worker threads.
        internal val executor = ThreadPoolExecutor(PARALLELISM, PARALLELISM, 30, TimeUnit.SECONDS,
            LinkedBlockingQueue(), { task -> Thread(task, "Novum-range-read").apply { isDaemon = true } })
            .apply { allowCoreThreadTimeOut(true) }

        internal val bufferedChunkCount: Int get() = allocatedChunks.get()
        internal val peakBufferedChunkCount: Int get() = peakChunks.get()

        override fun createDataSource(): HttpDataSource = ParallelRangeDataSource(this)
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory {
            defaults = defaultRequestProperties.toMap()
            return this
        }

        internal fun reserve(): Boolean {
            // One optimized stream at a time. Other native proxy requests retain their normal
            // sequential path rather than multiplying three workers per request.
            if (!permits.tryAcquire(PARALLELISM)) return false
            val count = allocatedChunks.addAndGet(PARALLELISM)
            peakChunks.accumulateAndGet(count, ::maxOf)
            return true
        }

        internal fun release() {
            allocatedChunks.addAndGet(-PARALLELISM)
            permits.release(PARALLELISM)
        }

        internal fun unsupported(uri: Uri): Boolean = synchronized(unsupported) { uri in unsupported }
        internal fun rememberUnsupported(uri: Uri) = synchronized(unsupported) {
            if (unsupported.size >= 16) unsupported.remove(unsupported.keys.first())
            unsupported[uri] = Unit
        }
    }

    private val requestProperties = HttpDataSource.RequestProperties()
    private val listeners = mutableListOf<TransferListener>()
    @Volatile private var sequential: HttpDataSource? = null
    @Volatile private var session: RangeSession? = null
    @Volatile private var closed = true
    private val generation = AtomicLong()
    private var original: DataSpec? = null
    private var metadata: Metadata? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var delivered = 0L
    private var currentOffset = 0

    override fun addTransferListener(transferListener: TransferListener) {
        if (!listeners.contains(transferListener)) listeners += transferListener
    }
    override fun setRequestProperty(name: String, value: String) = requestProperties.set(name, value)
    override fun clearRequestProperty(name: String) = requestProperties.remove(name)
    override fun clearAllRequestProperties() = requestProperties.clear()

    override fun open(dataSpec: DataSpec): Long {
        // All speculative ranges and a later sequential continuation belong to one request.
        // Resolve case-insensitive precedence once; mutations apply only to the next open.
        val headers = linkedMapOf<String, Pair<String, String>>()
        listOf(factory.defaults, requestProperties.snapshot, dataSpec.httpRequestHeaders).forEach { entries ->
            entries.forEach { (name, value) -> headers[name.lowercase()] = name to value }
        }
        val spec = dataSpec.buildUpon().setHttpRequestHeaders(headers.values.toMap()).build()
        val openGeneration = synchronized(this) {
            check(closed) { "Close the previous media request before reopening it" }
            closed = false
            original = spec
            metadata = null
            delivered = 0
            currentOffset = 0
            remaining = C.LENGTH_UNSET.toLong()
            generation.incrementAndGet()
        }
        val eligible = factory.enabled && !factory.unsupported(spec.uri) &&
            spec.httpMethod == DataSpec.HTTP_METHOD_GET && spec.httpBody == null &&
            spec.position <= Long.MAX_VALUE - CHUNK_BYTES &&
            spec.uri.scheme in setOf("http", "https") && !spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP) &&
            (spec.length == C.LENGTH_UNSET.toLong() || spec.length > CHUNK_BYTES) &&
            spec.httpRequestHeaders.keys.none { it.equals("Range", true) || it.startsWith("If-", true) } &&
            spec.httpRequestHeaders.entries.none { it.key.equals("Accept-Encoding", true) && !it.value.equals("identity", true) } &&
            factory.shouldParallelize(spec.uri)
        if (!eligible) return openSequential(spec, openGeneration)
        // The eligibility predicate may outlive close/reopen. Do not let that old open borrow
        // the new request's generation, or publish a delegate into the new session.
        val reserved = synchronized(this) {
            ensureOpen(openGeneration)
            factory.reserve()
        }
        if (!reserved) return openSequential(spec, openGeneration)
        val pipeline = RangeSession(spec)
        try {
            synchronized(this) {
                ensureOpen(openGeneration)
                session = pipeline
            }
            pipeline.startProbe()
            val info = pipeline.awaitMetadata()
            return synchronized(this) {
                ensureOpen(openGeneration)
                metadata = info
                remaining = if (spec.length == C.LENGTH_UNSET.toLong()) info.total - spec.position
                    else minOf(spec.length, info.total - spec.position)
                pipeline.finishOpen(info, remaining)
                remaining
            }
        } catch (error: IOException) {
            pipeline.cancel()
            synchronized(this) {
                if (session === pipeline) session = null
                ensureOpen(openGeneration)
            }
            if (error !is UnsupportedProbe) throw httpError(error, HttpDataSource.HttpDataSourceException.TYPE_OPEN, spec)
            factory.rememberUnsupported(spec.uri)
            return openSequential(spec, openGeneration)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val readGeneration = generation.get()
        // Snapshot the source once. Only a failed parallel read needs the request metadata.
        val readSource: HttpDataSource?
        val readSession: RangeSession?
        synchronized(this) {
            ensureOpen(readGeneration)
            readSource = sequential
            readSession = session
            if (readSource == null && remaining == 0L) return C.RESULT_END_OF_INPUT
        }
        readSource?.let {
            val count = it.read(buffer, offset, length)
            ensureOpen(readGeneration)
            return count
        }
        val pipeline = checkNotNull(readSession)
        try {
            val chunk = pipeline.nextChunk() ?: return C.RESULT_END_OF_INPUT
            chunk.await()
            return synchronized(this) {
                ensureOpen(readGeneration)
                val count = minOf(length, chunk.length - currentOffset)
                pipeline.copy(chunk, currentOffset, buffer, offset, count)
                delivered += count
                remaining -= count
                currentOffset += count
                if (currentOffset == chunk.length) {
                    pipeline.consumed(chunk)
                    currentOffset = 0
                }
                count
            }
        } catch (error: IOException) {
            pipeline.cancel()
            val spec: DataSpec
            val readInfo: Metadata
            synchronized(this) {
                if (session === pipeline) session = null
                ensureOpen(readGeneration)
                if (error is RepresentationChanged || isAuthenticationFailure(error)) {
                    throw httpError(error, HttpDataSource.HttpDataSourceException.TYPE_READ, original)
                }
                spec = checkNotNull(original).subrange(delivered)
                readInfo = checkNotNull(metadata)
            }
            // A transient range failure may continue sequentially, but only the same entity can
            // follow bytes already returned to a demuxer. Never splice a new resource into it.
            openSequential(spec, readGeneration, readInfo)
            val source = synchronized(this) {
                ensureOpen(readGeneration)
                checkNotNull(sequential)
            }
            val count = source.read(buffer, offset, length)
            ensureOpen(readGeneration)
            return count
        }
    }

    override fun getUri(): Uri? = sequential?.uri ?: metadata?.uri
    override fun getResponseCode(): Int = sequential?.responseCode ?: if (closed || metadata == null) -1 else
        if (original?.position == 0L && original?.length == C.LENGTH_UNSET.toLong()) 200 else 206

    override fun getResponseHeaders(): Map<String, List<String>> {
        sequential?.let { return it.responseHeaders }
        val info = metadata ?: return emptyMap()
        val spec = original ?: return emptyMap()
        val size = if (spec.length == C.LENGTH_UNSET.toLong()) info.total - spec.position
            else minOf(spec.length, info.total - spec.position)
        val headers = info.headers.filterKeys { !it.equals("Content-Length", true) && !it.equals("Content-Range", true) } +
            mapOf("Content-Length" to listOf(size.toString()))
        return if (getResponseCode() == 200) headers else headers +
            mapOf("Content-Range" to listOf("bytes ${spec.position}-${spec.position + size - 1}/${info.total}"))
    }

    override fun close() {
        val (pipeline, source) = synchronized(this) {
            closed = true
            generation.incrementAndGet()
            val old = session to sequential
            session = null
            sequential = null
            metadata = null
            original = null
            old
        }
        pipeline?.cancel()
        source?.close()
    }

    private fun upstream(): HttpDataSource = factory.upstreamFactory.createDataSource().also { source ->
        listeners.forEach(source::addTransferListener)
    }

    private fun openSequential(dataSpec: DataSpec, expectedGeneration: Long, identity: Metadata? = null): Long {
        ensureOpen(expectedGeneration)
        val source = upstream()
        val request = if (identity == null) dataSpec else dataSpec.buildUpon()
            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + mapOf("If-Match" to identity.etag))
            .build()
        try {
            synchronized(this) {
                ensureOpen(expectedGeneration)
                sequential = source
            }
            val length = source.open(request)
            if (identity != null) validateSequential(source, dataSpec, identity)
            ensureOpen(expectedGeneration)
            return length
        } catch (error: IOException) {
            closeRetiredSource(source)
            synchronized(this) { if (sequential === source) sequential = null }
            throw httpError(error, HttpDataSource.HttpDataSourceException.TYPE_OPEN, dataSpec)
        }
    }

    private fun validateSequential(source: HttpDataSource, spec: DataSpec, identity: Metadata) {
        if (source.uri != identity.uri || source.header("ETag") != identity.etag || !source.identityEncoding())
            throw RepresentationChanged()
        val range = source.header("Content-Range")?.let(::parseRange)
        if (source.responseCode == 206) {
            val expectedEnd = if (spec.length == C.LENGTH_UNSET.toLong()) identity.total - 1
                else minOf(identity.total - 1, spec.position + spec.length - 1)
            if (range == null || range.start != spec.position || range.end != expectedEnd || range.total != identity.total)
                throw RepresentationChanged()
        } else if (source.responseCode != 200 || source.header("Content-Length")?.toLongOrNull() != identity.total) {
            throw RepresentationChanged()
        }
    }

    private fun ensureOpen(expectedGeneration: Long) {
        if (closed || generation.get() != expectedGeneration) throw InterruptedIOException("Media request closed")
    }

    private fun closeRetiredSource(source: HttpDataSource) {
        try { source.close() } catch (_: Throwable) {
            // Retired requests must all be closed even if another request's cleanup fails.
        }
    }
    private fun httpError(error: IOException, type: Int, spec: DataSpec?): IOException = if (error is HttpDataSource.HttpDataSourceException) error
        else spec?.let { HttpDataSource.HttpDataSourceException.createForIOException(error, it, type) } ?: error

    private inner class RangeSession(private val spec: DataSpec) {
        private val cancelled = AtomicBoolean()
        private val released = AtomicBoolean()
        private val activeTasks = AtomicInteger()
        private val sources = ConcurrentHashMap.newKeySet<HttpDataSource>()
        private val chunks = ArrayDeque<Chunk>()
        private val infoReady = CompletableFuture<Metadata>()
        private var buffers: Array<ByteArray>? = Array(PARALLELISM) { ByteArray(CHUNK_BYTES) }
        private var info: Metadata? = null
        private var nextPosition = spec.position
        private var endPosition = Long.MAX_VALUE
        private var nextSlot = 0

        fun startProbe() = synchronized(this) {
            if (cancelled.get()) throw InterruptedIOException("Media request cancelled")
            schedule(probe = true)
        }
        fun awaitMetadata(): Metadata = await(infoReady)
        fun finishOpen(metadata: Metadata, length: Long) = synchronized(this) {
            info = metadata
            endPosition = spec.position + length
            fill()
        }

        fun nextChunk(): Chunk? = synchronized(this) {
            if (cancelled.get()) throw InterruptedIOException("Media request cancelled")
            fill()
            chunks.peekFirst()
        }

        fun copy(chunk: Chunk, from: Int, target: ByteArray, offset: Int, length: Int) = synchronized(this) {
            if (cancelled.get()) throw InterruptedIOException("Media request cancelled")
            checkNotNull(buffers)[chunk.slot].copyInto(target, offset, from, from + length)
        }

        fun consumed(chunk: Chunk) = synchronized(this) {
            check(chunks.removeFirst() === chunk)
            if (chunks.isEmpty() && nextPosition >= endPosition) {
                cancelled.set(true)
                releaseWhenFinished()
            }
            // Refill on the next read, after this caller has finished using the consumed buffer.
        }

        private fun fill() {
            while (!cancelled.get() && chunks.size < PARALLELISM && nextPosition < endPosition) schedule(probe = false)
        }

        private fun schedule(probe: Boolean) {
            val position = nextPosition
            // A small validated first range serves container headers / seek data promptly.
            // Later ranges keep the larger window for throughput and the same identity rules.
            val size = minOf((if (probe) PROBE_BYTES else CHUNK_BYTES).toLong(),
                if (probe && spec.length != C.LENGTH_UNSET.toLong()) spec.length else endPosition - position).toInt()
            val chunk = Chunk(position, size, nextSlot)
            nextSlot = (nextSlot + 1) % PARALLELISM
            nextPosition += size
            chunks.addLast(chunk)
            activeTasks.incrementAndGet()
            chunk.task = FutureTask {
                var activeSource: HttpDataSource? = null
                try {
                    val source = upstream()
                    activeSource = source
                    sources += source
                    if (cancelled.get()) throw InterruptedIOException("Media request cancelled")
                    val identity = info
                    val headers = spec.httpRequestHeaders +
                        if (identity == null) emptyMap() else mapOf("If-Match" to identity.etag)
                    val request = spec.buildUpon().setPosition(position).setLength(size.toLong()).setHttpRequestHeaders(headers).build()
                    source.open(request)
                    val observed = validateChunk(source, position, size, identity, probe)
                    if (probe) {
                        chunk.length = minOf(size.toLong(), observed.total - position).toInt()
                        nextPosition = position + chunk.length
                        infoReady.complete(observed)
                    }
                    if (cancelled.get()) throw InterruptedIOException("Media request cancelled")
                    val data = synchronized(this) { checkNotNull(buffers)[chunk.slot] }
                    var read = 0
                    while (read < chunk.length) {
                        if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Media request cancelled")
                        val count = source.read(data, read, chunk.length - read)
                        if (count == C.RESULT_END_OF_INPUT) throw EOFException("Truncated media range")
                        if (count > 0) read += count
                    }
                } catch (error: Exception) {
                    val failure = error as? IOException ?: IOException("Parallel media request failed", error)
                    if (probe) infoReady.completeExceptionally(if (probeCanFallback(failure)) UnsupportedProbe() else failure)
                    throw failure
                } finally {
                    activeSource?.let { source ->
                        closeRetiredSource(source)
                        sources -= source
                    }
                }
            }
            factory.executor.execute {
                try { chunk.task.run() } finally {
                    activeTasks.decrementAndGet()
                    releaseWhenFinished()
                }
            }
        }

        fun cancel() {
            cancelled.set(true)
            infoReady.completeExceptionally(InterruptedIOException("Media request cancelled"))
            synchronized(this) { chunks.forEach { it.task.cancel(true) }; chunks.clear() }
            sources.forEach(::closeRetiredSource)
            releaseWhenFinished()
        }

        private fun releaseWhenFinished() {
            if (cancelled.get() && activeTasks.get() == 0 && released.compareAndSet(false, true)) {
                synchronized(this) { buffers = null }
                factory.release()
            }
        }
    }

    private class Chunk(val position: Long, var length: Int, val slot: Int) {
        lateinit var task: FutureTask<Unit>
        fun await() = await(task)
    }

    private data class Metadata(val uri: Uri, val etag: String, val total: Long, val headers: Map<String, List<String>>)
    private class UnsupportedProbe : IOException("Parallel ranges unavailable")
    private class RepresentationChanged : IOException("Media representation changed during range read")
    private class RangeUnavailable : IOException("Server stopped serving byte ranges")

    private fun validateChunk(source: HttpDataSource, position: Long, length: Int, identity: Metadata?, probe: Boolean): Metadata {
        fun invalid(): Nothing = if (probe) throw UnsupportedProbe() else throw RepresentationChanged()
        if (source.responseCode != 206) {
            if (!probe && identity != null && source.responseCode == 200 && source.uri == identity.uri &&
                source.header("ETag") == identity.etag && source.identityEncoding()) throw RangeUnavailable()
            invalid()
        }
        if (!source.identityEncoding()) invalid()
        val range = source.header("Content-Range")?.let(::parseRange) ?: invalid()
        val expectedEnd = minOf(range.total - 1, position + length - 1)
        if (range.start != position || range.end != expectedEnd ||
            source.header("Content-Length")?.toLongOrNull() != range.end - range.start + 1) invalid()
        val etag = source.header("ETag")?.takeIf(::isStrongMediaEtag) ?: invalid()
        if (!isMediaFileType(source.header("Content-Type").orEmpty())) invalid()
        val uri = source.uri ?: invalid()
        if (identity != null && (uri != identity.uri || etag != identity.etag || range.total != identity.total)) invalid()
        return Metadata(uri, etag, range.total, source.responseHeaders)
    }

    private fun probeCanFallback(error: IOException): Boolean = error is UnsupportedProbe ||
        error is HttpDataSource.InvalidResponseCodeException && error.responseCode in setOf(400, 405, 416)

    companion object {
        private const val PROBE_BYTES = 65_536
        private const val CHUNK_BYTES = 1_048_576
        private const val PARALLELISM = 3
        private fun HttpDataSource.header(name: String): String? = mediaHeader(responseHeaders, name)
        private fun HttpDataSource.identityEncoding(): Boolean = hasIdentityMediaEncoding(responseHeaders)
        private fun parseRange(value: String): MediaByteRange? = parseMediaByteRange(value)
        private fun isAuthenticationFailure(error: IOException): Boolean = error is HttpDataSource.InvalidResponseCodeException &&
            error.responseCode in setOf(401, 403, 412)
        private fun <T> await(future: java.util.concurrent.Future<T>): T = try { future.get() }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException("Media request interrupted") }
            catch (_: java.util.concurrent.CancellationException) { throw InterruptedIOException("Media request cancelled") }
            catch (error: ExecutionException) { throw (error.cause as? IOException ?: IOException("Media range failed", error.cause)) }
    }
}
