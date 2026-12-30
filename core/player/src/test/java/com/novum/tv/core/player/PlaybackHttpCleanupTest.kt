package com.novum.tv.core.player

import android.content.Context
import android.os.Looper
import android.os.NetworkOnMainThreadException
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackHttpCleanupTest {
    @Test
    fun closingAnIdleConnectionNeverPerformsSocketCleanupOnTheMainThread() = withIdleConnection { http, socket ->
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        http.close()
        assertTrue(socket.closed.await(3, TimeUnit.SECONDS))
        assertFalse(socket.closedOnMain)
        awaitCleanup(http)
    }

    @Test
    fun switchingPlayersReleasesThePreviousIdleConnectionWithoutCrashing() = withIdleConnection { http, socket ->
        val old = PlayerEngineFactory.create(mediaHttp = http) {
            ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        }
        val replacementHttp = PlaybackHttpClient()
        val replacement = PlayerEngineFactory.create(mediaHttp = replacementHttp) {
            ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        }
        try {
            old.release()
            assertTrue(socket.closed.await(3, TimeUnit.SECONDS))
            assertFalse(socket.closedOnMain)
            awaitCleanup(http)
            assertFalse(replacementHttp.client.dispatcher.executorService.isShutdown)
            assertFalse(replacement.player.isPlaying)
            old.release()
        } finally {
            old.release()
            replacement.release()
            awaitCleanup(replacementHttp)
        }
    }

    @Test
    fun repeatedCloseRejectsLateRequestsWhileAnIdleSocketIsStillClosing() = withIdleConnection { http, socket ->
        socket.allowClose = CountDownLatch(1)
        try {
            http.close()
            assertTrue(socket.closing.await(3, TimeUnit.SECONDS))
            http.close()
            assertThrows(java.io.IOException::class.java) {
                http.client.newCall(Request.Builder().url("http://127.0.0.1:1/late").build()).execute()
            }
            assertEquals(1, socket.closeCount.get())
        } finally {
            socket.allowClose?.countDown()
        }
        assertTrue(socket.closed.await(3, TimeUnit.SECONDS))
        awaitCleanup(http)
    }

    private fun withIdleConnection(block: (PlaybackHttpClient, MainThreadGuardedSocket) -> Unit) {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("synthetic episode").build())
            server.start()
            lateinit var socket: MainThreadGuardedSocket
            val factory = object : SocketFactory() {
                override fun createSocket(): Socket = MainThreadGuardedSocket().also { socket = it }
                override fun createSocket(host: String, port: Int): Socket = error("unused overload")
                override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("unused overload")
                override fun createSocket(host: InetAddress, port: Int): Socket = error("unused overload")
                override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("unused overload")
            }
            val http = PlaybackHttpClient { socketFactory(factory) }
            val worker = Executors.newSingleThreadExecutor()
            try {
                worker.submit {
                    http.client.newCall(Request.Builder().url(server.url("/episode")).build()).execute().use {
                        assertEquals("synthetic episode", it.body.string())
                    }
                }.get(3, TimeUnit.SECONDS)
                assertEquals(1, http.client.connectionPool.idleConnectionCount())
                block(http, socket)
            } finally {
                socket.allowClose?.countDown()
                worker.submit { http.close() }.get(3, TimeUnit.SECONDS)
                worker.shutdownNow()
            }
        }
    }

    private class MainThreadGuardedSocket : Socket() {
        val closing = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeCount = AtomicInteger()
        @Volatile var closedOnMain = false
        @Volatile var allowClose: CountDownLatch? = null
        override fun close() {
            closedOnMain = Looper.myLooper() == Looper.getMainLooper()
            // Android's Conscrypt can write a TLS close_notify during close().
            // Reproduce its network policy failure without an external HTTPS service.
            if (closedOnMain) throw NetworkOnMainThreadException()
            closeCount.incrementAndGet()
            closing.countDown()
            try {
                check(allowClose?.await(3, TimeUnit.SECONDS) != false)
                super.close()
            } finally { closed.countDown() }
        }
    }

    private fun awaitCleanup(http: PlaybackHttpClient) {
        http.cleanupComplete.get(3, TimeUnit.SECONDS)
        assertTrue(http.client.dispatcher.executorService.isShutdown)
        assertEquals(0, http.client.connectionPool.connectionCount())
    }
}
