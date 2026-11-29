package com.novum.tv.data.remote.emby

import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class PlanMediaUrlReuseTest {
    @Test
    fun confirmedRouteReusesExactSignedUrlAndKeepsRangesWithoutForeignCredentials() {
        listOf(true, false).forEach { reuseBeforeAuthentication ->
            RouteServer().use { child ->
                RouteServer().use { parent ->
                    parent.redirect = child.url + "/movie?signature=a%2Fb%2Bz&expires=9999999999"
                    val holder = holder(parent.url, child.url)
                    val reuse = PlanMediaUrlReuse(holder)
                    reuse.activate(Any(), parent.url + "/parent")
                    val builder = OkHttpClient.Builder()
                    if (reuseBeforeAuthentication) builder.addPlanMediaUrlReuse(reuse)
                    builder.addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder)
                    if (!reuseBeforeAuthentication) builder.addPlanMediaUrlReuse(reuse)
                    val client = builder.build()
                    listOf("bytes=0-31", "bytes=64-95").forEach { range ->
                        client.newCall(Request.Builder().url(parent.url + "/parent")
                            .header("Range", range).header("Authorization", "fixture-auth")
                            .header("Cookie", "fixture-cookie").build()).execute().use {
                            assertEquals(206, it.code)
                        }
                    }
                    assertEquals(1, parent.requests.size)
                    assertEquals(listOf("bytes=0-31", "bytes=64-95"), child.requests.map { it.range })
                    assertTrue(child.requests.all { it.query == "signature=a%2Fb%2Bz&expires=9999999999" })
                    assertTrue(child.requests.all { it.token == null && it.authorization == null && it.cookie == null })
                    assertEquals("fixture-token", parent.requests.single().token)
                    assertEquals(MediaRouteStatus(true, child.url, true), reuse.status.value)
                }
            }
        }
    }

    @Test
    fun expiredChild403ReResolvesParentOnceAndKeepsTheOriginalRange() {
        RouteServer().use { child ->
            RouteServer().use { parent ->
                parent.redirect = child.url + "/movie?signature=first"
                val holder = holder(parent.url, child.url)
                val reuse = PlanMediaUrlReuse(holder)
                reuse.activate(Any(), parent.url + "/parent")
                val client = client(holder, reuse)
                get(client, parent.url + "/parent")
                child.expiredSignature = "signature=first"
                parent.redirect = child.url + "/movie?signature=renewed"
                get(client, parent.url + "/parent")
                assertEquals(2, parent.requests.size)
                assertEquals(listOf("signature=first", "signature=first", "signature=renewed"), child.requests.map { it.query })
                assertTrue(child.requests.all { it.range == "bytes=0-31" })
                assertFalse(reuse.status.value.reused)
            }
        }
    }

    @Test
    fun foreignParentCannotAcquireLoginOriginCredentialsThroughRedirectOrCachedSubstitution() {
        listOf(true, false).forEach { reuseBeforeAuthentication ->
            RouteServer().use { loginOrigin ->
                RouteServer().use { parent ->
                    parent.redirect = loginOrigin.url + "/movie?signature=fixture"
                    val holder = holder(loginOrigin.url, parent.url)
                    val reuse = PlanMediaUrlReuse(holder)
                    reuse.activate(Any(), parent.url + "/parent")
                    val builder = OkHttpClient.Builder()
                    if (reuseBeforeAuthentication) builder.addPlanMediaUrlReuse(reuse)
                    builder.addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder)
                    if (!reuseBeforeAuthentication) builder.addPlanMediaUrlReuse(reuse)
                    val client = builder.build()
                    get(client, parent.url + "/parent")
                    get(client, parent.url + "/parent")
                    assertEquals(1, parent.requests.size)
                    assertEquals(2, loginOrigin.requests.size)
                    assertTrue(parent.requests.all { it.token == null })
                    assertTrue("A cached URL must not expand the original auth domain", loginOrigin.requests.all { it.token == null })
                }
            }
        }
    }

    @Test
    fun routeExpiresAndIsNotSharedWithAnotherResourcePlanOrSession() {
        RouteServer().use { child ->
            RouteServer().use { parent ->
                parent.redirect = child.url + "/movie?signature=fixture"
                val holder = holder(parent.url, child.url)
                var now = 0L
                val reuse = PlanMediaUrlReuse(holder) { now }
                val identity = Any()
                reuse.activate(identity, parent.url + "/parent")
                val client = client(holder, reuse)
                get(client, parent.url + "/parent")
                get(client, parent.url + "/another-resource")
                assertEquals(2, parent.requests.size)
                now = 60_001L
                get(client, parent.url + "/parent")
                assertEquals(3, parent.requests.size)
                reuse.activate(Any(), parent.url + "/parent")
                get(client, parent.url + "/parent")
                assertEquals(4, parent.requests.size)
                holder.update(Session(parent.url, "second-token", "second-user", "Fixture", "", "device"))
                assertNotNull(runCatching { get(client, parent.url + "/parent") }.exceptionOrNull())
                assertEquals(4, parent.requests.size)
                assertFalse(reuse.status.value.active)
            }
        }
    }

    @Test
    fun htmlOrUnconfirmedRangesAreNeverCachedAsMedia() {
        RouteServer().use { child ->
            RouteServer().use { parent ->
                parent.redirect = child.url + "/movie"
                child.contentType = "text/html"
                val holder = holder(parent.url, child.url)
                val reuse = PlanMediaUrlReuse(holder)
                reuse.activate(Any(), parent.url + "/parent")
                val client = client(holder, reuse)
                get(client, parent.url + "/parent")
                get(client, parent.url + "/parent")
                assertEquals(2, parent.requests.size)
                assertFalse(reuse.status.value.reused)
                reuse.clear()
                assertEquals(MediaRouteStatus(), reuse.status.value)
            }
        }
    }

    @Test
    fun contentRangeParserRejectsWildcardsReversedOverflowAndMultipart() {
        assertEquals(MediaContentRange(0, 31, 128), parseMediaContentRange("bytes 0-31/128"))
        listOf("bytes */128", "bytes 31-0/128", "bytes 0-128/128", "bytes 0-31/*",
            "bytes 0-999999999999999999999/128", "bytes 0-31/128, 64-95/128").forEach {
            assertNull(parseMediaContentRange(it))
        }
    }

    private fun holder(parent: String, child: String) = SessionHolder().apply {
        update(Session(parent, "fixture-token", "fixture-user", "Fixture", "", "device"))
        setPinnedLineCleartextPermission(child, playbackPrefsNamespace(), true)
    }

    private fun client(holder: SessionHolder, reuse: PlanMediaUrlReuse) = OkHttpClient.Builder()
        .addPlanMediaUrlReuse(reuse).addEmbySessionAuthentication(holder).addCleartextOriginGuard(holder).build()

    private fun get(client: OkHttpClient, url: String) {
        client.newCall(Request.Builder().url(url).header("Range", "bytes=0-31").build())
            .execute().use { assertEquals(206, it.code) }
    }
}

private class RouteServer : AutoCloseable {
    data class Seen(val query: String?, val range: String?, val token: String?, val authorization: String?, val cookie: String?)
    val requests = CopyOnWriteArrayList<Seen>()
    var redirect: String? = null
    var expiredSignature: String? = null
    var contentType = "video/x-matroska"
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange -> respond(exchange) }
        start()
    }
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    private fun respond(exchange: HttpExchange) {
        try {
            requests += Seen(exchange.requestURI.rawQuery, exchange.requestHeaders.getFirst("Range"),
                exchange.requestHeaders.getFirst("X-Emby-Token"), exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("Cookie"))
            when {
                redirect != null -> {
                    exchange.responseHeaders.add("Location", redirect)
                    exchange.sendResponseHeaders(302, -1)
                }
                expiredSignature != null && exchange.requestURI.rawQuery == expiredSignature -> exchange.sendResponseHeaders(403, -1)
                else -> {
                    val range = exchange.requestHeaders.getFirst("Range").removePrefix("bytes=")
                    exchange.responseHeaders.add("Content-Range", "bytes $range/1024")
                    exchange.responseHeaders.add("Content-Type", contentType)
                    exchange.sendResponseHeaders(206, 32)
                    exchange.responseBody.write(ByteArray(32))
                }
            }
        } finally { exchange.close() }
    }

    override fun close() = server.stop(0)
}
