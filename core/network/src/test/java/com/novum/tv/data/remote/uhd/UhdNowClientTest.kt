package com.novum.tv.data.remote.uhd

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import java.io.IOException
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** HTTP requests are executed through OkHttp with an in-process mock exchange. */
class UhdNowClientTest {
    @Test fun consumedCodeIsNeverAutomaticallyReplayedAfterRetryableServiceError() = runBlocking {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls.incrementAndGet()
            exchange.requestBody.use { it.readBytes() }
            exchange.responseHeaders.set("Retry-After", "0")
            exchange.sendResponseHeaders(503, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
            exchange.close()
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val sessions = SessionHolder().apply { allowLoginCleartextOrigin(origin) }
            val client = UhdNowClient(Json, sessions)
            val error = runCatching { client.loginWithCode(origin, "00123456") }.exceptionOrNull()
            assertEquals(503, (error as UhdHttpException).status)
            assertEquals(1, calls.get())
        } finally { server.stop(0) }
    }

    @Test fun nativeLoginPreservesZeroCodeAndNeverUsesEmbyAuthentication() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(requests) { """{"ok":true,"data":{"token":"new-session","expires_at":"2027-01-01T00:00:00Z"}}""" }
        val login = client.loginWithCode("https://access.example", "00123456")
        assertEquals("new-session", login.token)
        val request = requests.single()
        assertEquals("/api/v1/stream/login/code", request.url.encodedPath)
        assertNull(request.header("Authorization"))
        assertNull(request.header("X-Emby-Token"))
        assertNull(request.header("X-Emby-Authorization"))
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertEquals("00123456", Json.parseToJsonElement(body).jsonObject["code"]!!.jsonPrimitive.content)
        assertFalse(login.toString().contains(login.token))
    }

    @Test fun calendarUsesRawAuthorizationAndPassesTheAccountLibraryMode() = runBlocking {
        for (mode in listOf("normal", "anime")) {
            val requests = CopyOnWriteArrayList<Request>()
            val client = client(requests) { request ->
                if (request.url.encodedPath.endsWith("/calendar/days")) """{"ok":true,"data":[]}"""
                else """{"ok":true,"data":{"items":[]}}"""
            }
            val identity = client.identity("https://access.example", "fixture-credential")
            client.calendarItems(7, mode, identity)
            val request = requests.single()
            assertEquals("fixture-credential", request.header("Authorization"))
            assertNull(request.header("X-Emby-Token"))
            assertEquals("7", request.url.queryParameter("weekday"))
            assertEquals(mode, request.url.queryParameter("mode"))
            assertEquals("no-store", request.header("Cache-Control"))
            assertFalse(request.url.toString().contains("fixture-credential"))

            requests.clear()
            client.calendarDays(mode, identity)
            assertEquals(mode, requests.single().url.queryParameter("mode"))
        }
    }

    @Test fun httpErrorsPreserveStatusAndCooldownWithoutCredentialInException() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                .header("Retry-After", "6").body("{\"ok\":false,\"msg\":\"untrusted\"}".toResponseBody()).build()
        }.build()
        val client = UhdNowClient(Json, SessionHolder(), http)
        val error = runCatching { client.traffic(client.identity("https://access.example", "fixture-private")) }.exceptionOrNull()
        assertTrue(error is UhdHttpException)
        error as UhdHttpException
        assertEquals(429, error.status)
        assertEquals(6L, error.retryAfterSeconds)
        assertFalse(error.toString().contains("fixture-private"))
        assertFalse(error.toString().contains("access.example"))
    }

    @Test fun nativeIdsRoundTripUnicodeAndDelimitersWithoutGuessingEmbyIds() {
        val raw = "01ABC/unsafe?fragment#中文"
        val encoded = UhdMediaId.encode("tv", raw)
        assertEquals(raw, UhdMediaId.decode(encoded)?.rawId)
        assertEquals("tv", UhdMediaId.decode(encoded)?.kind)
        assertFalse(encoded.contains('/'))
        assertNull(UhdMediaId.decode(raw))
        assertNull(UhdMediaId.decode("uhd.tv.YR")) // non-canonical trailing bits
        assertNull(UhdMediaId.decode("uhd.unknown.YQ"))
    }

    @Test fun cancelledCoroutineCancelsTheUnderlyingHttpCall() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            if (chain.call().isCanceled()) cancelled.countDown()
            throw IOException("fixture cancelled")
        }.build()
        val client = UhdNowClient(Json, SessionHolder(), http)
        val job = launch(Dispatchers.Default) { client.traffic(client.identity("https://access.example", "fixture")) }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
        } finally { job.cancel() }
    }

    @Test fun capturedIdentityIsNotReusedAfterAccountSwitch() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val sessions = SessionHolder().apply { update(Session("https://access.example", "old-fixture", "", "", "", "device", ServiceKind.UhdNow)) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            error("A stale account must never reach HTTP")
        }.build()
        val client = UhdNowClient(Json, sessions, http)
        val identity = client.capture()
        sessions.update(Session("https://access.example", "new-fixture", "", "", "", "device", ServiceKind.UhdNow))
        val error = runCatching { client.traffic(identity) }.exceptionOrNull()
        assertEquals(401, (error as UhdHttpException).status)
        assertTrue(requests.isEmpty())
    }

    @Test fun resourceResolverRejectsCrossOriginAndNeverAddsCredentials() {
        assertEquals("https://delivery.example/play/video/a", UhdNowClient.resolveResource("https://delivery.example", "/play/video/a"))
        assertNull(UhdNowClient.resolveResource("https://delivery.example", "https://other.example/play/a"))
        assertNull(UhdNowClient.resolveResource("https://delivery.example", "http://delivery.example/play/a"))
        assertNull(UhdNowClient.resolveResource("https://delivery.example", "https://user:pass@delivery.example/play/a"))
        assertEquals("a%2Fb%3F", UhdNowClient.segment("a/b?"))
    }

    private fun client(requests: MutableList<Request>, response: (Request) -> String): UhdNowClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response(request).toResponseBody("application/json".toMediaType())).build()
        }.build()
        return UhdNowClient(Json, SessionHolder(), http)
    }
}
