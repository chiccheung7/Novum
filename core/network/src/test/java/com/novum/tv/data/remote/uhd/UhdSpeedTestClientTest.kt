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
            val client = UhdSpeedTestClient(sessions)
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
        val error = runCatching { UhdSpeedTestClient(sessions).download(identity, "fixture") }.exceptionOrNull()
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

    @Test fun samplesExposeWindowSpeedAndPeakSeparatelyFromTheFinalAverage() = runBlocking {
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
                        if (remaining == 0L) return -1
                        val count = minOf(remaining, byteCount, bytes.size.toLong()).toInt()
                        sink.write(bytes, 0, count)
                        remaining -= count
                        clock.addAndGet(if (reads.incrementAndGet() < 2048) 250_000_000L else 500_000_000L)
                        return count.toLong()
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
                override fun source() = buffered
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body).build()
        }.build()
        val client = UhdSpeedTestClient(sessions, http) { clock.get() }
        val identity = UhdIdentity("https://access.example", sessions.token, sessions.capture())
        val samples = mutableListOf<UhdSpeedSample>()
        val result = client.download(identity, "fixture") { samples += it }
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, result.downloadedBytes)
        assertTrue(samples.size > 2)
        assertTrue(samples.first().instantMbps > samples.last().instantMbps)
        assertTrue(samples.last().instantMbps < result.averageMbps)
        assertTrue(result.averageMbps < result.peakMbps)
        assertEquals(result.peakMbps, samples.maxOf { it.instantMbps }, 0.000001)
        assertEquals(result.peakMbps, samples.last().peakMbps, 0.000001)
        assertEquals(result.averageMbps, samples.last().averageMbps, 0.000001)
    }
}
