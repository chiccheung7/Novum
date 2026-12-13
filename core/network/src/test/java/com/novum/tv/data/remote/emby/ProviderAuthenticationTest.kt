package com.novum.tv.data.remote.emby

import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ProviderAuthenticationTest {
    @Test fun selectedAccessImagesUseTheirAccountHeaderAndLoseItAfterAccountSwitch() {
        val seen = CopyOnWriteArrayList<String?>()
        val access = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization")
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        try {
            val holder = SessionHolder().apply { update(session("https://login.example")) }
            val owner = holder.capture()
            holder.setPinnedLineCleartextPermission(origin(access), owner.playbackPrefsNamespace(), true)
            holder.setUhdAccessLine(owner, origin(access))
            val client = OkHttpClient.Builder().addEmbySessionAuthentication(holder).build()
            val request = Request.Builder().url(origin(access) + "/image").build()
            client.newCall(request).execute().close()
            holder.update(session("https://another-account.example"))
            client.newCall(request).execute().close()
            assertEquals(listOf("fixture-stream", null), seen.toList())
        } finally { access.stop(0) }
    }

    @Test fun streamImagesUseRawHeaderAndCrossOriginRedirectStripsIt() {
        val seen = CopyOnWriteArrayList<Pair<String?, String?>>()
        val second = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization") to exchange.requestHeaders.getFirst("X-Emby-Token")
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        val first = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization") to exchange.requestHeaders.getFirst("X-Emby-Token")
            exchange.responseHeaders.add("Location", origin(second) + "/image")
            exchange.sendResponseHeaders(302, -1); exchange.close()
        }
        try {
            val holder = SessionHolder().apply { update(session(origin(first))) }
            val client = OkHttpClient.Builder().addEmbySessionAuthentication(holder).build()
            client.newCall(Request.Builder().url(origin(first) + "/img/a").build()).execute().use { assertTrue(it.isSuccessful) }
            assertEquals(listOf("fixture-stream" to null, null to null), seen.toList())
        } finally { first.stop(0); second.stop(0) }
    }

    @Test fun resolvedDeliveryRequiresTheMatchingAccountAndNeverAddsQueryCredentials() {
        val seen = CopyOnWriteArrayList<String?>()
        val delivery = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization")
            assertNull(exchange.requestURI.query)
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        try {
            val holder = SessionHolder().apply { update(session("https://access.example")) }
            var namespace: String? = holder.playbackPrefsNamespace()
            val client = OkHttpClient.Builder().addEmbySessionAuthentication(holder,
                uhdDeliveryOrigin = { origin(delivery) }, uhdAccountNamespace = { namespace }).build()
            val request = Request.Builder().url(origin(delivery) + "/play/video/a").build()
            client.newCall(request).execute().close()
            namespace = "different-account"
            client.newCall(request).execute().close()
            assertEquals(listOf("fixture-stream", null), seen.toList())
        } finally { delivery.stop(0) }
    }

    @Test fun embyStillUsesItsOwnHeaderAndNamespacesDoNotMixProtocols() {
        val base = session("https://access.example").copy(userId = "same-id")
        val holder = SessionHolder().apply { update(base) }
        val native = holder.playbackPrefsNamespace()
        holder.update(base.copy(serviceKind = ServiceKind.Emby))
        assertNotEquals(native, holder.playbackPrefsNamespace())
        assertFalse(base.toString().contains(base.token))
    }

    @Test fun jellyfinUsesMediaBrowserAuthorizationAndNeverSendsEmbyTokenHeader() {
        val seen = CopyOnWriteArrayList<Triple<String?, String?, String?>>()
        val media = server { exchange ->
            seen += Triple(exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("X-Emby-Token"),
                exchange.requestHeaders.getFirst("X-Emby-Authorization"))
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        try {
            val holder = SessionHolder().apply {
                update(Session(origin(media), "jellyfin-token", "viewer", "name", "Jellyfin", "device-id", ServiceKind.Jellyfin))
            }
            val client = OkHttpClient.Builder().addEmbySessionAuthentication(holder, includeClientDescription = true).build()
            client.newCall(Request.Builder().url(origin(media) + "/Users/viewer/Views").build()).execute().close()
            val authorization = seen.single().first.orEmpty()
            assertTrue(authorization.startsWith("MediaBrowser Client=\"Novum\""))
            assertTrue(authorization.contains("DeviceId=\"device-id\""))
            assertTrue(authorization.endsWith(", Token=\"jellyfin-token\""))
            assertNull(seen.single().second)
            assertNull(seen.single().third)
        } finally { media.stop(0) }
    }

    @Test fun jellyfinTokenIsRemovedOnCrossOriginRedirect() {
        val seen = CopyOnWriteArrayList<String?>()
        val destination = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization")
            exchange.requestHeaders.getFirst("X-Emby-Token")?.let { seen += "legacy:$it" }
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        val source = server { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization")
            exchange.responseHeaders.add("Location", origin(destination) + "/media")
            exchange.sendResponseHeaders(302, -1); exchange.close()
        }
        try {
            val holder = SessionHolder().apply {
                update(Session(origin(source), "private-token", "viewer", "name", "Jellyfin", "device-id", ServiceKind.Jellyfin))
            }
            val client = OkHttpClient.Builder().addEmbySessionAuthentication(holder, includeClientDescription = true).build()
            client.newCall(Request.Builder().url(origin(source) + "/media").build()).execute().close()

            assertTrue(seen.first().orEmpty().contains("Token=\"private-token\""))
            assertNull(seen.last())
        } finally { source.stop(0); destination.stop(0) }
    }

    private fun session(server: String) = Session(server, "fixture-stream", "", "", "UHDNow", "fixture", ServiceKind.UhdNow)
    private fun origin(server: HttpServer) = "http://127.0.0.1:${server.address.port}"
    private fun server(handler: com.sun.net.httpserver.HttpHandler): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/", handler); start() }
}
