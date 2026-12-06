package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class NativeMediaRole { RequiredMedia, OptionalSubtitle }

/**
 * Native engines receive only opaque loopback URLs. Every upstream request, including HLS
 * segments/keys/subtitles, passes through the existing authenticated, redirect-safe DataSource.
 * No token, upstream redirect, cookie or upstream URL is returned to the native HTTP client.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NativeMediaProxy(
    private val factory: DataSource.Factory,
    private val optionalRequestTimeoutMs: Long = 3_000,
    private val onOptionalSubtitleError: (IOException) -> Unit = {},
    private val onError: (IOException) -> Unit,
) : Closeable {
    private data class Route(val uri: Uri, val role: NativeMediaRole) {
        val unavailable = AtomicBoolean()
        val failureReported = AtomicBoolean()
    }
    private class SourceLease(val source: DataSource) {
        private val closing = AtomicBoolean()
        fun close() {
            // DataSource implementations need not support concurrent or repeated close.
            if (closing.compareAndSet(false, true)) source.close()
        }
    }
    private val lifecycleLock = Any()
    private val closed = AtomicBoolean()
    private val sources = ConcurrentHashMap<String, Route>()
    private val paths = ConcurrentHashMap<Route, String>()
    private val activeSources = ConcurrentHashMap.newKeySet<SourceLease>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    // Every admitted client gets a worker; a long video response must not leave an
    // optional subtitle queued indefinitely before its deadline can be registered.
    private val workers = Executors.newFixedThreadPool(8) { task ->
        Thread(task, "Novum-native-media").apply { isDaemon = true }
    }
    private val cancellations = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "Novum-native-media-cancel").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    // The pinned JNI bridge serializes asynchronous subtitle commands with Surface
    // changes and shutdown. Close a stalled optional loopback response before the
    // five-second native watchdog, and cancel the protected upstream request as well.
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "Novum-native-subtitle-deadline").apply { isDaemon = true }
    }
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val acceptor = Thread({
        while (!closed.get()) {
            try {
                val client = server.accept().apply { soTimeout = 20_000 }
                val accepted = synchronized(lifecycleLock) {
                    if (closed.get() || !client.inetAddress.isLoopbackAddress || clients.size >= 8) false
                    else { clients += client; true }
                }
                if (!accepted) {
                    client.close()
                } else {
                    try { workers.execute { serve(client) } }
                    catch (_: RejectedExecutionException) { clients -= client; client.close() }
                }
            } catch (_: IOException) { if (closed.get() || server.isClosed) break }
        }
    }, "Novum-native-accept").apply { isDaemon = true; start() }

    fun route(uri: Uri, role: NativeMediaRole = NativeMediaRole.RequiredMedia): Uri = synchronized(lifecycleLock) {
        if (closed.get()) throw IOException("The native media transport is closed")
        require(uri.scheme in setOf("http", "https")) { "Native playback requires an HTTP(S) source" }
        val entry = Route(uri, role)
        val path = paths.getOrPut(entry) {
            val extension = uri.lastPathSegment?.substringAfterLast('.', "")
                ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }?.let { ".$it" }.orEmpty()
            "/${UUID.randomUUID()}$extension".also { sources[it] = entry }
        }
        Uri.parse("http://127.0.0.1:${server.localPort}$path")
    }

    /** Scalar lifecycle evidence; no original URL or opaque route is exposed. */
    internal fun snapshot(): Snapshot = synchronized(lifecycleLock) {
        Snapshot(closed.get(), server.isClosed, !acceptor.isAlive,
            workers.isTerminated && deadlines.isTerminated && cancellations.isTerminated,
            clients.size, activeSources.size, sources.size)
    }

    internal data class Snapshot(
        val closed: Boolean,
        val listenerClosed: Boolean,
        val acceptorTerminated: Boolean,
        val workersTerminated: Boolean,
        val activeClients: Int,
        val activeSources: Int,
        val activeRoutes: Int,
    )

    private fun serve(client: Socket) {
        var source: SourceLease? = null
        var headersSent = false
        var upstreamReadFailed = false
        var role = NativeMediaRole.RequiredMedia
        var routeEntry: Route? = null
        val cancelled = AtomicBoolean()
        val completed = AtomicBoolean()
        val requestSource = AtomicReference<SourceLease?>()
        var deadline: ScheduledFuture<*>? = null
        fun reportOptional(error: IOException) {
            val entry = routeEntry ?: return
            entry.unavailable.set(true)
            if (!closed.get() && entry.failureReported.compareAndSet(false, true)) onOptionalSubtitleError(error)
        }
        try {
            if (closed.get()) return
            run {
                val socket = client
                val input = socket.getInputStream().buffered()
                val request = readHttpLine(input)?.split(' ') ?: return
                if (request.size != 3 || request[0] !in setOf("GET", "HEAD")) {
                    respond(socket, "405 Method Not Allowed"); return
                }
                val entry = sources[request[1]] ?: run { respond(socket, "404 Not Found"); return }
                val uri = entry.uri
                routeEntry = entry
                role = entry.role
                // A failed optional fetch stays unavailable for this playback attempt.
                // Native retries must not extend the subtitle command's network wait.
                if (role == NativeMediaRole.OptionalSubtitle && entry.unavailable.get()) {
                    respond(socket, "502 Bad Gateway"); return
                }
                if (role == NativeMediaRole.OptionalSubtitle) {
                    deadline = try { deadlines.schedule({
                        if (completed.compareAndSet(false, true)) {
                            cancelled.set(true)
                            // Socket closure releases native player even if a foreign DataSource's
                            // close implementation misbehaves. Never hold lifecycleLock here.
                            runCatching { client.close() }
                            reportOptional(SocketTimeoutException("Optional subtitle request exceeded its budget"))
                            requestSource.get()?.let(::cancelSource)
                        }
                    }, optionalRequestTimeoutMs, TimeUnit.MILLISECONDS) }
                    catch (error: RejectedExecutionException) {
                        if (closed.get()) return
                        throw IOException("Subtitle deadline worker unavailable", error)
                    }
                }
                val headers = mutableMapOf<String, String>()
                var bytes = 0
                while (true) {
                    val line = readHttpLine(input) ?: return
                    bytes += line.length
                    if (bytes > 16_384) { respond(socket, "431 Request Header Fields Too Large"); return }
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) headers[line.substring(0, separator).lowercase()] = line.substring(separator + 1).trim()
                }
                val range = headers["range"]?.let(::parseNativeByteRange)
                if (headers.containsKey("range") && range == null) {
                    respond(socket, "416 Range Not Satisfiable"); return
                }
                val start = range?.first ?: 0L
                val spec = DataSpec.Builder().setUri(uri).setPosition(start)
                range?.second?.let { spec.setLength(it - start + 1) }
                if (request[0] == "HEAD") spec.setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
                val opened = factory.createDataSource()
                val lease = SourceLease(opened)
                source = lease
                requestSource.set(lease)
                val registered = synchronized(lifecycleLock) {
                    if (closed.get() || cancelled.get()) false else { activeSources += lease; true }
                }
                // A factory can return after release has already closed the old worker's
                // client. Never open a fresh authenticated upstream request in that case.
                if (!registered || closed.get() || cancelled.get()) return
                val length = opened.open(spec.build())
                if (closed.get() || cancelled.get()) return
                if (role == NativeMediaRole.OptionalSubtitle && length > MAX_SUBTITLE_BYTES) {
                    throw IOException("Optional subtitle response exceeds budget")
                }
                val response = opened.responseHeaders
                fun header(name: String): String? = response.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
                val type = header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                val resolved = opened.uri ?: uri
                val manifest = type.contains("mpegurl", true) || resolved.path.orEmpty().endsWith(".m3u8", true)
                // DASH/Smooth/HTML playlists could let the native demuxer make unauthenticated
                // secondary requests. Reject them rather than bypassing the origin guard.
                if (type.contains("dash+xml", true) || type.contains("vnd.ms-sstr", true) ||
                    type.contains("text/html", true) || resolved.path.orEmpty().endsWith(".mpd", true)) {
                    throw IOException("This manifest is not supported by the protected native transport")
                }
                val output = socket.getOutputStream().buffered()
                if (manifest && request[0] != "HEAD") {
                    val body = ByteArrayOutputStream()
                    val buffer = ByteArray(16_384)
                    while (true) {
                        val read = try { opened.read(buffer, 0, buffer.size) }
                            catch (error: IOException) { upstreamReadFailed = true; throw error }
                        if (read == C.RESULT_END_OF_INPUT) break
                        if (body.size() + read > 2 * 1024 * 1024) throw IOException("HLS manifest exceeds budget")
                        body.write(buffer, 0, read)
                    }
                    // Manifest dependencies remain required; optional external subtitle
                    // registration must never downgrade video, segments or keys.
                    val rewritten = rewriteNativeHls(body.toString("UTF-8"), resolved.toString()) {
                        route(Uri.parse(it), NativeMediaRole.RequiredMedia).toString()
                    }
                        .toByteArray(Charsets.UTF_8)
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\n" +
                        "Content-Length: ${rewritten.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    headersSent = true
                    output.write(rewritten)
                } else {
                    val remaining = length.takeIf { it >= 0 }
                    val total = header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                        ?: header("Content-Length")?.toLongOrNull()
                        ?: if (range?.second == null) remaining?.let { start + it } else null
                    if (range != null && remaining == null) {
                        respond(socket, "416 Range Not Satisfiable"); return
                    }
                    val partial = range != null && remaining != null
                    val contentType = type.takeIf { it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")) }
                        ?: "application/octet-stream"
                    val reply = buildString {
                        append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                        append("Content-Type: $contentType\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
                        if (remaining != null) append("Content-Length: $remaining\r\n")
                        if (partial) append("Content-Range: bytes $start-${start + remaining!! - 1}/${total ?: "*"}\r\n")
                        append("\r\n")
                    }
                    output.write(reply.toByteArray(Charsets.US_ASCII))
                    headersSent = true
                    if (request[0] != "HEAD") {
                        val buffer = ByteArray(64 * 1024)
                        var delivered = 0L
                        while (!closed.get() && !socket.isClosed && !cancelled.get()) {
                            val read = try { opened.read(buffer, 0, buffer.size) }
                                catch (error: IOException) { upstreamReadFailed = true; throw error }
                            if (read == C.RESULT_END_OF_INPUT) break
                            delivered += read
                            if (role == NativeMediaRole.OptionalSubtitle && delivered > MAX_SUBTITLE_BYTES) {
                                upstreamReadFailed = true
                                throw IOException("Optional subtitle response exceeds budget")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                output.flush()
            }
        } catch (error: IOException) {
            // Seeking closes a previous local connection normally. Distinguish socket writes
            // from upstream reads, so a broken upstream stream retains its original cause.
            if (!closed.get() && (!headersSent || upstreamReadFailed)) {
                if (role == NativeMediaRole.OptionalSubtitle) reportOptional(error) else onError(error)
                runCatching { respond(client, "502 Bad Gateway") }
            }
        } finally {
            completed.set(true)
            deadline?.cancel(false)
            source?.let { activeSources -= it; runCatching { it.close() } }
            clients -= client
            runCatching { client.close() }
        }
    }

    override fun close() {
        val retiring = synchronized(lifecycleLock) {
            if (!closed.compareAndSet(false, true)) return
            runCatching { server.close() }
            sources.clear()
            paths.clear()
            clients.toList() to activeSources.toList()
        }
        retiring.first.forEach { client -> runCatching { client.close() }; clients -= client }
        retiring.second.forEach(::cancelSource)
        deadlines.shutdownNow()
        workers.shutdownNow()
        cancellations.shutdown()
    }

    private fun cancelSource(source: SourceLease) {
        // Closing an arbitrary DataSource can block. The deadline dispatcher and UI
        // must stay free to revoke other native sockets; actual sources are still
        // closed again by their serving worker's finally block.
        try { cancellations.execute { runCatching { source.close() } } }
        catch (_: RejectedExecutionException) { /* Serving worker retains ownership. */ }
    }

    private fun respond(socket: Socket, status: String) {
        socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
    }

    private fun readHttpLine(input: java.io.InputStream): String? {
        val line = ByteArrayOutputStream()
        while (line.size() <= 8_192) {
            val byte = input.read()
            if (byte == -1) return null
            if (byte == 10) return line.toString("US-ASCII").removeSuffix("\r")
            line.write(byte)
        }
        throw IOException("HTTP line exceeds budget")
    }

    companion object {
        private const val MAX_SUBTITLE_BYTES = 8L * 1024 * 1024
    }
}

/** A single bounded or open-ended byte range. Multipart and suffix ranges fail closed. */
internal fun parseNativeByteRange(value: String): Pair<Long, Long?>? {
    val match = Regex("bytes=(\\d+)-(\\d*)").matchEntire(value) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].takeIf(String::isNotEmpty)?.toLongOrNull()
    if (match.groupValues[2].isNotEmpty() && end == null || end != null && (end < start || end - start == Long.MAX_VALUE)) return null
    return start to end
}

/** Rewrite both bare segment lines and quoted URI attributes (keys, maps, renditions). */
internal fun rewriteNativeHls(body: String, baseUrl: String, route: (String) -> String): String {
    val base = URI(baseUrl)
    fun resolve(value: String): String {
        val uri = base.resolve(value)
        if (uri.scheme !in setOf("https", "http")) throw IOException("Unsupported HLS URI scheme")
        return route(uri.toString())
    }
    return body.lineSequence().joinToString("\n") { raw ->
        val line = raw.trim()
        when {
            line.isEmpty() -> raw
            line.startsWith('#') -> Regex("URI=\"([^\"]+)\"").replace(raw) { "URI=\"${resolve(it.groupValues[1])}\"" }
            else -> resolve(line)
        }
    }
}
