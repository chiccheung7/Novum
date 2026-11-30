package com.novum.tv.data.line

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MediaRangeProbeTest {
    @Test
    fun realVideoProbeIsByteBoundedAndReturnsOnlyOriginAndExplicitRateUnits() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val result = MediaRangeProbe(holder).probe(plan(holder, server.url + "/movie?secret=signed"),
                startByte = 128L, maxBytes = 256L)
            assertEquals(MediaRangeProbeOutcome.Success, result.outcome)
            assertEquals(256L, result.bytesRead)
            assertTrue(result.sampleComplete)
            assertNotNull(result.timeToFirstByteMs)
            assertTrue(requireNotNull(result.averageBitsPerSecond) > 0L)
            assertNull("A sub-second sample has no full window minimum", result.minimumWindowBitsPerSecond)
            assertEquals(server.url, result.finalOrigin)
            assertEquals("bytes=128-383", server.requests.single().range)
            assertEquals("identity", server.requests.single().encoding)
            assertEquals("fixture-token", server.requests.single().token)
        }
    }

    @Test
    fun ignoredMalformedOrCompressedRangesAreRejectedBeforeReadingAnyBody() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val probe = MediaRangeProbe(holder)
            server.status = 200
            assertEquals(MediaRangeProbeOutcome.InvalidRange, probe.probe(plan(holder, server.url), maxBytes = 64).outcome)
            server.status = 206
            listOf("bytes 1-64/1024", "bytes 0-99/1024", "bytes */1024", "bytes 0-63/*").forEach { invalid ->
                server.contentRange = invalid
                val result = probe.probe(plan(holder, server.url), maxBytes = 64)
                assertEquals(MediaRangeProbeOutcome.InvalidRange, result.outcome)
                assertEquals(0L, result.bytesRead)
                assertNull(result.averageBitsPerSecond)
            }
            server.contentRange = null
            server.encoding = "gzip"
            val compressed = probe.probe(plan(holder, server.url), maxBytes = 64)
            assertEquals(MediaRangeProbeOutcome.InvalidRange, compressed.outcome)
            assertEquals(0L, compressed.bytesRead)
        }
    }

    @Test
    fun redirectPreservesRangeAndDoesNotCarryAccountTokenToAnotherOrigin() = runBlocking {
        RangeServer().use { destination ->
            RangeServer().use { source ->
                source.redirect = destination.url + "/video?signature=a%2Fb"
                val holder = holder(source.url)
                holder.setPinnedLineCleartextPermission(destination.url, holder.playbackPrefsNamespace(), true)
                val result = MediaRangeProbe(holder).probe(plan(holder, source.url + "/parent"), maxBytes = 64)
                assertEquals(MediaRangeProbeOutcome.Success, result.outcome)
                assertEquals(destination.url, result.finalOrigin)
                assertEquals("fixture-token", source.requests.single().token)
                assertNull(destination.requests.single().token)
                assertEquals("bytes=0-63", destination.requests.single().range)
            }
        }
    }

    @Test
    fun oldAccountPlansAndUnapprovedHttpNeverStartRequests() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val old = plan(holder, server.url)
            holder.update(Session(server.url, "another-token", "another-account", "Fixture", "", "device"))
            assertEquals(MediaRangeProbeOutcome.Unauthorized, MediaRangeProbe(holder).probe(old).outcome)
            holder.update(Session("https://secure.example", "fixture-token", "fixture-user", "Fixture", "", "device"))
            assertEquals(MediaRangeProbeOutcome.Unauthorized, MediaRangeProbe(holder).probe(plan(holder, server.url)).outcome)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun manifestAndTranscodeCannotMasqueradeAsVideoThroughput() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val probe = MediaRangeProbe(holder)
            assertEquals(MediaRangeProbeOutcome.Unsupported, probe.probe(plan(holder, server.url + "/master.m3u8")).outcome)
            assertEquals(MediaRangeProbeOutcome.Unsupported,
                probe.probe(plan(holder, server.url + "/video").copy(method = PlayMethod.Transcode)).outcome)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun authenticationFailuresAreReportedAsUnauthorizedWithoutThroughput() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val probe = MediaRangeProbe(holder)
            listOf(401, 403).forEach { status ->
                server.status = status

                val result = probe.probe(plan(holder, server.url), maxBytes = 64)

                assertEquals(MediaRangeProbeOutcome.Unauthorized, result.outcome)
                assertEquals(status, result.httpStatus)
                assertEquals(0L, result.bytesRead)
                assertFalse(result.sampleComplete)
                assertNull(result.averageBitsPerSecond)
                assertNull(result.sustainedBitsPerSecond)
            }
        }
    }

    @Test
    fun wallClockTimeoutAndCoroutineCancellationStopStalledReads() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            server.stallAfterFirstByte = true
            val probe = MediaRangeProbe(holder)
            try {
                val timedOut = withTimeout(3_000) { probe.probe(plan(holder, server.url), maxBytes = 64, timeoutMs = 500) }
                assertEquals(MediaRangeProbeOutcome.Timeout, timedOut.outcome)
                assertTrue(timedOut.bytesRead > 0)
                assertTrue(requireNotNull(timedOut.averageBitsPerSecond) > 0)
                assertFalse(timedOut.sampleComplete)
            } finally { server.release.countDown() }
        }
        RangeServer().use { server ->
            val holder = holder(server.url)
            server.stallAfterFirstByte = true
            val task = async { MediaRangeProbe(holder).probe(plan(holder, server.url), maxBytes = 64) }
            try {
                assertTrue(withContext(Dispatchers.IO) { server.entered.await(3, TimeUnit.SECONDS) })
                withTimeout(1_000) { task.cancelAndJoin() }
                assertTrue(task.isCancelled)
            } finally { server.release.countDown() }
        }
    }

    @Test
    fun onlyOneProbeRunsAndAChangedAccountCannotPublishItsSample() = runBlocking {
        RangeServer().use { server ->
            val holder = holder(server.url)
            val probe = MediaRangeProbe(holder)
            val currentPlan = plan(holder, server.url)
            server.stallAfterFirstByte = true
            val task = async { probe.probe(currentPlan, maxBytes = 64) }
            try {
                assertTrue(withContext(Dispatchers.IO) { server.entered.await(3, TimeUnit.SECONDS) })
                assertEquals(MediaRangeProbeOutcome.Busy, probe.probe(currentPlan, maxBytes = 64).outcome)
                holder.update(Session(server.url, "new-token", "new-user", "Fixture", "", "device"))
                server.release.countDown()
                val result = withTimeout(2_000) { task.await() }
                assertEquals(MediaRangeProbeOutcome.SessionChanged, result.outcome)
                assertNull(result.averageBitsPerSecond)
                assertFalse(result.sampleComplete)
                assertEquals(1, server.requests.size)
                assertEquals("fixture-token", server.requests.single().token)
            } finally { server.release.countDown(); task.cancelAndJoin() }
        }
    }

    private fun holder(url: String) = SessionHolder().apply {
        update(Session(url, "fixture-token", "fixture-user", "Fixture", "", "device"))
    }

    private fun plan(holder: SessionHolder, url: String) = PlaybackPlan(url, PlayMethod.DirectPlay,
        emptyList(), emptyList(), emptyList(), null, 0L, accountNamespace = holder.playbackPrefsNamespace())
}

private class RangeServer : AutoCloseable {
    data class Seen(val range: String?, val encoding: String?, val token: String?)
    val requests = CopyOnWriteArrayList<Seen>()
    var status = 206
    var contentRange: String? = null
    var encoding: String? = null
    var redirect: String? = null
    var stallAfterFirstByte = false
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange -> respond(exchange) }
        start()
    }
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    private fun respond(exchange: HttpExchange) {
        try {
            val range = exchange.requestHeaders.getFirst("Range")
            requests += Seen(range, exchange.requestHeaders.getFirst("Accept-Encoding"), exchange.requestHeaders.getFirst("X-Emby-Token"))
            if (redirect != null) {
                exchange.responseHeaders.add("Location", redirect)
                exchange.sendResponseHeaders(302, -1)
                return
            }
            val bounds = requireNotNull(range).removePrefix("bytes=").split('-').map(String::toLong)
            val length = (bounds[1] - bounds[0] + 1).toInt()
            exchange.responseHeaders.add("Content-Range", contentRange ?: "bytes ${bounds[0]}-${bounds[1]}/100000000")
            exchange.responseHeaders.add("Content-Type", "video/x-matroska")
            encoding?.let { exchange.responseHeaders.add("Content-Encoding", it) }
            exchange.sendResponseHeaders(status, length.toLong())
            if (stallAfterFirstByte) {
                exchange.responseBody.write(1)
                exchange.responseBody.flush()
                entered.countDown()
                release.await(4, TimeUnit.SECONDS)
                exchange.responseBody.write(ByteArray(length - 1))
            } else exchange.responseBody.write(ByteArray(length))
        } catch (_: java.io.IOException) {
            // The bounded probe deliberately closes rejected/expired/cancelled responses early.
        } finally { exchange.close() }
    }

    override fun close() { release.countDown(); server.stop(0) }
}
