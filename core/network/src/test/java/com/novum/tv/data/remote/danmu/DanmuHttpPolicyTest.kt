package com.novum.tv.data.remote.danmu

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanmuHttpPolicyTest {
    @Test
    fun requestsAndEveryResponseAreNoStoreAndNoHttpCacheIsInstalled() {
        val status = AtomicInteger(200)
        val requests = CopyOnWriteArrayList<String?>()
        withServer { server ->
            server.createContext("/") { exchange ->
                requests += exchange.requestHeaders.getFirst("Cache-Control")
                exchange.requestBody.use { it.readBytes() }
                exchange.responseHeaders.set("Cache-Control", "public, max-age=3600")
                if (status.get() == 429) exchange.responseHeaders.set("Retry-After", "0")
                val body = "{}".toByteArray()
                exchange.sendResponseHeaders(status.get(), body.size.toLong())
                exchange.responseBody.use { it.write(body) }
                exchange.close()
            }
            val client = danmuHttpClient(SessionHolder().apply { update(session(server, "fixture-token")) })
            assertNull(client.cache)
            for ((index, code) in listOf(200, 200, 401, 403, 404, 429, 502, 503, 504).withIndex()) {
                status.set(code)
                val request = request(server, "fixture-token").let {
                    if (index == 1) it.newBuilder().post("{}".toRequestBody("application/json".toMediaType())).build() else it
                }
                client.newCall(request).execute().use { response ->
                    assertEquals(code, response.code)
                    assertEquals("private, no-store", response.header("Cache-Control"))
                    response.body?.string()
                }
            }
            assertEquals(List(9) { "no-store" }, requests.toList())
        }
    }

    @Test
    fun retryAfterBlocksAllEndpointsAndIdentityChangesWithoutExtendingTheDeadline() {
        val calls = AtomicInteger()
        var now = 1_000L
        val cooldown = DanmuCooldown { now }
        withServer { first ->
            first.createContext("/") { exchange ->
                calls.incrementAndGet()
                exchange.responseHeaders.set("Retry-After", "3")
                exchange.sendResponseHeaders(429, 2)
                exchange.responseBody.use { it.write("{}".toByteArray()) }
                exchange.close()
            }
            withServer { next ->
                next.createContext("/") { exchange ->
                    calls.incrementAndGet()
                    exchange.sendResponseHeaders(200, 2)
                    exchange.responseBody.use { it.write("{}".toByteArray()) }
                    exchange.close()
                }
                val holder = SessionHolder().apply { update(session(first, "first-token")) }
                val client = danmuHttpClient(holder, cooldown)
                client.newCall(request(first, "first-token")).execute().use {
                    assertEquals(429, it.code)
                    assertEquals("3", it.header("Retry-After"))
                }
                holder.update(session(next, "second-token"))
                for (endpoint in listOf("match", "search/anime", "bangumi/one", "comment/one")) {
                    client.newCall(request(next, "second-token", endpoint)).execute().use {
                        assertEquals(429, it.code)
                        assertEquals("3", it.header("Retry-After"))
                        assertEquals("private, no-store", it.header("Cache-Control"))
                    }
                }
                now += 2_999L
                client.newCall(request(next, "second-token")).execute().use {
                    assertEquals(429, it.code)
                    assertEquals("1", it.header("Retry-After"))
                }
                assertEquals(1, calls.get())
                now += 1L
                client.newCall(request(next, "second-token")).execute().use { assertEquals(200, it.code) }
                assertEquals(2, calls.get())
            }
        }
    }

    @Test
    fun retryAfterAcceptsZeroAndHttpDateAndUsesASafeDefaultForMissingOrInvalidValues() {
        assertEquals(0L, danmuRetryAfterSeconds("0"))
        assertEquals(12L, danmuRetryAfterSeconds(" 12 "))
        assertEquals(7L, danmuRetryAfterSeconds("Thu, 01 Jan 1970 00:00:07 GMT", 0L))
        assertEquals(0L, danmuRetryAfterSeconds("Thu, 01 Jan 1970 00:00:07 GMT", 8_000L))
        for (value in listOf(null, "", "-1", "invalid")) assertEquals(6L, danmuRetryAfterSeconds(value))
    }

    private fun request(server: HttpServer, token: String, endpoint: String = "comment/one") =
        Request.Builder().url("http://127.0.0.1:${server.address.port}/api/v1/danmu/$token/api/v2/$endpoint").build()

    private fun session(server: HttpServer, token: String) = Session(
        server = "http://127.0.0.1:${server.address.port}", token = token,
        userId = "fixture-user", userName = "Fixture", serverName = "Fixture", deviceId = "fixture-device",
    )

    private fun withServer(block: (HttpServer) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try { block(server) } finally { server.stop(0) }
    }
}
