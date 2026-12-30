package com.novum.tv.core.player

import android.content.Context
import android.os.StrictMode
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android TLS sockets and strict main-thread policy, using only loopback fixture bytes. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackHttpsReleaseTest {
    @Test
    fun tenEpisodeReplacementsCloseIdleTlsConnectionsOffTheMainThread() = withHttps { server, tls ->
        repeat(10) { index ->
            server.enqueue(MockResponse.Builder().body("synthetic episode $index").build())
            val http = client(tls)
            val engine = onMain { newEngine(http) }
            try {
                http.client.newCall(Request.Builder().url(server.url("/episode/$index")).build()).execute().use {
                    assertEquals("synthetic episode $index", it.body.string())
                }
                assertEquals(1, http.client.connectionPool.idleConnectionCount())
                onMain { engine.release() }
                assertClosed(http)
                onMain { engine.release() }
            } finally {
                onMain { engine.release() }
                assertClosed(http)
            }
        }
        assertEquals(10, server.requestCount)
    }

    @Test
    fun releasingAPlayerInterruptsAStalledTlsBodyWithoutAThreadPolicyViolation() =
        releaseStalledTlsBody(listOf(Protocol.HTTP_1_1))

    @Test
    fun releasingAPlayerInterruptsAStalledHttp2BodyWithoutAThreadPolicyViolation() =
        releaseStalledTlsBody(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))

    private fun releaseStalledTlsBody(protocols: List<Protocol>) = withHttps(protocols) { server, tls ->
        server.enqueue(MockResponse.Builder().body("synthetic stalled episode").onResponseBody(SocketEffect.Stall).build())
        val reading = CountDownLatch(1)
        val http = PlaybackHttpClient {
            sslSocketFactory(tls.sslSocketFactory(), tls.trustManager)
            protocols(protocols)
            readTimeout(20, TimeUnit.SECONDS)
            retryOnConnectionFailure(false)
            eventListener(object : EventListener() {
                override fun responseBodyStart(call: Call) { reading.countDown() }
            })
        }
        val engine = onMain { newEngine(http) }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<Throwable?> {
                try {
                    http.client.newCall(Request.Builder().url(server.url("/stalled")).build()).execute().use {
                        assertEquals(protocols.first(), it.protocol)
                        it.body.string()
                    }
                    null
                } catch (error: Throwable) { error }
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            onMain { engine.release() }
            assertTrue(result.get(5, TimeUnit.SECONDS) is IOException)
            assertClosed(http)
        } finally {
            onMain { engine.release() }
            assertClosed(http)
            worker.shutdownNow()
        }
    }

    @Test
    fun failedReplacementPreservesTheOriginalFailureAndCleansUpItsIdleTlsSocket() = withHttps { server, tls ->
        server.enqueue(MockResponse.Builder().body("fixture").build())
        val http = client(tls)
        try {
            http.client.newCall(Request.Builder().url(server.url("/construction")).build()).execute().use { it.body.string() }
            val failure = IllegalStateException("fixture construction failure")
            val caught = runCatching { onMain { PlayerEngineFactory.create(http) { throw failure } } }.exceptionOrNull()
            assertSame(failure, caught)
            assertClosed(http)
        } finally { http.close(); assertClosed(http) }
    }

    private fun newEngine(http: PlaybackHttpClient) = PlayerEngineFactory.create(http) {
        ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
    }

    private fun client(tls: HandshakeCertificates) = PlaybackHttpClient {
        sslSocketFactory(tls.sslSocketFactory(), tls.trustManager)
        protocols(listOf(Protocol.HTTP_1_1))
    }

    private fun assertClosed(http: PlaybackHttpClient) {
        http.cleanupComplete.get(5, TimeUnit.SECONDS)
        assertEquals(0, http.client.connectionPool.connectionCount())
        assertTrue(http.client.dispatcher.executorService.isShutdown)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val previous = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyDeathOnNetwork().build())
                result = runCatching(block)
            } finally { StrictMode.setThreadPolicy(previous) }
        }
        return requireNotNull(result).getOrThrow()
    }

    private fun withHttps(
        protocols: List<Protocol> = listOf(Protocol.HTTP_1_1),
        block: (MockWebServer, HandshakeCertificates) -> Unit,
    ) {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory())
            server.protocols = protocols
            server.start()
            block(server, clientTls)
        }
    }
}
