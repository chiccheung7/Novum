package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import okhttp3.OkHttpClient
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Http2RecoveryDataSourceTest {
    @Test fun openResetRetriesTheOriginalSpecWithFrozenCaseInsensitiveHeaders() = RECOVERABLE_RESET_CODES.forEach { code ->
        val seen = CopyOnWriteArrayList<DataSpec>()
        val factory = factory({ MemorySource(openError = reset(code)) }, { MemorySource(seen = seen) })
        factory.setDefaultRequestProperties(mapOf("X-Choice" to "factory", "Factory" to "kept"))
        val source = factory.createDataSource().apply { setRequestProperty("x-choice", "source") }
        val request = spec(position = 4, length = 31).buildUpon()
            .setUriPositionOffset(99).setKey("fixture-key")
            .setHttpRequestHeaders(mapOf("X-CHOICE" to "spec", "Authorization" to "fixture-auth")).build()
        try {
            assertEquals(31L, source.open(request))
            assertArrayEquals(BYTES.copyOfRange(4, 35), readAll(source))
            val retry = seen.single()
            assertEquals(request.position, retry.position)
            assertEquals(request.length, retry.length)
            assertEquals(request.uriPositionOffset, retry.uriPositionOffset)
            assertEquals(request.key, retry.key)
            assertEquals(request.uri, retry.uri)
            assertEquals("spec", retry.header("X-Choice"))
            assertEquals(1, retry.httpRequestHeaders.keys.count { it.equals("x-choice", true) })
            assertEquals("kept", retry.header("Factory"))
            assertEquals("fixture-auth", retry.header("Authorization"))
        } finally { source.close() }
    }

    @Test fun partialReadResumesExactlyTheRemainingRangeWithIfMatch() = RECOVERABLE_RESET_CODES.forEach { code ->
        val seen = CopyOnWriteArrayList<DataSpec>()
        val source = factory({ MemorySource(failAfter = 9, readError = reset(code)) }, { MemorySource(seen = seen) }).createDataSource()
        val request = spec(position = 7, length = 29).buildUpon().setUriPositionOffset(12).setKey("fixture-key").build()
        try {
            source.open(request)
            assertArrayEquals(BYTES.copyOfRange(7, 36), readAll(source))
            assertEquals(16L, seen.single().position)
            assertEquals(20L, seen.single().length)
            assertEquals(12L, seen.single().uriPositionOffset)
            assertEquals("fixture-key", seen.single().key)
            assertEquals(ETAG, seen.single().header("If-Match"))
        } finally { source.close() }
    }

    @Test fun zeroByteReadResetCanRetryTheUntouchedRequestWithoutAnEtag() = RECOVERABLE_RESET_CODES.forEach { code ->
        val seen = CopyOnWriteArrayList<DataSpec>()
        fun withoutEtag(headers: Map<String, List<String>>) = headers - "ETag"
        val source = factory({ MemorySource(failAfter = 0, readError = reset(code), transform = ::withoutEtag) },
            { MemorySource(seen = seen, transform = ::withoutEtag) }).createDataSource()
        try {
            source.open(spec())
            assertArrayEquals(BYTES, readAll(source))
            assertEquals(0L, seen.single().position)
            assertNull(seen.single().header("If-Match"))
        } finally { source.close() }
    }

    @Test fun anUnconsumedResponseCannotRetainValidatorsFromADifferentEntity() = RECOVERABLE_RESET_CODES.forEach { code ->
        val oldModified = "Mon, 01 Dec 2025 00:00:00 GMT"
        val changes: List<(Map<String, List<String>>) -> Map<String, List<String>>> = listOf(
            { it + ("ETag" to listOf("\"changed\"")) },
            { it - "ETag" },
            { it + ("Last-Modified" to listOf("Tue, 02 Dec 2025 00:00:00 GMT")) },
            { it - "Last-Modified" },
        )
        changes.forEach { change ->
            fun original(headers: Map<String, List<String>>) = headers + ("Last-Modified" to listOf(oldModified))
            val source = factory({ MemorySource(failAfter = 0, readError = reset(code), transform = ::original) },
                { MemorySource(transform = { change(original(it)) }) }).createDataSource()
            try {
                source.open(spec())
                val failure = assertThrows(IOException::class.java) { source.read(ByteArray(4), 0, 4) }
                assertEquals("Media response changed during HTTP protocol recovery", failure.message)
            } finally { source.close() }
        }
    }

    @Test fun unsuccessfulOpenKeepsTheDelegatesHttpErrorMetadataUntilClose() {
        listOf(401, 403).forEach { status ->
            val final = Uri.parse("https://fixture.invalid/denied")
            val error = HttpDataSource.InvalidResponseCodeException(status, "denied", null,
                mapOf("X-Fixture-Error" to listOf("preserved")), spec(), byteArrayOf())
            val source = factory({ MemorySource(openError = error, forceCode = status, finalUri = final,
                transform = { mapOf("X-Fixture-Error" to listOf("preserved")) }) },
                { error("An HTTP status cannot trigger protocol recovery") }).createDataSource()
            try {
                assertSame(error, assertThrows(IOException::class.java) { source.open(spec()) })
                assertEquals(status, source.responseCode)
                assertEquals(final, source.uri)
                assertEquals(listOf("preserved"), source.responseHeaders["X-Fixture-Error"])
            } finally { source.close() }
            assertEquals(-1, source.responseCode)
            assertNull(source.uri)
            assertTrue(source.responseHeaders.isEmpty())
        }
    }

    @Test fun failedProtocolRecoveryKeepsTheFallbackHttpErrorMetadata() = RECOVERABLE_RESET_CODES.forEach { code ->
        listOf(401, 403).forEach { status ->
            val final = Uri.parse("https://fixture.invalid/denied")
            val failure = HttpDataSource.InvalidResponseCodeException(status, "denied", null,
                mapOf("X-Fixture-Error" to listOf("preserved")), spec(), byteArrayOf())
            val source = factory({ MemorySource(openError = reset(code)) }, {
                MemorySource(openError = failure, forceCode = status, finalUri = final,
                    transform = { mapOf("X-Fixture-Error" to listOf("preserved")) })
            }).createDataSource()
            try {
                assertSame(failure, assertThrows(IOException::class.java) { source.open(spec()) })
                assertEquals(status, source.responseCode)
                assertEquals(final, source.uri)
                assertEquals(listOf("preserved"), source.responseHeaders["X-Fixture-Error"])
            } finally { source.close() }
        }
    }

    @Test fun unrelatedErrorsAuthenticationAndOtherHttp2CodesNeverTriggerRecovery() {
        val errors = listOf<IOException>(
            IOException("network"), EOFException("truncated"), SocketTimeoutException("read timed out"),
            SSLException("TLS failure"), InterruptedIOException("cancelled"),
            IOException("stream was reset: INTERNAL_ERROR"), IOException("stream was reset: PROTOCOL_ERROR"),
        ) + ErrorCode.values().filterNot { it in RECOVERABLE_RESET_CODES }.map(::StreamResetException) +
            RECOVERABLE_RESET_CODES.map { code ->
                IOException("wrapped cancellation", InterruptedIOException("cancelled").apply {
                    initCause(StreamResetException(code))
                })
            } + listOf(401, 403, 412).flatMap { status ->
                (listOf<IOException?>(null) + RECOVERABLE_RESET_CODES.map(::StreamResetException)).map { cause ->
                    HttpDataSource.InvalidResponseCodeException(status, "denied", cause, emptyMap(), spec(), byteArrayOf())
                }
            }
        errors.forEach { error ->
            val fallbacks = AtomicInteger()
            val source = factory({ MemorySource(openError = error) }, { fallbacks.incrementAndGet(); MemorySource() }).createDataSource()
            try {
                assertSame(error, assertThrows(IOException::class.java) { source.open(spec()) })
                assertEquals(error.javaClass.simpleName, 0, fallbacks.get())
            } finally { source.close() }
        }
    }

    @Test fun partialUnverifiedEntitiesGzipAndManifestsKeepTheOriginalFailure() = RECOVERABLE_RESET_CODES.forEach { code ->
        val variants: List<(Map<String, List<String>>) -> Map<String, List<String>>> = listOf(
            { it - "ETag" }, { it + ("ETag" to listOf("W/$ETAG")) },
            { it + ("Content-Encoding" to listOf("gzip")) },
            { it + ("Content-Encoding" to listOf("identity", "gzip")) },
            { it + ("Content-Type" to listOf("application/vnd.apple.mpegurl")) },
            { it - "Content-Length" },
        )
        variants.forEach { transform ->
            val fallbacks = AtomicInteger()
            val failure = reset(code)
            val source = factory({ MemorySource(failAfter = 3, readError = failure, transform = transform) },
                { fallbacks.incrementAndGet(); MemorySource() }).createDataSource()
            try {
                source.open(spec())
                assertSame(failure, assertThrows(IOException::class.java) { readAll(source) })
                assertEquals(0, fallbacks.get())
            } finally { source.close() }
        }
        listOf(spec().buildUpon().setFlags(DataSpec.FLAG_ALLOW_GZIP).build(),
            spec().buildUpon().setHttpRequestHeaders(mapOf("Range" to "bytes=0-")).build(),
            spec().buildUpon().setHttpRequestHeaders(mapOf("If-Range" to ETAG)).build()).forEach { request ->
            val fallbacks = AtomicInteger()
            val source = factory({ MemorySource(failAfter = 3, readError = reset(code)) }, { fallbacks.incrementAndGet(); MemorySource() }).createDataSource()
            try {
                source.open(request)
                assertThrows(IOException::class.java) { readAll(source) }
                assertEquals(0, fallbacks.get())
            } finally { source.close() }
        }
    }

    @Test fun aChangedEntityOrIncorrectContinuationCannotBeSplicedIntoTheDemuxer() = RECOVERABLE_RESET_CODES.forEach { code ->
        val variants: List<() -> MemorySource> = listOf(
            { MemorySource(transform = { it + ("ETag" to listOf("\"changed\"")) }) },
            { MemorySource(finalUri = Uri.parse("https://other.invalid/video.mkv")) },
            { MemorySource(transform = { it + ("Content-Range" to listOf("bytes 3-63/65")) }) },
            { MemorySource(transform = { it + ("Content-Range" to listOf("bytes 4-63/64")) }) },
            { MemorySource(forceCode = 200) },
            { MemorySource(transform = { it + ("Content-Length" to listOf("60")) }) },
        )
        variants.forEach { variant ->
            val source = factory({ MemorySource(failAfter = 3, readError = reset(code)) }, variant).createDataSource()
            val delivered = ByteArrayOutputStream()
            try {
                source.open(spec())
                assertThrows(IOException::class.java) { readAll(source, delivered) }
                assertArrayEquals("Only the first verified bytes may escape", BYTES.copyOfRange(0, 3), delivered.toByteArray())
            } finally { source.close() }
        }
    }

    @Test fun aSecondProtocolResetIsTerminalWithinTheSameLogicalOpen() = RECOVERABLE_RESET_CODES.forEach { code ->
        val fallbacks = AtomicInteger()
        val second = reset(code)
        val source = factory({ MemorySource(failAfter = 3, readError = reset(code)) },
            { fallbacks.incrementAndGet(); MemorySource(failAfter = 3, readError = second) }).createDataSource()
        try {
            source.open(spec())
            assertSame(second, assertThrows(IOException::class.java) { readAll(source) })
            assertEquals(1, fallbacks.get())
        } finally { source.close() }
    }

    @Test fun postHeadAndRequestBodiesAreNeverReplayed() = RECOVERABLE_RESET_CODES.forEach { code ->
        listOf(spec().buildUpon().setHttpMethod(DataSpec.HTTP_METHOD_POST).build(),
            spec().buildUpon().setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build(),
            spec().buildUpon().setHttpBody(byteArrayOf(1)).setHttpMethod(DataSpec.HTTP_METHOD_GET).build()).forEach { request ->
            val fallbacks = AtomicInteger()
            val source = factory({ MemorySource(openError = reset(code)) }, { fallbacks.incrementAndGet(); MemorySource() }).createDataSource()
            try {
                assertThrows(IOException::class.java) { source.open(request) }
                assertEquals(0, fallbacks.get())
            } finally { source.close() }
        }
    }

    @Test fun closeWhileAReadFailsCannotStartRecovery() = RECOVERABLE_RESET_CODES.forEach { code ->
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val fallbacks = AtomicInteger()
        val memory = MemorySource()
        val source = factory({ object : HttpDataSource by memory {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                entered.countDown(); assertTrue(released.await(3, TimeUnit.SECONDS)); throw reset(code)
            }
            override fun close() { released.countDown(); memory.close() }
        } }, { fallbacks.incrementAndGet(); MemorySource() }).createDataSource()
        val worker = Executors.newSingleThreadExecutor()
        try {
            source.open(spec())
            val result = worker.submit<IOException?> { try { source.read(ByteArray(4), 0, 4); null } catch (error: IOException) { error } }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            source.close()
            assertTrue(result.get(3, TimeUnit.SECONDS) is InterruptedIOException)
            assertEquals(0, fallbacks.get())
        } finally { released.countDown(); source.close(); worker.shutdownNow() }
    }

    @Test fun aLateRecoveryFactoryCannotOpenOrReplaceTheReopenedRequest() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val primaries = AtomicInteger()
        val late = MemorySource()
        val source = factory({ if (primaries.getAndIncrement() == 0) MemorySource(openError = reset()) else MemorySource() },
            { entered.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS)); late }).createDataSource()
        val worker = Executors.newSingleThreadExecutor()
        try {
            val old = worker.submit<IOException?> { try { source.open(spec()); null } catch (error: IOException) { error } }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            source.close()
            source.open(spec(position = 8, length = 9))
            release.countDown()
            assertTrue(old.get(3, TimeUnit.SECONDS) is InterruptedIOException)
            assertEquals(0, late.opens.get())
            assertTrue(late.closes.get() > 0)
            assertArrayEquals(BYTES.copyOfRange(8, 17), readAll(source))
        } finally { release.countDown(); source.close(); worker.shutdownNow() }
    }

    @Test fun runtimeFromARetiredPrimaryOrRecoveryReadBecomesCancellationWithoutTouchingTheNewOpen() {
        listOf(false, true).forEach { duringRecovery ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val failure = NullPointerException("delegate stream cleared by close")
            val primaries = AtomicInteger()
            val memory = MemorySource()
            val blocked = object : HttpDataSource by memory {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    entered.countDown()
                    assertTrue(release.await(3, TimeUnit.SECONDS))
                    throw failure
                }
            }
            val source = factory({
                if (primaries.getAndIncrement() > 0) MemorySource()
                else if (duringRecovery) MemorySource(failAfter = 0) else blocked
            }, { blocked }).createDataSource()
            val worker = Executors.newSingleThreadExecutor()
            try {
                source.open(spec())
                val old = worker.submit<Throwable?> {
                    try { source.read(ByteArray(4), 0, 4); null } catch (error: Throwable) { error }
                }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                source.close()
                source.open(spec(position = 9, length = 10))
                release.countDown()
                val cancelled = old.get(3, TimeUnit.SECONDS)
                assertTrue(cancelled is InterruptedIOException)
                assertSame(failure, cancelled?.cause)
                assertArrayEquals(BYTES.copyOfRange(9, 19), readAll(source))
            } finally { release.countDown(); source.close(); worker.shutdownNow() }
        }
    }

    @Test fun runtimeFromARetiredInitialOrRecoveryOpenCannotDamageTheNewRequest() {
        listOf(false, true).forEach { duringRecovery ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val failure = NullPointerException("open skip stream cleared by close")
            val primaries = AtomicInteger()
            val memory = MemorySource()
            val blocked = object : HttpDataSource by memory {
                override fun open(dataSpec: DataSpec): Long {
                    memory.open(dataSpec)
                    entered.countDown()
                    assertTrue(release.await(3, TimeUnit.SECONDS))
                    throw failure
                }
                override fun close(): Unit = throw IllegalStateException("open/read cleanup race")
            }
            val source = factory({
                if (primaries.getAndIncrement() > 0) MemorySource()
                else if (duringRecovery) MemorySource(openError = reset()) else blocked
            }, { blocked }).createDataSource()
            val worker = Executors.newSingleThreadExecutor()
            try {
                val old = worker.submit<Throwable?> { try { source.open(spec(position = 5)); null } catch (error: Throwable) { error } }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                source.close()
                source.open(spec(position = 9, length = 10))
                release.countDown()
                val cancelled = old.get(3, TimeUnit.SECONDS)
                assertTrue(cancelled is InterruptedIOException)
                assertSame(failure, cancelled?.cause)
                assertArrayEquals(BYTES.copyOfRange(9, 19), readAll(source))
            } finally { release.countDown(); source.close(); worker.shutdownNow() }
        }
    }

    @Test fun responseCaptureOfARetiredInitialOrRecoveryOpenCannotOverwriteTheNewResponse() {
        listOf(false, true).forEach { duringRecovery ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val failure = NullPointerException("response metadata cleared by close")
            val primaries = AtomicInteger()
            val memory = MemorySource()
            val blocked = object : HttpDataSource by memory {
                override fun getResponseHeaders(): Map<String, List<String>> {
                    entered.countDown()
                    assertTrue(release.await(3, TimeUnit.SECONDS))
                    throw failure
                }
            }
            val source = factory({
                if (primaries.getAndIncrement() > 0) MemorySource()
                else if (duringRecovery) MemorySource(openError = reset()) else blocked
            }, { blocked }).createDataSource()
            val worker = Executors.newSingleThreadExecutor()
            try {
                val old = worker.submit<Throwable?> { try { source.open(spec()); null } catch (error: Throwable) { error } }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                source.close()
                source.open(spec(position = 12, length = 8))
                val headers = source.responseHeaders
                release.countDown()
                val cancelled = old.get(3, TimeUnit.SECONDS)
                assertTrue(cancelled is InterruptedIOException)
                assertSame(failure, cancelled?.cause)
                assertEquals(headers, source.responseHeaders)
                assertArrayEquals(BYTES.copyOfRange(12, 20), readAll(source))
            } finally { release.countDown(); source.close(); worker.shutdownNow() }
        }
    }

    @Test fun anActiveInitialOrRecoveryOpenRuntimeIsNotHidden() {
        listOf(false, true).forEach { duringRecovery ->
            val failure = IllegalStateException("active open bug")
            val memory = MemorySource()
            val buggy = object : HttpDataSource by memory {
                override fun open(dataSpec: DataSpec): Long = throw failure
            }
            val source = factory({ if (duringRecovery) MemorySource(openError = reset()) else buggy }, { buggy }).createDataSource()
            try {
                assertSame(failure, assertThrows(IllegalStateException::class.java) { source.open(spec()) })
            } finally { source.close() }
        }
    }

    @Test fun aRuntimeFailureOnTheActivePrimaryOrRecoveryDelegateIsNotHidden() {
        listOf(false, true).forEach { duringRecovery ->
            val failure = IllegalStateException("active delegate bug")
            val memory = MemorySource()
            val buggy = object : HttpDataSource by memory {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw failure
            }
            val source = factory({ if (duringRecovery) MemorySource(failAfter = 0) else buggy }, { buggy }).createDataSource()
            try {
                source.open(spec())
                assertSame(failure, assertThrows(IllegalStateException::class.java) { source.read(ByteArray(4), 0, 4) })
            } finally { source.close() }
        }
    }

    @Test fun anInterruptedReaderNormalizesItsDelegateRuntimeFailure() {
        val failure = NullPointerException("interrupted delegate read")
        val memory = MemorySource()
        val source = factory({ object : HttpDataSource by memory {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                Thread.currentThread().interrupt()
                throw failure
            }
        } }, { error("Cancellation cannot start protocol recovery") }).createDataSource()
        val worker = Executors.newSingleThreadExecutor()
        try {
            source.open(spec())
            val result = worker.submit<Throwable?> {
                try { source.read(ByteArray(4), 0, 4); null } catch (error: Throwable) { error }
                finally { Thread.interrupted() }
            }.get(3, TimeUnit.SECONDS)
            assertTrue(result is InterruptedIOException)
            assertSame(failure, result?.cause)
        } finally { source.close(); worker.shutdownNow() }
    }

    @Test fun onlyCloseRacingItsOwnRetiredReadCanTolerateACleanupRuntime() {
        val cleanupBug = IllegalStateException("delegate close bug")
        val memory = MemorySource()
        val source = factory({ object : HttpDataSource by memory {
            override fun close(): Unit = throw cleanupBug
        } }, { error("No recovery expected") }).createDataSource()
        source.open(spec())
        assertSame(cleanupBug, assertThrows(IllegalStateException::class.java) { source.close() })
    }

    @Test fun aRetiredPhysicalRequestCannotBeOpenedAfterClose() {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); throw IOException("unexpected network") }.build()
        val source = CancelableOkHttpDataSourceFactory(client, singleUse = true).createDataSource()
        source.close()
        assertThrows(InterruptedIOException::class.java) { source.open(spec()) }
        assertEquals(0, calls.get())
    }

    @Test fun nativeProxySeesRecoverySuccessAndReportsExhaustionOnlyOnce() {
        listOf(false, true).forEach { exhaust ->
            val failures = CopyOnWriteArrayList<IOException>()
            val failed = CountDownLatch(1)
            val sourceFactory = factory({ MemorySource(failAfter = 3) },
                { MemorySource(failAfter = if (exhaust) 3 else null) })
            NativeMediaProxy(sourceFactory) { failures += it; failed.countDown() }.use { proxy ->
                val local = java.net.URI(proxy.route(URI).toString())
                // HttpURLConnection transparently retries a failed idempotent GET. A raw
                // socket represents exactly one native request, including exhaustion.
                Socket(local.host, local.port).use { socket ->
                    socket.soTimeout = 3_000
                    socket.getOutputStream().write("GET ${local.rawPath} HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    val actual = socket.getInputStream().readBytes()
                    if (exhaust) {
                        assertTrue(failed.await(3, TimeUnit.SECONDS))
                        assertEquals(1, failures.size)
                        assertTrue(generateSequence<Throwable>(failures.single()) { it.cause }.any { it is StreamResetException })
                    } else {
                        val separator = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
                        val bodyStart = (0..actual.size - separator.size).first { at -> separator.indices.all { actual[at + it] == separator[it] } } + separator.size
                        assertArrayEquals(BYTES, actual.copyOfRange(bodyStart, actual.size))
                        assertTrue(failures.isEmpty())
                    }
                }
            }
        }
    }

    private fun factory(primary: () -> HttpDataSource, fallback: () -> HttpDataSource) =
        Http2RecoveryDataSource.Factory(sourceFactory(primary), sourceFactory(fallback))
    private fun sourceFactory(create: () -> HttpDataSource) = object : HttpDataSource.Factory {
        override fun createDataSource() = create()
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = this
    }
    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()) =
        DataSpec.Builder().setUri(URI).setPosition(position).setLength(length).build()
    private fun reset(code: ErrorCode = ErrorCode.PROTOCOL_ERROR) = IOException("wrapped media read", StreamResetException(code))
    private fun DataSpec.header(name: String) = httpRequestHeaders.entries.firstOrNull { it.key.equals(name, true) }?.value
    private fun readAll(source: DataSource, output: ByteArrayOutputStream = ByteArrayOutputStream()): ByteArray {
        val buffer = ByteArray(17)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) return output.toByteArray()
            output.write(buffer, 0, read)
        }
    }

    private inner class MemorySource(
        private val openError: IOException? = null,
        private val failAfter: Int? = null,
        private val readError: IOException = reset(),
        private val seen: MutableList<DataSpec> = CopyOnWriteArrayList(),
        private val transform: (Map<String, List<String>>) -> Map<String, List<String>> = { it },
        private val finalUri: Uri = URI,
        private val forceCode: Int? = null,
    ) : HttpDataSource {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        private var start = 0
        private var read = 0
        private var available = 0
        private var partial = false
        override fun open(dataSpec: DataSpec): Long {
            opens.incrementAndGet(); seen += dataSpec
            openError?.let { throw it }
            start = dataSpec.position.toInt()
            read = 0
            available = minOf(BYTES.size - start,
                if (dataSpec.length == C.LENGTH_UNSET.toLong()) Int.MAX_VALUE else dataSpec.length.toInt())
            partial = dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()
            return available.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (failAfter != null && read >= failAfter) throw readError
            if (read == available) return C.RESULT_END_OF_INPUT
            val count = minOf(3, length, available - read, failAfter?.minus(read) ?: Int.MAX_VALUE)
            BYTES.copyInto(buffer, offset, start + read, start + read + count)
            read += count
            return count
        }
        override fun getResponseHeaders(): Map<String, List<String>> = transform(mapOf(
            "Content-Type" to listOf("video/x-matroska"), "Content-Length" to listOf(available.toString()),
            "ETag" to listOf(ETAG),
        ) + if (partial) mapOf("Content-Range" to listOf("bytes $start-${start + available - 1}/${BYTES.size}")) else emptyMap())
        override fun getResponseCode() = forceCode ?: if (partial) 206 else 200
        override fun getUri() = finalUri
        override fun close() { closes.incrementAndGet() }
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun setRequestProperty(name: String, value: String) = Unit
        override fun clearRequestProperty(name: String) = Unit
        override fun clearAllRequestProperties() = Unit
    }

    companion object {
        private val RECOVERABLE_RESET_CODES = listOf(ErrorCode.PROTOCOL_ERROR, ErrorCode.INTERNAL_ERROR)
        private val URI = Uri.parse("https://fixture.invalid/video.mkv?api_key=fixture-secret")
        private const val ETAG = "\"fixture-stable\""
        private val BYTES = ByteArray(64) { (it * 31).toByte() }
    }
}
