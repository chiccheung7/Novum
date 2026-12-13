package com.novum.tv.data.remote.uhd

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class UhdSpeedTestClientTest {
    @Test fun pacedLoopbackDownloadAgreesWithIndependentServerTiming() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val elapsed = AtomicLong()
        val complete = CountDownLatch(1)
        server.createContext("/api/v1/stream/speed-test/download") { exchange ->
            val block = ByteArray(512 * 1024)
            try {
                exchange.sendResponseHeaders(200, UhdSpeedTestClient.TOTAL_BYTES)
                val start = System.nanoTime()
                repeat(64) {
                    // Pace this local HTTP body independently of the client's sampling clock.
                    Thread.sleep(30)
                    exchange.responseBody.write(block)
                    exchange.responseBody.flush()
                }
                elapsed.set(System.nanoTime() - start)
            } finally {
                exchange.close()
                complete.countDown()
            }
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val sessions = SessionHolder().apply {
                update(Session(origin, "fixture", "id", "", "", "device", ServiceKind.UhdNow))
            }
            val api = UhdNowClient(Json, sessions)
            val result = UhdSpeedTestClient(sessions, api).download(api.capture(), "local-only")
            assertTrue(complete.await(5, TimeUnit.SECONDS))
            val serverMbps = 32.0 * 1024 * 1024 * 8 / (elapsed.get() / 1e9) / 1e6
            println("32 MiB loopback server=$serverMbps Mbps client=${result.averageMbps} Mbps samples=${result.sampleCount}")
            assertEquals(UhdSpeedTestClient.TOTAL_BYTES, result.downloadedBytes)
            assertTrue(result.sampleCount > 1)
            assertEquals(serverMbps, result.averageMbps, serverMbps * 0.1)
        } finally { server.stop(0) }
    }

    @Test fun cancellationClosesAnActiveBodyAndDoesNotRestartTheTransfer() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val calls = AtomicInteger()
        val workers = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = workers
        server.createContext("/") { exchange ->
            calls.incrementAndGet()
            exchange.sendResponseHeaders(200, UhdSpeedTestClient.TOTAL_BYTES)
            try {
                exchange.responseBody.write(ByteArray(8192))
                exchange.responseBody.flush()
                arrived.countDown()
                release.await(5, TimeUnit.SECONDS)
                repeat(4095) { exchange.responseBody.write(ByteArray(8192)) }
            } catch (_: Exception) { /* Client cancellation closes the exchange. */ }
            finally { exchange.close(); stopped.countDown() }
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val sessions = SessionHolder().apply {
                update(Session(origin, "fixture-speed-token", "id", "", "", "device", ServiceKind.UhdNow))
            }
            val identity = UhdIdentity(origin, sessions.token, sessions.capture())
            val client = UhdSpeedTestClient(sessions, UhdNowClient(Json, sessions))
            val job = launch(Dispatchers.IO) { client.download(identity, "fixture-session") }
            assertTrue("The download should have reached the body", arrived.await(3, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            release.countDown()
            assertTrue("Cancellation should close the real HTTP response", stopped.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test fun staleLoginDoesNotOpenANetworkRequest() = runBlocking {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-token", "id", "", "", "device", ServiceKind.UhdNow))
        }
        val identity = UhdIdentity("https://must-not-resolve.invalid", sessions.token, sessions.capture())
        sessions.update(null)
        val client = UhdSpeedTestClient(sessions, UhdNowClient(Json, sessions))
        val error = runCatching { client.download(identity, "fixture") }.exceptionOrNull()
        assertTrue(error is UhdHttpException)
        assertEquals(401, (error as UhdHttpException).status)
    }

    @Test fun invalidSizeIsRejectedBeforeOpeningAnyNetworkRequest() = runBlocking {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-token", "id", "", "", "device", ServiceKind.UhdNow))
        }
        val calls = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            error("An invalid size must not reach HTTP")
        }.build()
        val client = UhdSpeedTestClient(sessions, http)
        val identity = UhdIdentity("https://access.example", sessions.token, sessions.capture())
        for (sizeMiB in listOf(-1, 0, 31, 33, 65, 101, Int.MAX_VALUE)) {
            val error = runCatching { client.download(identity, "fixture", sizeMiB) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
        assertEquals(0, calls.get())
    }

    @Test fun serviceUnavailableWithImmediateRetryDoesNotReplayABillableGet() = runBlocking {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls.incrementAndGet()
            exchange.responseHeaders.add("Retry-After", "0")
            exchange.sendResponseHeaders(503, -1)
            exchange.close()
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val sessions = SessionHolder().apply {
                update(Session(origin, "fixture", "id", "", "", "device", ServiceKind.UhdNow))
            }
            val api = UhdNowClient(Json, sessions)
            val client = UhdSpeedTestClient(sessions, api)
            val error = runCatching { client.download(api.capture(), "private-session-id") }.exceptionOrNull()
            assertEquals(503, (error as UhdHttpException).status)
            assertEquals(1, calls.get())
        } finally { server.stop(0) }
    }

    @Test fun partialBlocksArePublishedWhenTheirSampleWindowEnds() = runBlocking {
        val samples = mutableListOf<UhdSpeedSample>()
        val result = timedDownload(samples) { if (it <= 2) 250_000_000L else 1_000_000L }
        assertEquals(8192L, samples.first().downloadedBytes)
        assertEquals(250L, samples.first().elapsedMs)
        assertEquals(0.262144, samples.first().instantMbps, 0.000001)
        assertEquals(16384L, samples[1].downloadedBytes)
        assertEquals(500L, samples[1].elapsedMs)
        assertEquals(4594L, result.elapsedMs)
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, result.downloadedBytes)
    }

    @Test fun trailingIdentityHeaderCannotMaskAnEarlierCompressionHeader() = runBlocking {
        val samples = mutableListOf<UhdSpeedSample>()
        val failure = runCatching {
            timedDownload(samples, encodings = listOf("gzip", "identity")) { 1_000_000L }
        }.exceptionOrNull() as UhdSpeedTransferException
        assertEquals(UhdSpeedTransferException.Reason.Compressed, failure.reason)
        assertTrue(samples.isEmpty())
    }

    @Test fun delayedFirstBlockCountsButDelayedEofAndSubWindowBurstCannotSkewReadings() = runBlocking {
        val samples = mutableListOf<UhdSpeedSample>()
        val result = timedDownload(samples, eofDelayNanos = 15_000_000_000L) { read ->
            // 32 MiB from 4096 reads. The final 64 KiB is already buffered after a full sample.
            when (read) {
                1 -> 1_000_000_000L
                4088 -> 1_000_000_000L
                else -> 0L
            }
        }
        assertEquals(2_000L, result.elapsedMs)
        assertEquals(134.217728, result.averageMbps, 0.000001)
        // The first sample contains only the first 8 KiB, which took a full second to arrive.
        assertEquals((UhdSpeedTestClient.TOTAL_BYTES - 8192) * 8 / 1_000_000.0, result.peakMbps, 0.000001)
        assertEquals(result.peakMbps, samples.last().instantMbps, 0.000001)
        assertEquals(result.downloadedBytes, samples.last().downloadedBytes)
        assertEquals(samples.size, result.sampleCount)
    }

    @Test fun subWindowTransferHasOneSampleAtTheTrueByteRate() = runBlocking {
        val samples = mutableListOf<UhdSpeedSample>()
        val result = timedDownload(samples) { 50_000L }
        assertEquals(1, result.sampleCount)
        assertEquals(1310.72, result.averageMbps, 0.000001)
        assertEquals(result.averageMbps, result.peakMbps, 0.000001)
        assertEquals(result.averageMbps, samples.single().instantMbps, 0.000001)
    }

    @Test fun samplesExposeWindowSpeedAndPeakSeparatelyFromTheFinalAverage() = runBlocking {
        val samples = mutableListOf<UhdSpeedSample>()
        val result = timedDownload(samples) { if (it < 2048) 250_000_000L else 500_000_000L }
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, result.downloadedBytes)
        assertTrue(samples.size > 2)
        assertTrue(samples.first().instantMbps > samples.last().instantMbps)
        assertTrue(samples.last().instantMbps < result.averageMbps)
        assertTrue(result.averageMbps < result.peakMbps)
        assertEquals(result.peakMbps, samples.maxOf { it.instantMbps }, 0.000001)
        assertEquals(result.peakMbps, samples.last().peakMbps, 0.000001)
        assertEquals(result.averageMbps, samples.last().averageMbps, 0.000001)
    }

    private suspend fun timedDownload(
        samples: MutableList<UhdSpeedSample>,
        eofDelayNanos: Long = 0,
        encodings: List<String> = emptyList(),
        readDelayNanos: (Int) -> Long,
    ): UhdSpeedMeasurement {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-token", "id", "", "", "device", ServiceKind.UhdNow))
        }
        val reads = AtomicInteger()
        val clock = AtomicLong()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = object : ResponseBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = UhdSpeedTestClient.TOTAL_BYTES
                private val buffered = object : Source {
                    private var remaining = UhdSpeedTestClient.TOTAL_BYTES
                    private val bytes = ByteArray(8192)
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (remaining == 0L) {
                            clock.addAndGet(eofDelayNanos)
                            return -1
                        }
                        val count = minOf(remaining, byteCount, bytes.size.toLong()).toInt()
                        sink.write(bytes, 0, count)
                        remaining -= count
                        clock.addAndGet(readDelayNanos(reads.incrementAndGet()))
                        return count.toLong()
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
                override fun source() = buffered
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .apply { encodings.forEach { addHeader("Content-Encoding", it) } }
                .code(200).message("fixture").body(body).build()
        }.build()
        val client = UhdSpeedTestClient(sessions, http) { clock.get() }
        val identity = UhdIdentity("https://access.example", sessions.token, sessions.capture())
        return client.download(identity, "fixture") { samples += it }
    }
}
