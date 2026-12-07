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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
}
