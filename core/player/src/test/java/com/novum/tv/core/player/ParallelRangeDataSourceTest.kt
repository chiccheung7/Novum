package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.novum.tv.data.remote.emby.PlanMediaUrlReuse
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.emby.addEmbySessionAuthentication
import com.novum.tv.data.remote.emby.addPlanMediaUrlReuse
import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real HTTP responses exercise the delegate's Range, redirect, EOF and cancellation behavior. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ParallelRangeDataSourceTest {
    @Test fun rangeRefillsAndSequentialRecoveryKeepTheHeadersCapturedAtOpen() {
        for (recoverSequentially in listOf(false, true)) {
            val bytes = fixtureBytes(5 * CHUNK + 37)
            RangeServer(bytes).use { server ->
                val failed = AtomicInteger()
                if (recoverSequentially) server.respond = { request ->
                    val reply = server.fileReply(request)
                    if (request.start == PROBE.toLong() && failed.getAndIncrement() == 0) {
                        reply.copy(body = reply.body.copyOf(17), declaredLength = reply.body.size.toLong())
                    } else reply
                }
                val factory = factory(server).apply {
                    setDefaultRequestProperties(mapOf("X-Fixture-Default" to "original", "X-Fixture-Choice" to "factory"))
                }
                val source = factory.createDataSource().apply {
                    setRequestProperty("x-fixture-choice", "instance")
                    setRequestProperty("X-Fixture-Instance", "original")
                }
                val request = spec(server).buildUpon()
                    .setHttpRequestHeaders(mapOf("X-FIXTURE-CHOICE" to "spec")).build()
                try {
                    source.open(request)
                    factory.setDefaultRequestProperties(mapOf("X-Fixture-Default" to "next", "X-Fixture-New" to "next"))
                    source.setRequestProperty("X-Fixture-Instance", "next")
                    source.setRequestProperty("X-Fixture-New-Instance", "next")
                    assertArrayEquals(bytes, readAll(source))
                    assertTrue(server.requests.all {
                        it.headers["x-fixture-default"] == "original" &&
                            it.headers["x-fixture-instance"] == "original" &&
                            it.headers["x-fixture-choice"] == "spec" &&
                            it.headers["x-fixture-new"] == null && it.headers["x-fixture-new-instance"] == null
                    })
                } finally { source.close() }
                server.requests.clear()
                try {
                    source.open(request)
                    assertArrayEquals(bytes, readAll(source))
                    assertTrue(server.requests.all {
                        it.headers["x-fixture-default"] == "next" &&
                            it.headers["x-fixture-instance"] == "next" &&
                            it.headers["x-fixture-choice"] == "spec" &&
                            it.headers["x-fixture-new"] == "next" && it.headers["x-fixture-new-instance"] == "next"
                    })
                } finally { source.close() }
            }
        }
    }

    @Test fun smallValidatedFirstRangeServesStartupAndSeekBeforeLaterBodiesFinish() {
        val bytes = fixtureBytes(4 * CHUNK + 137)
        for (position in listOf(0L, CHUNK + 101L)) {
            RangeServer(bytes).use { server ->
                val laterBodyStarted = CountDownLatch(1)
                val releaseLaterBodies = CountDownLatch(1)
                server.beforeBody = { request ->
                    if (request.start > position) {
                        laterBodyStarted.countDown()
                        assertTrue(releaseLaterBodies.await(5, TimeUnit.SECONDS))
                    }
                }
                val source = factory(server).createDataSource()
                val reader = Executors.newSingleThreadExecutor()
                try {
                    source.open(spec(server, position))
                    assertTrue(laterBodyStarted.await(3, TimeUnit.SECONDS))
                    val initial = reader.submit<ByteArray> {
                        val result = ByteArray(PROBE)
                        var offset = 0
                        while (offset < result.size) offset += source.read(result, offset, result.size - offset)
                        result
                    }.get(2, TimeUnit.SECONDS)
                    assertArrayEquals(bytes.copyOfRange(position.toInt(), position.toInt() + PROBE), initial)
                    val first = server.requests.first()
                    assertEquals("bytes=$position-${position + PROBE - 1}", first.headers["range"])
                    assertTrue(server.requests.filter { it.start > position }.all { it.headers["if-match"] == ETAG })
                    releaseLaterBodies.countDown()
                    assertArrayEquals(bytes.copyOfRange(position.toInt() + PROBE, bytes.size), readAll(source))
                } finally {
                    releaseLaterBodies.countDown()
                    source.close()
                    reader.shutdownNow()
                }
            }
        }
    }

    @Test fun outOfOrderParallelResponsesReconstructTheFileAndDoNotDoubleCountNetworkBytes() {
        val bytes = fixtureBytes(5 * CHUNK + 137)
        RangeServer(bytes).use { server ->
            // Workers can reach the server in either order. Hold the third response until the
            // second is in flight, then finish its body before releasing the second one.
            val secondStarted = CountDownLatch(1)
            val thirdWritten = CountDownLatch(1)
            server.beforeBody = { request ->
                when (request.start) {
                    PROBE.toLong() -> {
                        secondStarted.countDown()
                        assertTrue("Third range did not finish during the second", thirdWritten.await(4, TimeUnit.SECONDS))
                    }
                    PROBE + CHUNK.toLong() -> assertTrue("Second range did not start", secondStarted.await(4, TimeUnit.SECONDS))
                }
            }
            server.afterBody = { request ->
                if (request.start == PROBE + CHUNK.toLong()) thirdWritten.countDown()
            }
            val factory = factory(server)
            val listener = CountingTransfers()
            val source = factory.createDataSource().apply { addTransferListener(listener) }
            try {
                assertEquals(bytes.size.toLong(), source.open(spec(server)))
                // The wrapper exposes the logical whole-file request, although its
                // individual upstream transfers are validated 206 responses.
                assertEquals(200, source.responseCode)
                assertEquals(server.uri, source.uri)
                assertArrayEquals(bytes, readAll(source))
                assertTrue("The HTTP ranges must overlap in time", server.maxActive.get() >= 2)
                assertTrue(server.requests.filter { it.start > 0 }.all { it.headers["if-match"] == ETAG })
                assertTrue(server.requests.all { it.headers["accept-encoding"] == "identity" })
                assertEquals("Chunk copies must not be reported as extra network transfers", bytes.size.toLong(), listener.bytes.get().toLong())
                assertTrue(factory.peakBufferedChunkCount in 1..3)
            } finally { source.close() }
            eventually { factory.bufferedChunkCount == 0 && listener.started.get() == listener.ended.get() }
        }
    }

    @Test fun aServerIgnoringRangeFallsBackToTheUntouchedSequentialRequest() {
        val bytes = fixtureBytes(2 * CHUNK + 23)
        RangeServer(bytes).use { server ->
            server.respond = { Reply(200, bytes, mapOf("ETag" to ETAG)) }
            val source = factory(server).createDataSource()
            try {
                assertEquals(bytes.size.toLong(), source.open(spec(server)))
                assertArrayEquals(bytes, readAll(source))
                assertEquals(200, source.responseCode)
                assertEquals("The fallback must reopen without the probe's bounded Range", null, server.requests.last().headers["range"])
                assertEquals(2, server.requests.size)
            } finally { source.close() }
        }
    }

    @Test fun missingOrWeakEtagsAndMalformedProbeRangesUseTheOriginalSingleStream() {
        val bytes = fixtureBytes(CHUNK + 17)
        val variants = listOf<Pair<String?, String?>>(
            null to null,
            "W/$ETAG" to null,
            ETAG to "bytes 1-${PROBE - 1}/${bytes.size}",
            ETAG to "bytes 0-${PROBE - 1}/*",
            ETAG to "bytes 0-${PROBE - 1}/${PROBE - 1}",
        )
        variants.forEach { (etag, badContentRange) ->
            RangeServer(bytes).use { server ->
                server.respond = { request ->
                    server.fileReply(request).let { reply ->
                        if (request.headers["range"] == null) reply else reply.copy(headers = reply.headers.toMutableMap().apply {
                            remove("ETag")
                            if (etag != null) put("ETag", etag)
                            if (badContentRange != null) put("Content-Range", badContentRange)
                        })
                    }
                }
                val source = factory(server).createDataSource()
                try {
                    source.open(spec(server))
                    assertArrayEquals("etag=$etag contentRange=$badContentRange", bytes, readAll(source))
                    assertEquals(2, server.requests.size)
                    assertNull(server.requests.last().headers["range"])
                } finally { source.close() }
            }
        }
    }

    @Test fun changedRepresentationOrFinalRedirectCannotBeSplicedIntoEarlierChunks() {
        listOf(false, true).forEach { changeRedirect ->
            val bytes = fixtureBytes(3 * CHUNK + 41)
            RangeServer(bytes).use { server ->
                server.respond = { request ->
                    when {
                        request.start == 0L -> server.fileReply(request)
                        changeRedirect && request.target != "/changed.mp4" -> Reply(302, byteArrayOf(), mapOf("Location" to server.url + "/changed.mp4"))
                        else -> server.fileReply(request).let { reply ->
                            if (changeRedirect) reply else reply.copy(headers = reply.headers + ("ETag" to "\"different-file\""))
                        }
                    }
                }
                val source = factory(server).createDataSource()
                try {
                    source.open(spec(server))
                    assertThrows("A new ETag or final URL must not be accepted as the same file", IOException::class.java) { readAll(source) }
                    assertTrue("Identity failures must not become an unconditioned full download", server.requests.all { it.headers["range"] != null })
                } finally { source.close() }
            }
        }
    }

    @Test fun aTruncatedParallelChunkCanRetrySequentiallyOnlyForTheSameEtag() {
        val bytes = fixtureBytes(3 * CHUNK + 33)
        RangeServer(bytes).use { server ->
            val failures = AtomicInteger()
            server.respond = { request ->
                val reply = server.fileReply(request)
                if (request.start == PROBE.toLong() && failures.getAndIncrement() == 0) {
                    reply.copy(body = reply.body.copyOf(37), declaredLength = reply.body.size.toLong())
                } else reply
            }
            val source = factory(server).createDataSource()
            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
                assertTrue("A retry must preserve the validated representation", server.requests.filter { it.start > 0 }.all { it.headers["if-match"] == ETAG })
            } finally { source.close() }
        }
    }

    @Test fun truncatedProbeBodyAfterOpenCanRecoverWithoutLosingTheFirstBytes() {
        val bytes = fixtureBytes(3 * CHUNK + 89)
        RangeServer(bytes).use { server ->
            val probes = AtomicInteger()
            server.respond = { request ->
                val reply = server.fileReply(request)
                if (request.headers["range"] != null && request.start == 0L && probes.getAndIncrement() == 0) {
                    reply.copy(body = reply.body.copyOf(37), declaredLength = reply.body.size.toLong())
                } else reply
            }
            val source = factory(server).createDataSource()
            try {
                // Valid response headers establish the range session before the
                // response body ends prematurely. No chunk bytes may escape early.
                assertEquals(bytes.size.toLong(), source.open(spec(server)))
                assertArrayEquals(bytes, readAll(source))
                assertTrue("Recovery at offset zero must still require the validated entity",
                    server.requests.any { it.headers["range"] == null && it.headers["if-match"] == ETAG })
            } finally { source.close() }
        }
    }

    @Test fun aServerDroppingRangeSupportMidStreamCanResumeTheSameFileSequentially() {
        val bytes = fixtureBytes(3 * CHUNK + 59)
        RangeServer(bytes).use { server ->
            server.respond = { request ->
                if (request.start == 0L) server.fileReply(request) else Reply(200, bytes, mapOf("ETag" to ETAG))
            }
            val source = factory(server).createDataSource()
            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
                assertTrue("The sequential continuation must restart at the next unconsumed byte",
                    server.requests.any { it.headers["range"] == "bytes=$PROBE-" })
                assertTrue("Neither speculative requests nor continuation may drop the entity precondition",
                    server.requests.filter { it.start > 0 }.all { it.headers["if-match"] == ETAG })
            } finally { source.close() }
        }
    }

    @Test fun authenticationAndPreconditionFailuresNeverBecomeUnconditionedRetries() {
        listOf(401, 403, 412).forEach { status ->
            RangeServer(fixtureBytes(3 * CHUNK + 19)).use { server ->
                server.respond = { request ->
                    if (request.start == 0L) server.fileReply(request) else Reply(status, byteArrayOf())
                }
                val source = factory(server).createDataSource()
                try {
                    source.open(spec(server))
                    val failure = assertThrows(IOException::class.java) { readAll(source) }
                    val responseFailure = generateSequence<Throwable>(failure) { it.cause }
                        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
                    assertEquals(status, responseFailure?.responseCode)
                    assertTrue("HTTP $status must not retry without a Range and entity precondition",
                        server.requests.filter { it.start > 0 }.all { it.headers["if-match"] == ETAG })
                    assertTrue(server.requests.all { it.headers["range"] != null })
                } finally { source.close() }
            }
        }
    }

    @Test fun malformedLaterRangeAndChangedLengthFailBeforeAnyOfThatRangeIsReturned() {
        val bytes = fixtureBytes(3 * CHUNK + 43)
        listOf("bytes 0-${CHUNK - 1}/${bytes.size}", "bytes $PROBE-${PROBE + CHUNK - 1}/${bytes.size + 1}").forEach { badRange ->
            RangeServer(bytes).use { server ->
                server.respond = { request ->
                    val reply = server.fileReply(request)
                    if (request.start == PROBE.toLong()) reply.copy(headers = reply.headers + ("Content-Range" to badRange)) else reply
                }
                val source = factory(server).createDataSource()
                val delivered = ByteArrayOutputStream()
                try {
                    source.open(spec(server))
                    assertThrows(IOException::class.java) {
                        val buffer = ByteArray(16_384)
                        while (true) {
                            val read = source.read(buffer, 0, buffer.size)
                            if (read == C.RESULT_END_OF_INPUT) break
                            delivered.write(buffer, 0, read)
                        }
                    }
                    assertArrayEquals("Only the validated first range may have reached the demuxer", bytes.copyOfRange(0, PROBE), delivered.toByteArray())
                } finally { source.close() }
            }
        }
    }

    @Test fun factoryBudgetIncludesCompletedUnreadChunksAndIsSharedAcrossSources() {
        val bytes = fixtureBytes(6 * CHUNK + 31)
        RangeServer(bytes).use { server ->
            val factory = factory(server)
            val first = factory.createDataSource()
            val second = factory.createDataSource()
            try {
                first.open(spec(server))
                eventually { factory.bufferedChunkCount == 3 && server.requests.size >= 3 }
                // No consumer has freed a chunk, so completing network requests must not
                // schedule the rest of the file or allocate another window.
                Thread.sleep(75)
                assertEquals(3, server.requests.size)
                second.open(spec(server))
                assertArrayEquals(bytes, readAll(second))
                assertNull("A competing source should use the sequential delegate", server.requests.last().headers["range"])
                assertEquals(3, factory.peakBufferedChunkCount)
                assertEquals(3, factory.bufferedChunkCount)
            } finally { first.close(); second.close() }
            eventually { factory.bufferedChunkCount == 0 }
        }
    }

    @Test fun closeCancelsAProbeWaitingForHeadersAndAReopenCannotPublishOldBytes() {
        val bytes = fixtureBytes(3 * CHUNK + 71)
        RangeServer(bytes).use { server ->
            val arrived = CountDownLatch(1)
            val releaseHeaders = CountDownLatch(1)
            val firstRequest = AtomicInteger()
            server.beforeHeaders = {
                if (firstRequest.getAndIncrement() == 0) {
                    arrived.countDown()
                    releaseHeaders.await(5, TimeUnit.SECONDS)
                }
            }
            val factory = factory(server)
            val source = factory.createDataSource()
            val reader = Executors.newSingleThreadExecutor()
            try {
                val blockedOpen = reader.submit<Long> { source.open(spec(server)) }
                assertTrue(arrived.await(3, TimeUnit.SECONDS))
                source.close()
                assertThrows("Close must unblock open rather than wait for the server timeout", java.util.concurrent.ExecutionException::class.java) {
                    blockedOpen.get(2, TimeUnit.SECONDS)
                }
                releaseHeaders.countDown()
                eventually { factory.bufferedChunkCount == 0 }
                val position = CHUNK + 101L
                val length = CHUNK + 57L
                assertEquals(length, source.open(spec(server, position, length)))
                assertArrayEquals(bytes.copyOfRange(position.toInt(), (position + length).toInt()), readAll(source))
            } finally {
                releaseHeaders.countDown()
                source.close()
                reader.shutdownNow()
            }
            eventually { factory.bufferedChunkCount == 0 }
        }
    }

    @Test fun aStaleEligibilityResultCannotReplaceAReopenedRequest() {
        listOf(false, true).forEach { staleEligibility ->
            val bytes = fixtureBytes(3 * CHUNK + 71)
            RangeServer(bytes).use { server ->
                val checkingEligibility = CountDownLatch(1)
                val releaseEligibility = CountDownLatch(1)
                val checks = AtomicInteger()
                val factory = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(client()), {
                    if (checks.getAndIncrement() == 0) {
                        checkingEligibility.countDown()
                        assertTrue(releaseEligibility.await(5, TimeUnit.SECONDS))
                        staleEligibility
                    } else true
                })
                val source = factory.createDataSource()
                val reader = Executors.newSingleThreadExecutor()
                try {
                    val oldOpen = reader.submit<Long> { source.open(spec(server)) }
                    assertTrue(checkingEligibility.await(3, TimeUnit.SECONDS))
                    source.close()
                    val position = CHUNK + 101L
                    val length = CHUNK + 57L
                    assertEquals(length, source.open(spec(server, position, length)))
                    // Reopen before the old predicate returns. The new pipeline still owns
                    // the shared budget; the old open must not fall back using its generation.
                    releaseEligibility.countDown()
                    val cancelled = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                        oldOpen.get(2, TimeUnit.SECONDS)
                    }
                    assertTrue("A stale open must fail as cancelled", cancelled.cause is IOException)
                    assertArrayEquals(bytes.copyOfRange(position.toInt(), (position + length).toInt()), readAll(source))
                    assertTrue("A stale request must never reach HTTP", server.requests.all { it.start >= position })
                    assertEquals(3, factory.peakBufferedChunkCount)
                } finally {
                    releaseEligibility.countDown()
                    source.close()
                    reader.shutdownNow()
                }
                eventually { factory.bufferedChunkCount == 0 }
            }
        }
    }

    @Test fun aSequentialDelegateCreatedAfterCloseCannotPublishIntoTheReopenedRequest() {
        val bytes = fixtureBytes(3 * CHUNK + 71)
        RangeServer(bytes).use { server ->
            val creatingOldDelegate = CountDownLatch(1)
            val releaseOldDelegate = CountDownLatch(1)
            val creations = AtomicInteger()
            val upstream = CancelableOkHttpDataSourceFactory(client())
            val delayedFactory = object : HttpDataSource.Factory {
                override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = apply {
                    upstream.setDefaultRequestProperties(defaultRequestProperties)
                }
                override fun createDataSource(): HttpDataSource {
                    if (creations.getAndIncrement() == 0) {
                        creatingOldDelegate.countDown()
                        assertTrue(releaseOldDelegate.await(5, TimeUnit.SECONDS))
                    }
                    return upstream.createDataSource()
                }
            }
            val source = ParallelRangeDataSource.Factory(delayedFactory, { false }, enabled = false).createDataSource()
            val reader = Executors.newSingleThreadExecutor()
            try {
                val oldOpen = reader.submit<Long> { source.open(spec(server)) }
                assertTrue(creatingOldDelegate.await(3, TimeUnit.SECONDS))
                source.close()
                val position = CHUNK + 101L
                val length = CHUNK + 57L
                assertEquals(length, source.open(spec(server, position, length)))
                releaseOldDelegate.countDown()
                val cancelled = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                    oldOpen.get(2, TimeUnit.SECONDS)
                }
                assertTrue("A stale delegate must fail as cancelled", cancelled.cause is IOException)
                assertArrayEquals(bytes.copyOfRange(position.toInt(), (position + length).toInt()), readAll(source))
                assertEquals("Only the new request may reach HTTP", 1, server.requests.size)
                assertEquals(position, server.requests.single().start)
            } finally {
                releaseOldDelegate.countDown()
                source.close()
                reader.shutdownNow()
            }
        }
    }

    @Test fun closeCancelsBlockedBodyReadsAndReleasesTheSharedWindow() {
        RangeServer(fixtureBytes(4 * CHUNK)).use { server ->
            val readingBody = CountDownLatch(1)
            val releaseBody = CountDownLatch(1)
            server.beforeBody = { readingBody.countDown(); releaseBody.await(5, TimeUnit.SECONDS) }
            val factory = factory(server)
            val source = factory.createDataSource()
            val reader = Executors.newSingleThreadExecutor()
            try {
                source.open(spec(server))
                assertTrue(readingBody.await(3, TimeUnit.SECONDS))
                val blockedRead = reader.submit<Int> { source.read(ByteArray(32), 0, 32) }
                source.close()
                assertThrows(java.util.concurrent.ExecutionException::class.java) { blockedRead.get(2, TimeUnit.SECONDS) }
                eventually { factory.bufferedChunkCount == 0 }
            } finally {
                releaseBody.countDown()
                source.close()
                reader.shutdownNow()
            }
        }
    }

    @Test fun partialReadsPreserveDataSpecHeadersAndUriPositionOffsetAndAllowExactEof() {
        val bytes = fixtureBytes(2 * CHUNK + 31)
        RangeServer(bytes).use { server ->
            val opened = CopyOnWriteArrayList<DataSpec>()
            val upstream = RecordingFactory(CancelableOkHttpDataSourceFactory(client()), opened)
            val factory = ParallelRangeDataSource.Factory(upstream, { it == server.uri })
            factory.setDefaultRequestProperties(mapOf("X-Fixture-Default" to "default"))
            val source = factory.createDataSource().apply { setRequestProperty("X-Fixture-Instance", "instance") }
            val position = 117L
            val request = spec(server, position, CHUNK + 33L).buildUpon()
                .setUriPositionOffset(9_000)
                .setHttpRequestHeaders(mapOf("X-Fixture-Spec" to "spec"))
                .build()
            try {
                assertEquals(CHUNK + 33L, source.open(request))
                assertEquals(0, source.read(ByteArray(4), 0, 0))
                assertArrayEquals(bytes.copyOfRange(position.toInt(), (position + CHUNK + 33).toInt()), readAll(source))
                assertTrue(opened.all { it.uriPositionOffset == 9_000L })
                assertTrue(server.requests.all {
                    it.headers["x-fixture-default"] == "default" && it.headers["x-fixture-instance"] == "instance" && it.headers["x-fixture-spec"] == "spec"
                })
            } finally { source.close() }
            try {
                assertEquals(0L, source.open(spec(server, bytes.size.toLong())))
                assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
            } finally { source.close() }
        }
    }

    @Test fun ineligibleSubtitlesManifestsAndDisabledModeDoNotMakeProbeRequests() {
        val bytes = fixtureBytes(123)
        RangeServer(bytes).use { server ->
            val factory = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(client()), { it.path == "/movie.mp4" })
            listOf("/playlist.m3u8", "/subtitle.srt", "/segment.ts").forEach { path ->
                val source = factory.createDataSource()
                try {
                    source.open(DataSpec(Uri.parse(server.url + path)))
                    assertArrayEquals(bytes, readAll(source))
                } finally { source.close() }
            }
            val source = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(client()), { true }, enabled = false).createDataSource()
            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
            } finally { source.close() }
            assertEquals(4, server.requests.size)
            assertTrue(server.requests.all { it.headers["range"] == null })
        }
    }

    @Test fun requestsAllowingGzipKeepTheOriginalSequentialStream() {
        val bytes = fixtureBytes(2 * CHUNK + 83)
        RangeServer(bytes).use { server ->
            val source = factory(server).createDataSource()
            try {
                val request = spec(server).buildUpon().setFlags(DataSpec.FLAG_ALLOW_GZIP).build()
                source.open(request)
                assertArrayEquals(bytes, readAll(source))
                assertEquals(1, server.requests.size)
                assertNull(server.requests.single().headers["range"])
            } finally { source.close() }
        }
    }

    @Test fun cancelableAdapterPreservesHeaderPrecedenceAndLiveFactoryDefaultsOnExistingSources() {
        val bytes = fixtureBytes(101)
        RangeServer(bytes).use { server ->
            val factory = CancelableOkHttpDataSourceFactory(client())
            factory.setDefaultRequestProperties(mapOf("X-Fixture-Layer" to "default-old", "X-Fixture-Live" to "old"))
            val source = factory.createDataSource()
            source.setRequestProperty("X-Fixture-Layer", "instance")
            // Updating defaults must affect the already-created source without
            // overriding a higher-priority instance or DataSpec property.
            factory.setDefaultRequestProperties(mapOf("X-Fixture-Layer" to "default-new", "X-Fixture-Live" to "new"))
            try {
                source.open(spec(server).buildUpon().setHttpRequestHeaders(mapOf("X-Fixture-Layer" to "spec")).build())
                assertArrayEquals(bytes, readAll(source))
            } finally { source.close() }
            assertEquals("spec", server.requests.last().headers["x-fixture-layer"])
            assertEquals("new", server.requests.last().headers["x-fixture-live"])

            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
            } finally { source.close() }
            assertEquals("instance", server.requests.last().headers["x-fixture-layer"])

            source.clearRequestProperty("X-Fixture-Layer")
            factory.setDefaultRequestProperties(mapOf("X-Fixture-Layer" to "latest"))
            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
            } finally { source.close() }
            assertEquals("latest", server.requests.last().headers["x-fixture-layer"])
            assertNull("Removed factory properties must not survive in the delegate", server.requests.last().headers["x-fixture-live"])

            source.setRequestProperty("X-Fixture-Layer", "temporary")
            source.clearAllRequestProperties()
            try {
                source.open(spec(server))
                assertArrayEquals(bytes, readAll(source))
            } finally { source.close() }
            assertEquals("latest", server.requests.last().headers["x-fixture-layer"])
        }
    }

    @Test fun allParallelRequestsKeepExistingAuthenticationAndRedirectGuards() {
        val bytes = fixtureBytes(3 * CHUNK + 97)
        RangeServer(bytes).use { child ->
            RangeServer(bytes).use { parent ->
                parent.respond = { Reply(302, byteArrayOf(), mapOf("Location" to child.url + "/movie.mp4")) }
                val holder = SessionHolder().apply {
                    update(Session(parent.url, "fixture-token", "fixture-user", "Fixture", "", "fixture-device"))
                    allowLoginCleartextOrigin(parent.url)
                    setPinnedLineCleartextPermission(child.url, playbackPrefsNamespace(), true)
                }
                val reuse = PlanMediaUrlReuse(holder).apply { activate(Any(), parent.uri.toString()) }
                val client = client().newBuilder().addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder)
                    .addPlanMediaUrlReuse(reuse).build()
                val source = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(client), { it == parent.uri }).createDataSource()
                try {
                    source.open(spec(parent).buildUpon().setHttpRequestHeaders(mapOf("Authorization" to "fixture-auth", "Cookie" to "fixture-cookie")).build())
                    assertArrayEquals(bytes, readAll(source))
                    assertEquals("fixture-token", parent.requests.first().headers["x-emby-token"])
                    assertTrue(child.requests.size >= 4)
                    assertTrue(child.requests.all { it.headers["x-emby-token"] == null && it.headers["authorization"] == null && it.headers["cookie"] == null })
                } finally { source.close() }
            }
        }
    }

    @Test fun deniedCleartextRedirectDoesNotGetRetriedThroughAnUnguardedClient() {
        val bytes = fixtureBytes(2 * CHUNK + 13)
        RangeServer(bytes).use { denied ->
            RangeServer(bytes).use { parent ->
                parent.respond = { Reply(302, byteArrayOf(), mapOf("Location" to denied.url + "/movie.mp4")) }
                val holder = SessionHolder().apply {
                    update(Session(parent.url, "fixture-token", "fixture-user", "Fixture", "", "fixture-device"))
                }
                val reuse = PlanMediaUrlReuse(holder).apply { activate(Any(), parent.uri.toString()) }
                val protected = client().newBuilder().addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder)
                    .addPlanMediaUrlReuse(reuse).build()
                val source = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(protected), { it == parent.uri }).createDataSource()
                try {
                    assertThrows(IOException::class.java) { source.open(spec(parent)) }
                    assertTrue("An unauthorized hop must be rejected before reaching its server", denied.requests.isEmpty())
                    assertTrue("A failed protected request must not be replayed as a plain request", parent.requests.all { it.headers["range"] != null })
                } finally { source.close() }
            }
        }
    }

    private fun factory(server: RangeServer) = ParallelRangeDataSource.Factory(CancelableOkHttpDataSourceFactory(client()), { it == server.uri })
    private fun client() = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    private fun spec(server: RangeServer, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
        DataSpec.Builder().setUri(server.uri).setPosition(position).setLength(length).build()

    private fun readAll(source: DataSource): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(24_577)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) return output.toByteArray()
            check(read > 0) { "A nonempty read must make progress" }
            output.write(buffer, 0, read)
        }
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!condition()) {
            if (System.nanoTime() >= deadline) fail("Condition did not become true before the timeout")
            Thread.sleep(10)
        }
    }

    private class CountingTransfers : TransferListener {
        val bytes = AtomicInteger()
        val started = AtomicInteger()
        val ended = AtomicInteger()
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { if (isNetwork) started.incrementAndGet() }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { if (isNetwork) bytes.addAndGet(bytesTransferred) }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { if (isNetwork) ended.incrementAndGet() }
    }

    private class RecordingFactory(private val upstream: HttpDataSource.Factory, private val specs: MutableList<DataSpec>) : HttpDataSource.Factory {
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = apply {
            upstream.setDefaultRequestProperties(defaultRequestProperties)
        }
        override fun createDataSource(): HttpDataSource {
            val source = upstream.createDataSource()
            return object : HttpDataSource by source {
                override fun open(dataSpec: DataSpec): Long { specs += dataSpec; return source.open(dataSpec) }
            }
        }
    }

    private data class Request(val target: String, val headers: Map<String, String>) {
        val start: Long get() = headers["range"]?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
    }
    private data class Reply(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap(), val declaredLength: Long = body.size.toLong())

    private class RangeServer(private val bytes: ByteArray) : AutoCloseable {
        private val workers = Executors.newCachedThreadPool { task -> Thread(task, "range-http-test").apply { isDaemon = true } }
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/") { exchange -> serve(exchange) }
            start()
        }
        val url: String get() = "http://127.0.0.1:${server.address.port}"
        val uri: Uri get() = Uri.parse("$url/movie.mp4")
        val requests = CopyOnWriteArrayList<Request>()
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        @Volatile var beforeHeaders: (Request) -> Unit = {}
        @Volatile var beforeBody: (Request) -> Unit = {}
        @Volatile var afterBody: (Request) -> Unit = {}
        @Volatile var respond: (Request) -> Reply = ::fileReply

        fun fileReply(request: Request): Reply {
            if (request.headers["range"] == null) return Reply(200, bytes, mapOf("ETag" to ETAG))
            val requested = request.headers.getValue("range").removePrefix("bytes=").split('-')
            val start = requested[0].toInt()
            if (start >= bytes.size) return Reply(416, byteArrayOf(), mapOf("Content-Range" to "bytes */${bytes.size}"))
            val end = requested.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
            return Reply(206, bytes.copyOfRange(start, end + 1), mapOf("ETag" to ETAG, "Content-Range" to "bytes $start-$end/${bytes.size}"))
        }

        private fun serve(exchange: HttpExchange) {
            val request = Request(exchange.requestURI.path, exchange.requestHeaders.entries.associate { it.key.lowercase(Locale.ROOT) to it.value.joinToString(",") })
            requests += request
            val concurrent = active.incrementAndGet()
            maxActive.updateAndGet { maxOf(it, concurrent) }
            try {
                beforeHeaders(request)
                val reply = respond(request)
                exchange.responseHeaders.set("Content-Type", "video/mp4")
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                reply.headers.forEach(exchange.responseHeaders::set)
                exchange.sendResponseHeaders(reply.status, if (reply.declaredLength == 0L) -1L else reply.declaredLength)
                beforeBody(request)
                if (reply.body.isNotEmpty()) exchange.responseBody.write(reply.body)
                afterBody(request)
            } catch (_: IOException) {
                // Closing/seeking intentionally disconnects in-flight HTTP responses.
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                exchange.close()
                active.decrementAndGet()
            }
        }

        override fun close() { server.stop(0); workers.shutdownNow() }
    }

    private companion object {
        const val PROBE = 65_536
        const val CHUNK = 1_048_576
        const val ETAG = "\"fixture-v1\""
        fun fixtureBytes(size: Int) = ByteArray(size) { ((it * 31 + (it ushr 9)) xor (it ushr 17)).toByte() }
    }
}
