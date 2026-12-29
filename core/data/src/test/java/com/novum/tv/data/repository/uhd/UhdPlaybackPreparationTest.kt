package com.novum.tv.data.repository.uhd

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopNovumLogger
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UhdPlaybackPreparationTest {
    @Test
    fun assetsStartBeforeTheDeliveryDomainHasReturned() = runBlocking {
        val resolving = CountDownLatch(1)
        val assetsStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        Fixture { request, _ ->
            when {
                request.isResolve() -> { resolving.countDown(); check(release.await(5, TimeUnit.SECONDS)); delivery() }
                request.isAssets() -> { assetsStarted.countDown(); assets() }
                else -> directory()
            }
        }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM, startPositionMs = 17_000L) }
            try {
                assertTrue(resolving.await(3, TimeUnit.SECONDS))
                assertTrue("The resource list must load while domain resolution is still pending",
                    assetsStarted.await(1, TimeUnit.SECONDS))
                assertFalse(pending.isCompleted)
                release.countDown()
                val plan = (withTimeout(5_000) { pending.await() } as NovumResult.Success).value
                assertEquals("https://delivery.example/play/video/one", plan.url)
                assertEquals(17_000L, plan.startPositionMs)
                assertEquals("asset-one", plan.mediaSourceId)
                assertTrue(fixture.requests.all { it.header("Authorization") == "fixture-token" })
                assertEquals(3, fixture.requests.size)
            } finally {
                release.countDown()
                pending.cancelAndJoin()
            }
        }
    }

    @Test
    fun aLoadedDomainStillWaitsForTheMatchingAssetResponse() = runBlocking {
        val assetsStarted = CountDownLatch(1)
        val resolved = CountDownLatch(1)
        val release = CountDownLatch(1)
        Fixture { request, _ -> when {
            request.isResolve() -> { resolved.countDown(); delivery() }
            request.isAssets() -> { assetsStarted.countDown(); await(release); assets() }
            else -> directory()
        } }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM) }
            try {
                assertTrue(assetsStarted.await(3, TimeUnit.SECONDS))
                assertTrue(resolved.await(3, TimeUnit.SECONDS))
                assertFalse(pending.isCompleted)
                release.countDown()
                assertTrue(withTimeout(5_000) { pending.await() } is NovumResult.Success)
                assertEquals(3, fixture.requests.size)
            } finally { release.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test
    fun cancellingPlaybackCancelsBothPendingHttpCalls() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        Fixture { request, _ -> when {
            request.isResolve() || request.isAssets() -> { started.countDown(); await(release);
                if (request.isResolve()) delivery() else assets() }
            else -> directory()
        } }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM) }
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS))
                pending.cancelAndJoin()
                assertTrue(pending.isCancelled)
                val retired = fixture.calls.filter { it.request().isAssets() || it.request().isResolve() }
                assertEquals(2, retired.size)
                assertTrue(retired.all { it.isCanceled() })
            } finally { release.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test
    fun anAssetNotFoundDoesNotRediscoverTheAccessLines() = runBlocking {
        Fixture { request, _ -> when {
            request.isResolve() -> delivery()
            request.isAssets() -> Reply("{}", 404)
            else -> directory()
        } }.use { fixture ->
            val result = withTimeout(5_000) { fixture.playback.plan(ITEM) }
            assertTrue((result as NovumResult.Failure).error is NovumError.NotFound)
            assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/domains") })
            assertEquals(1, fixture.requests.count { it.isResolve() })
            assertEquals(1, fixture.requests.count { it.isAssets() })
        }
    }

    @Test
    fun aMissingDomainCancelsItsAssetsAndRetriesWithAFreshMatchingSource() = runBlocking {
        val discovery = AtomicInteger()
        val firstAssetStarted = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        Fixture { request, _ -> when {
            request.url.encodedPath.endsWith("/domains") -> {
                if (discovery.incrementAndGet() == 1) directory("old")
                else directory("new", "https://new-access.example")
            }
            request.url.encodedPath.endsWith("/old/resolve") -> { await(firstAssetStarted); Reply("{}", 404) }
            request.isResolve() -> delivery("https://new-delivery.example")
            request.isAssets() && request.url.host == "access.example" -> {
                firstAssetStarted.countDown(); await(releaseOld); assets("old-asset", "old")
            }
            request.isAssets() -> assets("new-asset", "new")
            else -> error("Unexpected fixture request")
        } }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM, startPositionMs = 22_000L) }
            try {
                val result = withTimeout(5_000) { pending.await() } as NovumResult.Success
                assertEquals("new-asset", result.value.mediaSourceId)
                assertEquals("https://new-delivery.example/play/video/new", result.value.url)
                assertEquals("https://new-access.example", result.value.lineBaseUrl)
                assertEquals(22_000L, result.value.startPositionMs)
                assertEquals(2, discovery.get())
                assertTrue(fixture.calls.single { it.request().isAssets() && it.request().url.host == "access.example" }.isCanceled())
                assertEquals(2, fixture.requests.count { it.isAssets() })
                assertTrue(fixture.requests.all { it.header("Authorization") == "fixture-token" })
            } finally { releaseOld.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test
    fun aSecondMissingDomainIsReturnedWithoutAnUnboundedRetry() = runBlocking {
        Fixture { request, _ -> when {
            request.isResolve() -> Reply("{}", 404)
            request.isAssets() -> assets()
            else -> directory()
        } }.use { fixture ->
            val result = withTimeout(5_000) { fixture.playback.plan(ITEM) }
            assertTrue((result as NovumResult.Failure).error is NovumError.NotFound)
            assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/domains") })
            assertEquals(2, fixture.requests.count { it.isResolve() })
        }
    }

    @Test
    fun anAccountSwitchDiscardsBothResponsesWithoutUsingTheNewCredentials() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        Fixture { request, _ -> when {
            request.isResolve() || request.isAssets() -> { started.countDown(); await(release);
                if (request.isResolve()) delivery() else assets() }
            else -> directory()
        } }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM) }
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS))
                fixture.sessions.update(Session("https://next.example", "next-token", "", "", "", "device", ServiceKind.UhdNow))
                release.countDown()
                val result = withTimeout(5_000) { pending.await() } as NovumResult.Failure
                assertTrue(result.error is NovumError.Unauthorized)
                assertTrue(fixture.requests.none { it.url.host == "next.example" })
                assertTrue(fixture.requests.all { it.header("Authorization") == "fixture-token" })
                assertEquals(3, fixture.requests.size)
            } finally { release.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test
    fun forbiddenResolutionCancelsTheOtherReadWithoutRetrying() = runBlocking {
        val assetStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        Fixture { request, _ -> when {
            request.isResolve() -> { await(assetStarted); Reply("{}", 403) }
            request.isAssets() -> { assetStarted.countDown(); await(release); assets() }
            else -> directory()
        } }.use { fixture ->
            val pending = async(Dispatchers.Default) { fixture.playback.plan(ITEM) }
            try {
                val result = withTimeout(5_000) { pending.await() } as NovumResult.Failure
                assertEquals(403, (result.error as NovumError.Server).code)
                assertTrue(fixture.calls.single { it.request().isAssets() }.isCanceled())
                assertEquals(1, fixture.requests.count { it.isResolve() })
                assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/domains") })
            } finally { release.countDown(); pending.cancelAndJoin() }
        }
    }

    private class Fixture(exchange: (Request, Call) -> Reply) : Closeable {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-token", "", "", "", "device", ServiceKind.UhdNow))
        }
        val requests = CopyOnWriteArrayList<Request>()
        val calls = CopyOnWriteArrayList<Call>()
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            calls += chain.call()
            val reply = exchange(request, chain.call())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(reply.status).message("fixture")
                .body(("{\"ok\":" + (reply.status == 200) + ",\"data\":" + reply.body + "}")
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        private val client = UhdNowClient(Json, sessions, http)
        private val dispatchers = object : DispatcherProvider {
            override val io = Dispatchers.IO
            override val main = Dispatchers.Default
            override val default = Dispatchers.Default
        }
        private val lines = LineProbe(object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("No Emby request in a native playback plan")
        }, sessions, NoopNovumLogger, client)
        val playback = UhdPlaybackRepository(client, sessions, FakeSettingsRepository(), dispatchers, lines)
        override fun close() {
            http.dispatcher.cancelAll()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdownNow()
        }
    }

    private data class Reply(val body: String, val status: Int = 200)

    companion object {
        private val ITEM = UhdMediaId.encode("movie", "movie-raw")
        private fun await(latch: CountDownLatch) {
            if (!latch.await(6, TimeUnit.SECONDS)) throw IOException("Fixture response gate timed out")
        }
        private fun Request.isResolve() = url.encodedPath.endsWith("/resolve")
        private fun Request.isAssets() = url.encodedPath.endsWith("/assets")
        private fun directory(id: String = "line", origin: String = "https://access.example") =
            Reply("""[{"id":"$id","domain":"$origin","name":"Fixture","sort_order":0}]""")
        private fun delivery(origin: String = "https://delivery.example") = Reply("""{"domain":"$origin"}""")
        private fun assets(id: String = "asset-one", path: String = "one") = Reply("""{"videos":[{"asset_id":"$id","media_id":"movie-raw","play_url":"/play/video/$path","duration":120,"audio_tracks":[],"subtitle_tracks":[]}],"subtitles":[]}""")
    }
}
