package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeMediaProxyTest {
    @Test fun rangeParserRejectsMultipartSuffixOverflowAndReverseRanges() {
        assertEquals(10L to 20L, parseNativeByteRange("bytes=10-20"))
        assertEquals(9L to null, parseNativeByteRange("bytes=9-"))
        for (bad in listOf("bytes=-10", "bytes=10-3", "bytes=0-1,5-7", "bytes=9223372036854775808-", "garbage")) {
            assertNull(bad, parseNativeByteRange(bad))
        }
    }

    @Test fun hlsRewritesRenditionsKeysMapsAndSegmentsThroughTheSameTransport() {
        val inputs = mutableListOf<String>()
        val source = """#EXTM3U
            |#EXT-X-KEY:METHOD=AES-128,URI="keys/key.bin"
            |#EXT-X-MAP:URI="/media/init.mp4"
            |#EXT-X-MEDIA:TYPE=SUBTITLES,URI="subs/index.m3u8",GROUP-ID="subs"
            |#EXTINF:6,
            |seg.ts?api_key=secret
        """.trimMargin()
        val output = rewriteNativeHls(source, "https://emby.invalid/live/master.m3u8") {
            inputs += it; "http://127.0.0.1:1/${inputs.size}"
        }
        assertEquals(listOf("https://emby.invalid/live/keys/key.bin", "https://emby.invalid/media/init.mp4",
            "https://emby.invalid/live/subs/index.m3u8", "https://emby.invalid/live/seg.ts?api_key=secret"), inputs)
        assertFalse(output.contains("api_key"))
        assertTrue(output.contains("URI=\"http://127.0.0.1:1/1\""))
        assertTrue(output.contains("http://127.0.0.1:1/4"))
        assertThrows(java.io.IOException::class.java) { rewriteNativeHls("file:///sdcard/token", "https://emby.invalid/a") { it } }
    }

    @Test fun nativeHttpRangeReturnsOriginalBytesAndNeverExposesUpstreamCredentials() {
        val requests = CopyOnWriteArrayList<DataSpec>()
        val bytes = "0123456789".toByteArray()
        val failures = CopyOnWriteArrayList<Exception>()
        NativeMediaProxy({ MemorySource(bytes, requests) }, onError = failures::add).use { proxy ->
            val local = proxy.route(Uri.parse("https://emby.invalid/video.mkv?api_key=secret")).toString()
            assertFalse(local.contains("secret"))
            val connection = URL(local).openConnection() as HttpURLConnection
            connection.setRequestProperty("Range", "bytes=3-6")
            try {
                assertEquals(206, connection.responseCode)
                assertEquals("bytes 3-6/10", connection.getHeaderField("Content-Range"))
                assertEquals("3456", connection.inputStream.bufferedReader().readText())
            } finally { connection.disconnect() }
            assertEquals(3, requests.single().position)
            assertEquals(4, requests.single().length)
            assertTrue(failures.isEmpty())
        }
    }

    @Test fun closeRevokesRoutesAndTerminatesTheActualListenerAndWorkers() {
        val opens = AtomicInteger()
        val proxy = NativeMediaProxy({
            opens.incrementAndGet()
            MemorySource("0123456789".toByteArray(), CopyOnWriteArrayList())
        }) { fail("A closed transport cannot report a late upstream error") }
        val uri = Uri.parse("https://emby.invalid/movie.mp4?api_key=secret")
        val local = proxy.route(uri).toString()
        proxy.close()
        proxy.close()
        awaitRetired(proxy)
        assertThrows(IOException::class.java) { proxy.route(uri) }
        val connection = URL(local).openConnection() as HttpURLConnection
        connection.connectTimeout = 1_000
        connection.readTimeout = 1_000
        try {
            val status = runCatching { connection.responseCode }.getOrNull()
            assertFalse("An old opaque route must not return protected media", status != null && status in 200..399)
        } finally { connection.disconnect() }
        assertEquals(0, opens.get())
    }

    @Test fun aSourceFactoryReturningAfterCloseCannotOpenANewUpstreamRequest() {
        val enteredFactory = CountDownLatch(1)
        val finishFactory = CountDownLatch(1)
        val opens = AtomicInteger()
        val sourceClosed = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<IOException>()
        val delegate = MemorySource("0123456789".toByteArray(), CopyOnWriteArrayList())
        val proxy = NativeMediaProxy({
            enteredFactory.countDown()
            awaitUninterruptibly(finishFactory)
            object : DataSource by delegate {
                override fun open(dataSpec: DataSpec): Long {
                    opens.incrementAndGet()
                    return delegate.open(dataSpec)
                }
                override fun close() {
                    delegate.close()
                    sourceClosed.countDown()
                }
            }
        }, onError = errors::add)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val uri = proxy.route(Uri.parse("https://emby.invalid/movie.mp4"))
            val request = worker.submit { requestUntilClosed(uri) }
            assertTrue("The request must reach DataSource construction", enteredFactory.await(2, TimeUnit.SECONDS))
            proxy.close()
            finishFactory.countDown()
            assertTrue("A late-created source must still be closed", sourceClosed.await(2, TimeUnit.SECONDS))
            request.get(2, TimeUnit.SECONDS)
            awaitRetired(proxy)
            assertEquals("Release must not start an upstream request from a retired factory", 0, opens.get())
            assertTrue("Retirement must suppress stale network errors", errors.isEmpty())
        } finally {
            finishFactory.countDown()
            proxy.close()
            worker.shutdownNow()
        }
    }

    @Test fun closeCancelsAnActiveReadAndRetiresItsClientAndSource() {
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val closed = AtomicBoolean()
        val errors = CopyOnWriteArrayList<IOException>()
        val delegate = MemorySource("0123456789".toByteArray(), CopyOnWriteArrayList())
        val proxy = NativeMediaProxy({
            object : DataSource by delegate {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reading.countDown()
                    awaitUninterruptibly(cancelled)
                    throw IOException("Read cancelled by release")
                }
                override fun close() {
                    if (closed.compareAndSet(false, true)) cancelled.countDown()
                    delegate.close()
                }
            }
        }, onError = errors::add)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val uri = proxy.route(Uri.parse("https://emby.invalid/movie.mp4"))
            val request = worker.submit { requestUntilClosed(uri) }
            assertTrue("A real HTTP client must reach the blocked upstream read", reading.await(2, TimeUnit.SECONDS))
            proxy.close()
            request.get(2, TimeUnit.SECONDS)
            awaitRetired(proxy)
            assertTrue(closed.get())
            assertTrue("Cancelled reads must not surface as playback failures", errors.isEmpty())
        } finally {
            proxy.close()
            cancelled.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun explicitSubtitleRoleDoesNotDowngradeTheSameUriWhenItIsRequiredMedia() {
        val optional = CopyOnWriteArrayList<IOException>()
        val required = CopyOnWriteArrayList<IOException>()
        val notified = CountDownLatch(2)
        val responder = Executors.newSingleThreadExecutor()
        ServerSocket(0).use { server ->
            server.soTimeout = 3_000
            val replies = responder.submit {
                repeat(2) {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        socket.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                }
            }
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
            try {
                NativeMediaProxy(CancelableOkHttpDataSourceFactory(client),
                    onOptionalSubtitleError = { optional += it; notified.countDown() },
                    onError = { required += it; notified.countDown() }).use { proxy ->
                    // No subtitle suffix: the role comes from MediaItem metadata, never the URL.
                    val uri = Uri.parse("http://127.0.0.1:${server.localPort}/resource?token=private")
                    val subtitle = proxy.route(uri, NativeMediaRole.OptionalSubtitle)
                    val video = proxy.route(uri, NativeMediaRole.RequiredMedia)
                    assertNotEquals(subtitle, video)
                    assertEquals(502, status(subtitle))
                    assertEquals(502, status(subtitle)) // The failed route cannot restart a native retry loop.
                    assertEquals(502, status(video))
                    assertTrue(notified.await(2, TimeUnit.SECONDS))
                    assertEquals(1, optional.size)
                    assertEquals(1, required.size)
                    assertEquals(404, (optional.single() as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException).responseCode)
                }
                replies.get(3, TimeUnit.SECONDS)
            } finally {
                client.dispatcher.executorService.shutdownNow()
                client.connectionPool.evictAll()
                responder.shutdownNow()
            }
        }
    }

    @Test fun stalledOptionalSubtitleClosesItsLoopbackAndCancelsUpstreamBeforeNativeRetirement() {
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<IOException>()
        val optional = CopyOnWriteArrayList<IOException>()
        val delegate = MemorySource("fixture".toByteArray(), CopyOnWriteArrayList())
        val source = object : DataSource by delegate {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reading.countDown()
                awaitUninterruptibly(cancelled)
                throw IOException("Cancelled subtitle")
            }
            override fun close() { cancelled.countDown() }
        }
        val worker = Executors.newSingleThreadExecutor()
        val proxy = NativeMediaProxy({ source }, optionalRequestTimeoutMs = 150,
            onOptionalSubtitleError = optional::add, onError = failures::add)
        try {
            val uri = proxy.route(Uri.parse("https://emby.invalid/download"), NativeMediaRole.OptionalSubtitle)
            val request = worker.submit { requestUntilClosed(uri) }
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            request.get(2, TimeUnit.SECONDS)
            assertTrue("The upstream DataSource must be cancelled as well as the native socket", cancelled.await(1, TimeUnit.SECONDS))
            assertTrue(failures.isEmpty())
            assertEquals(1, optional.size)
            assertTrue(optional.single() is SocketTimeoutException)
        } finally { proxy.close(); cancelled.countDown(); worker.shutdownNow() }
        awaitRetired(proxy)
    }

    @Test fun closeDuringAnOptionalOpenSuppressesLateErrorsAndCancelsTheSource() {
        val opened = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<IOException>()
        val optional = CopyOnWriteArrayList<IOException>()
        val delegate = MemorySource(byteArrayOf(), CopyOnWriteArrayList())
        val worker = Executors.newSingleThreadExecutor()
        val proxy = NativeMediaProxy({ object : DataSource by delegate {
            override fun open(dataSpec: DataSpec): Long {
                opened.countDown()
                awaitUninterruptibly(cancelled)
                throw IOException("Cancelled open")
            }
            override fun close() { cancelled.countDown() }
        } }, onOptionalSubtitleError = optional::add, onError = failures::add)
        try {
            val uri = proxy.route(Uri.parse("https://emby.invalid/resource"), NativeMediaRole.OptionalSubtitle)
            val request = worker.submit { requestUntilClosed(uri) }
            assertTrue(opened.await(2, TimeUnit.SECONDS))
            proxy.close()
            request.get(2, TimeUnit.SECONDS)
            awaitRetired(proxy)
            assertTrue(optional.isEmpty())
            assertTrue(failures.isEmpty())
        } finally { proxy.close(); cancelled.countDown(); worker.shutdownNow() }
    }

    @Test fun anOversizedOptionalResponseFailsOnlyThatSubtitle() {
        val delegate = MemorySource(byteArrayOf(), CopyOnWriteArrayList())
        val optional = CopyOnWriteArrayList<IOException>()
        NativeMediaProxy({ object : DataSource by delegate {
            override fun open(dataSpec: DataSpec) = 8L * 1024 * 1024 + 1
        } }, onOptionalSubtitleError = optional::add, onError = { fail("Optional response became a video error") }).use { proxy ->
            assertEquals(502, status(proxy.route(Uri.parse("https://emby.invalid/resource"), NativeMediaRole.OptionalSubtitle)))
        }
        assertEquals(1, optional.size)
    }

    @Test fun blockedSourceCloseCannotBlockOtherSubtitleDeadlinesAndEachSourceClosesOnce() {
        val reading = CountDownLatch(3)
        val finishClose = CountDownLatch(1)
        val closeCounts = CopyOnWriteArrayList<AtomicInteger>()
        val required = CopyOnWriteArrayList<IOException>()
        val clientWorkers = Executors.newFixedThreadPool(3)
        val proxy = NativeMediaProxy({
            val endRead = CountDownLatch(1)
            val closes = AtomicInteger().also(closeCounts::add)
            val delegate = MemorySource("fixture".toByteArray(), CopyOnWriteArrayList())
            object : DataSource by delegate {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reading.countDown()
                    awaitUninterruptibly(endRead)
                    throw IOException("cancelled")
                }
                override fun close() {
                    closes.incrementAndGet()
                    endRead.countDown()
                    awaitUninterruptibly(finishClose)
                }
            }
        }, optionalRequestTimeoutMs = 300, onError = required::add)
        try {
            val requests = (1..3).map { index ->
                val uri = proxy.route(Uri.parse("https://emby.invalid/resource/$index"), NativeMediaRole.OptionalSubtitle)
                clientWorkers.submit { requestUntilClosed(uri) }
            }
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            // Both cancellation threads can be stuck in close; the third native
            // socket must still be revoked by the independent deadline dispatcher.
            requests.forEach { it.get(2, TimeUnit.SECONDS) }
            assertTrue(required.isEmpty())
        } finally { proxy.close(); finishClose.countDown(); clientWorkers.shutdownNow() }
        awaitRetired(proxy)
        assertEquals(3, closeCounts.size)
        assertTrue("Deadline, serving finally and release share exactly one close owner", closeCounts.all { it.get() == 1 })
    }

    @Test fun hlsSegmentsAndKeysRemainRequiredEvenWhenTheOuterRouteIsOptional() {
        val uri = Uri.parse("https://emby.invalid/master.m3u8")
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5,\nseg.ts\n".toByteArray()
        val required = CopyOnWriteArrayList<IOException>()
        val optional = CopyOnWriteArrayList<IOException>()
        NativeMediaProxy({
            val delegate = MemorySource(playlist, CopyOnWriteArrayList())
            object : DataSource by delegate {
                override fun open(dataSpec: DataSpec): Long {
                    if (dataSpec.uri != uri) throw IOException("Required dependency unavailable")
                    return delegate.open(dataSpec)
                }
                override fun getResponseHeaders() = mapOf("Content-Type" to listOf("application/vnd.apple.mpegurl"))
            }
        }, onOptionalSubtitleError = optional::add, onError = required::add).use { proxy ->
            val local = proxy.route(uri, NativeMediaRole.OptionalSubtitle)
            val rewritten = URL(local.toString()).readText()
            val dependencies = Regex("http://127\\.0\\.0\\.1:[0-9]+/[^\\s\"]+").findAll(rewritten).map { Uri.parse(it.value) }.toList()
            assertEquals(2, dependencies.size)
            dependencies.forEach { assertEquals(502, status(it)) }
            assertEquals(2, required.size)
            assertTrue(optional.isEmpty())
        }
    }

    @Test fun optionalDeadlineIncludesIncompleteHeadersAfterTheKnownRoute() {
        val opens = AtomicInteger()
        val optional = CountDownLatch(1)
        NativeMediaProxy({ opens.incrementAndGet(); MemorySource(byteArrayOf(), CopyOnWriteArrayList()) },
            optionalRequestTimeoutMs = 100, onOptionalSubtitleError = { optional.countDown() },
            onError = { fail("Optional headers became a required error") }).use { proxy ->
            val uri = proxy.route(Uri.parse("https://emby.invalid/resource"), NativeMediaRole.OptionalSubtitle)
            Socket("127.0.0.1", uri.port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("GET ${URI(uri.toString()).rawPath} HTTP/1.1\r\nHost: incomplete".toByteArray())
                assertEquals(-1, socket.getInputStream().read())
                assertTrue(optional.await(1, TimeUnit.SECONDS))
                assertEquals(0, opens.get())
            }
        }
    }

    private fun status(uri: Uri): Int {
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        connection.connectTimeout = 1_000
        connection.readTimeout = 2_000
        return try { connection.responseCode } finally { connection.disconnect() }
    }

    private fun requestUntilClosed(uri: Uri) {
        try {
            Socket().use { socket ->
                socket.soTimeout = 2_000
                socket.connect(InetSocketAddress("127.0.0.1", uri.port), 1_000)
                socket.getOutputStream().write(("GET ${URI(uri.toString()).rawPath} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                while (socket.getInputStream().read() != -1) Unit
            }
        } catch (_: IOException) {
            // Release closes both the listening socket and every connected native client.
        }
    }

    private fun awaitRetired(proxy: NativeMediaProxy) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var state = proxy.snapshot()
        while ((!state.acceptorTerminated || !state.workersTerminated) && System.nanoTime() < deadline) {
            Thread.sleep(5)
            state = proxy.snapshot()
        }
        assertTrue(state.toString(), state.closed && state.listenerClosed && state.acceptorTerminated && state.workersTerminated)
        assertEquals(0, state.activeClients)
        assertEquals(0, state.activeSources)
        assertEquals(0, state.activeRoutes)
    }

    private fun awaitUninterruptibly(latch: CountDownLatch) {
        var interrupted = false
        try {
            while (true) {
                try { latch.await(); return } catch (_: InterruptedException) { interrupted = true }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt() }
    }

    private class MemorySource(private val bytes: ByteArray, private val requests: MutableList<DataSpec>) : BaseDataSource(false) {
        private var offset = 0
        private var end = 0
        private var uri: Uri? = null
        override fun open(dataSpec: DataSpec): Long {
            requests += dataSpec
            uri = dataSpec.uri
            offset = dataSpec.position.toInt()
            end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size else (offset + dataSpec.length.toInt()).coerceAtMost(bytes.size)
            return (end - offset).toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (this.offset == end) return C.RESULT_END_OF_INPUT
            val count = length.coerceAtMost(end - this.offset)
            bytes.copyInto(buffer, offset, this.offset, this.offset + count)
            this.offset += count
            return count
        }
        override fun getUri() = uri
        override fun getResponseHeaders() = mapOf("Content-Range" to listOf("bytes 3-6/10"), "Content-Type" to listOf("video/mp4"))
        override fun close() = Unit
    }
}
