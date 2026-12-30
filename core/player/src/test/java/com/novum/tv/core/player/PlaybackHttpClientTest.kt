package com.novum.tv.core.player

import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackHttpClientTest {
    @Test
    fun cancellationRejectsLateRequestsOnBothProtocolsBeforeAnyNetworkIo() {
        MockWebServer().use { server ->
            server.start()
            PlaybackHttpClient().use { http ->
                val request = Request.Builder().url(server.url("/fixture")).build()
                val delayed = http.client.newCall(request)
                val http1 = http.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
                val delayedHttp1 = http1.newCall(request)
                http.cancelRequests()
                listOf(delayed, delayedHttp1, http.client.newCall(request), http1.newCall(request)).forEach { call ->
                    assertThrows(IOException::class.java) { call.execute().close() }
                }
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test
    fun closeInterruptsAnActualStalledResponseBody() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("synthetic stalled media")
                .onResponseBody(SocketEffect.Stall).build())
            server.start()
            val reading = CountDownLatch(1)
            val http = PlaybackHttpClient {
                readTimeout(20, TimeUnit.SECONDS)
                retryOnConnectionFailure(false)
                eventListener(object : EventListener() {
                    override fun responseBodyStart(call: Call) { reading.countDown() }
                })
            }
            val worker = Executors.newSingleThreadExecutor()
            try {
                val read = worker.submit<Throwable?> {
                    try {
                        http.client.newCall(Request.Builder().url(server.url("/fixture")).build())
                            .execute().use { it.body.string() }
                        null
                    } catch (error: Throwable) { error }
                }
                assertTrue(reading.await(3, TimeUnit.SECONDS))
                http.close()
                http.cleanupComplete.get(3, TimeUnit.SECONDS)
                assertTrue("Cancellation must interrupt the read without waiting for its 20-second timeout",
                    read.get(3, TimeUnit.SECONDS) is IOException)
                assertEquals(1, server.requestCount)
                assertEquals(0, http.client.connectionPool.connectionCount())
                assertTrue(http.client.dispatcher.executorService.isShutdown)
            } finally {
                http.close()
                worker.shutdownNow()
            }
        }
    }

    @Test
    fun closingASingleMediaSourceDoesNotEndTheSharedPlaybackSession() {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("fixture").build()) }
            server.start()
            PlaybackHttpClient().use { http ->
                val factory = Http2RecoveryDataSource.Factory(http.client)
                val first = factory.createDataSource()
                val second = factory.createDataSource()
                val spec = DataSpec.Builder().setUri(server.url("/fixture").toString()).build()
                try {
                    first.open(spec)
                    first.close()
                    second.open(spec)
                    val buffer = ByteArray(7)
                    assertEquals(7, second.read(buffer, 0, buffer.size))
                    assertEquals("fixture", buffer.toString(Charsets.UTF_8))
                    assertFalse(http.client.dispatcher.executorService.isShutdown)
                    assertEquals(2, server.requestCount)
                } finally {
                    first.close()
                    second.close()
                }
            }
        }
    }

    @Test
    fun activeRequestsKeepTheirProtectionInterceptorsAndClosedRequestsNeverReachThem() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("fixture").build())
            server.start()
            val intercepted = AtomicInteger()
            PlaybackHttpClient {
                addInterceptor { chain ->
                    intercepted.incrementAndGet()
                    chain.proceed(chain.request().newBuilder().header("X-Fixture-Guard", "preserved").build())
                }
            }.use { http ->
                val request = Request.Builder().url(server.url("/fixture")).build()
                http.client.newCall(request).execute().use { assertEquals("fixture", it.body.string()) }
                assertEquals("preserved", requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)).headers["X-Fixture-Guard"])
                http.cancelRequests()
                assertThrows(IOException::class.java) { http.client.newCall(request).execute().close() }
                assertEquals(1, intercepted.get())
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun repeatedCloseDisposesConnectionsSharedByTheHttp1Fallback() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("fixture").build())
            server.start()
            val http = PlaybackHttpClient()
            val fallback = http.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
            try {
                fallback.newCall(Request.Builder().url(server.url("/fixture")).build()).execute().use {
                    assertEquals("fixture", it.body.string())
                }
                assertEquals(1, http.client.connectionPool.idleConnectionCount())
                http.close()
                http.close()
                http.cleanupComplete.get(3, TimeUnit.SECONDS)
                assertEquals(0, fallback.connectionPool.connectionCount())
                assertTrue(fallback.dispatcher.executorService.isShutdown)
            } finally { http.close() }
        }
    }
}
