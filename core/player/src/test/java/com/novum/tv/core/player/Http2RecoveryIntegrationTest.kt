package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import com.novum.tv.data.remote.emby.PlanMediaUrlReuse
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.emby.addEmbySessionAuthentication
import com.novum.tv.data.remote.emby.addPlanMediaUrlReuse
import com.novum.tv.data.session.Session
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.internal.http2.ErrorCode
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.BufferedSink
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual TLS/ALPN and HTTP/2 RST_STREAM; no production credentials or remote media. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Http2RecoveryIntegrationTest {
    @Test fun closeCancelsARealOpenSkippingBytesAfterAServerIgnoresRange() {
        MockWebServer().use { server ->
            // This deliberately ignores the requested Range. Media3 must skip past the
            // streamed first half while the server stalls before the requested position.
            server.enqueue(response().body(Buffer().write(BYTES)).onResponseBody(SocketEffect.Stall).build())
            server.start()
            val readingBody = CountDownLatch(1)
            val client = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false)
                .eventListener(object : EventListener() {
                    override fun responseBodyStart(call: Call) { readingBody.countDown() }
                }).build()
            val source = Http2RecoveryDataSource.Factory(client).createDataSource()
            val worker = Executors.newSingleThreadExecutor()
            val openingThread = AtomicReference<Thread>()
            try {
                val open = worker.submit<Throwable?> {
                    openingThread.set(Thread.currentThread())
                    try {
                        source.open(DataSpec.Builder().setUri(server.url("/video.mkv").toString())
                            .setPosition(BYTES.size / 2L + 4_096L).build())
                        null
                    } catch (error: Throwable) { error }
                }
                assertTrue(readingBody.await(3, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                var skipping = false
                while (!skipping && System.nanoTime() < deadline) {
                    skipping = openingThread.get().stackTrace.any {
                        it.className == "androidx.media3.datasource.okhttp.OkHttpDataSource" && it.methodName == "skipFully"
                    }
                    if (!skipping) Thread.sleep(5)
                }
                assertTrue("The real open must enter Media3's skipFully", skipping)
                source.close()
                assertTrue("Cancellation of an opening socket remains an I/O failure", open.get(3, TimeUnit.SECONDS) is IOException)
                assertEquals(1, server.requestCount)
                assertEquals("bytes=${BYTES.size / 2L + 4_096L}-", requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)).headers["Range"])
            } finally {
                source.close(); worker.shutdownNow(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun aRealOkHttpBodyReadIsCancelledWithoutStartingAnotherRequest() {
        MockWebServer().use { server ->
            server.enqueue(response().body(Buffer().write(BYTES)).onResponseBody(SocketEffect.Stall).build())
            server.start()
            val client = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
            val source = Http2RecoveryDataSource.Factory(client).createDataSource()
            val worker = Executors.newSingleThreadExecutor()
            val enteringBlockedRead = CountDownLatch(1)
            try {
                source.open(DataSpec.Builder().setUri(server.url("/video.mkv").toString()).build())
                val read = worker.submit<Throwable?> {
                    try {
                        val buffer = ByteArray(4_096)
                        var received = 0
                        while (received < BYTES.size / 2) {
                            val count = source.read(buffer, 0, buffer.size)
                            check(count > 0)
                            received += count
                        }
                        enteringBlockedRead.countDown()
                        source.read(buffer, 0, buffer.size)
                        null
                    } catch (error: Throwable) { error }
                }
                assertTrue(enteringBlockedRead.await(3, TimeUnit.SECONDS))
                source.close()
                assertTrue("A cancelled real socket read remains an I/O failure", read.get(3, TimeUnit.SECONDS) is IOException)
                assertEquals(1, server.requestCount)
            } finally {
                source.close(); worker.shutdownNow(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun realHttpStatusFailuresRetainTheirResponseMetadata() {
        listOf(401, 403).forEach { status ->
            MockWebServer().use { server ->
                server.enqueue(MockResponse.Builder().code(status).setHeader("X-Fixture-Error", "preserved").body("denied").build())
                server.start()
                val client = OkHttpClient.Builder().readTimeout(3, TimeUnit.SECONDS).build()
                val source = Http2RecoveryDataSource.Factory(client).createDataSource()
                val url = server.url("/video.mkv")
                try {
                    assertThrows(IOException::class.java) { source.open(DataSpec.Builder().setUri(url.toString()).build()) }
                    assertEquals(status, source.responseCode)
                    assertEquals(Uri.parse(url.toString()), source.uri)
                    assertEquals("preserved", mediaHeader(source.responseHeaders, "X-Fixture-Error"))
                    assertEquals(1, server.requestCount)
                } finally { source.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow() }
            }
        }
    }

    @Test fun aRealHttp2BodyResetResumesWithHttp1AndPreservesProtectedHeaders() =
        verifyRealHttp2BodyResetRecovery(ErrorCode.PROTOCOL_ERROR)

    @Test fun aRealHttp2InternalErrorResumesWithHttp1AndPreservesProtectedHeaders() =
        verifyRealHttp2BodyResetRecovery(ErrorCode.INTERNAL_ERROR)

    private fun verifyRealHttp2BodyResetRecovery(resetCode: ErrorCode) {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory())
            val receivedPrefix = CountDownLatch(1)
            val requests = CopyOnWriteArrayList<RecordedRequest>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    if (request.version == "HTTP/2") {
                        return response().body(object : MockResponseBody {
                            override val contentLength = BYTES.size.toLong()
                            override fun writeTo(sink: BufferedSink) {
                                sink.write(BYTES, 0, 4_096)
                                sink.flush()
                                check(receivedPrefix.await(5, TimeUnit.SECONDS))
                                sink.write(BYTES, 4_096, BYTES.size - 4_096)
                            }
                        }).onResponseBody(SocketEffect.CloseStream(resetCode.httpCode)).build()
                    }
                    val start = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                    return response().code(if (start == 0) 200 else 206)
                        .apply { if (start > 0) setHeader("Content-Range", "bytes $start-${BYTES.lastIndex}/${BYTES.size}") }
                        .body(Buffer().write(BYTES, start, BYTES.size - start)).build()
                }
            }
            server.start()
            val holder = SessionHolder().apply { update(Session(server.url("/").toString(), "fixture-token", "fixture-user", "Fixture", "", "fixture-device")) }
            val route = PlanMediaUrlReuse(holder).apply { activate(Any(), server.url("/video.mkv").toString()) }
            val client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                .connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false)
                .addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder).addPlanMediaUrlReuse(route).build()
            val source = Http2RecoveryDataSource.Factory(client).createDataSource()
            try {
                source.open(DataSpec.Builder().setUri(server.url("/video.mkv").toString())
                    .setHttpRequestHeaders(mapOf("X-Fixture" to "preserved")).build())
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4_096)
                val first = source.read(buffer, 0, buffer.size)
                assertTrue("A prefix is delivered before the server resets the stream", first > 0)
                output.write(buffer, 0, first)
                receivedPrefix.countDown()
                while (true) {
                    val read = source.read(buffer, 0, buffer.size)
                    if (read == C.RESULT_END_OF_INPUT) break
                    output.write(buffer, 0, read)
                }
                assertArrayEquals(BYTES, output.toByteArray())
                assertEquals(listOf("HTTP/2", "HTTP/1.1"), requests.map { it.version })
                assertTrue(requests[1].headers["Range"]!!.startsWith("bytes="))
                assertEquals(ETAG, requests[1].headers["If-Match"])
                assertTrue(requests.all { it.headers["X-Emby-Token"] == "fixture-token" && it.headers["X-Fixture"] == "preserved" })
                assertEquals("The supplied client is unchanged", listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), client.protocols)
            } finally { receivedPrefix.countDown(); source.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow() }
        }
    }

    @Test fun fallbackStillStripsCredentialsOnCrossOriginRedirectsAndRejectsHttpDowngrade() {
        listOf("https", "consented_http", "denied_http").forEach { targetMode ->
            val downgrade = targetMode != "https"
            val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            val tls = HandshakeCertificates.Builder().heldCertificate(certificate).addTrustedCertificate(certificate.certificate).build()
            MockWebServer().use { target ->
                if (!downgrade) target.useHttps(tls.sslSocketFactory())
                target.enqueue(response().body(Buffer().write(BYTES)).build())
                target.start()
                MockWebServer().use { parent ->
                    parent.useHttps(tls.sslSocketFactory())
                    parent.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseStream(ErrorCode.PROTOCOL_ERROR.httpCode)).build())
                    parent.enqueue(MockResponse.Builder().code(302).setHeader("Location", target.url("/video.mkv").toString()).build())
                    parent.start()
                    val holder = SessionHolder().apply {
                        update(Session(parent.url("/").toString(), "fixture-token", "fixture-user", "Fixture", "", "fixture-device"))
                        // The media HTTPS guard must still refuse downgrade even with HTTP consent.
                        if (targetMode == "consented_http") setPinnedLineCleartextPermission(target.url("/").toString(), playbackPrefsNamespace(), true)
                    }
                    val route = PlanMediaUrlReuse(holder).apply { activate(Any(), parent.url("/video.mkv").toString()) }
                    val client = OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager)
                        .readTimeout(3, TimeUnit.SECONDS).retryOnConnectionFailure(false)
                        .addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder).addPlanMediaUrlReuse(route).build()
                    val source = Http2RecoveryDataSource.Factory(client).createDataSource()
                    try {
                        val request = DataSpec.Builder().setUri(parent.url("/video.mkv").toString())
                            .setHttpRequestHeaders(mapOf("Authorization" to "fixture-auth", "Cookie" to "fixture-cookie")).build()
                        if (downgrade) {
                            assertThrows(IOException::class.java) { source.open(request) }
                            assertEquals(0, target.requestCount)
                        } else {
                            assertEquals(BYTES.size.toLong(), source.open(request))
                            val captured = requireNotNull(target.takeRequest(3, TimeUnit.SECONDS))
                            assertEquals("HTTP/1.1", captured.version)
                            listOf("X-Emby-Token", "Authorization", "Cookie").forEach { assertNull(captured.headers[it]) }
                        }
                        assertEquals("HTTP/2", requireNotNull(parent.takeRequest(3, TimeUnit.SECONDS)).version)
                        val retry = requireNotNull(parent.takeRequest(3, TimeUnit.SECONDS))
                        assertEquals("HTTP/1.1", retry.version)
                        assertEquals("fixture-token", retry.headers["X-Emby-Token"])
                    } finally { source.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow() }
                }
            }
        }
    }

    private fun response() = MockResponse.Builder().setHeader("Content-Type", "video/x-matroska").setHeader("ETag", ETAG)
    companion object {
        private const val ETAG = "\"stable-integration-fixture\""
        private val BYTES = ByteArray(65_536) { (it * 37).toByte() }
    }
}
