package com.novum.tv.core.player

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.TimeUnit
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
class PlayerEngineResourcesTest {
    @Test
    fun releasingAnEngineDisposesItsPrivateHttpResources() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("synthetic media").build())
            server.start()
            val http = PlaybackHttpClient()
            val client = http.client
            val engine = PlayerEngineFactory.create(
                mediaHttp = http,
                createMedia3 = { ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build() },
            )
            try {
                client.newCall(Request.Builder().url(server.url("/fixture")).build()).execute().use {
                    assertEquals("synthetic media", it.body.string())
                }
                assertEquals(1, client.connectionPool.idleConnectionCount())
                engine.release()
                http.cleanupComplete.get(3, TimeUnit.SECONDS)
                assertEquals("An exited playback must not retain its private keep-alive socket",
                    0, client.connectionPool.connectionCount())
                assertTrue(client.dispatcher.executorService.isShutdown)
                assertEquals(EngineRuntimeStats.EMPTY, engine.runtimeStats())
                engine.release()
            } finally {
                engine.release()
                http.cleanupComplete.get(3, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun constructionFailureStillClosesTheAllocatedHttpClient() {
        val http = PlaybackHttpClient()
        val failure = IllegalStateException("synthetic construction failure")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            PlayerEngineFactory.create(mediaHttp = http, createMedia3 = { throw failure })
        })
        http.cleanupComplete.get(3, TimeUnit.SECONDS)
        assertTrue(http.client.dispatcher.executorService.isShutdown)
        assertEquals(0, http.client.connectionPool.connectionCount())
    }

    @Test
    fun releasingThePreviousEngineDoesNotCloseItsReplacement() {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse.Builder().body("fixture").build()) }
            server.start()
            val firstHttp = PlaybackHttpClient()
            val secondHttp = PlaybackHttpClient()
            val first = PlayerEngineFactory.create(mediaHttp = firstHttp) {
                ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
            }
            val second = PlayerEngineFactory.create(mediaHttp = secondHttp) {
                ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
            }
            val request = Request.Builder().url(server.url("/fixture")).build()
            try {
                listOf(firstHttp, secondHttp).forEach { http ->
                    http.client.newCall(request).execute().use { assertEquals("fixture", it.body.string()) }
                }
                first.release()
                firstHttp.cleanupComplete.get(3, TimeUnit.SECONDS)
                assertEquals(0, firstHttp.client.connectionPool.connectionCount())
                assertEquals(1, secondHttp.client.connectionPool.idleConnectionCount())
                assertFalse(secondHttp.client.dispatcher.executorService.isShutdown)
                secondHttp.client.newCall(request).execute().use { assertEquals("fixture", it.body.string()) }
                assertEquals(3, server.requestCount)
            } finally {
                first.release()
                second.release()
                firstHttp.cleanupComplete.get(3, TimeUnit.SECONDS)
                secondHttp.cleanupComplete.get(3, TimeUnit.SECONDS)
            }
        }
    }
}
