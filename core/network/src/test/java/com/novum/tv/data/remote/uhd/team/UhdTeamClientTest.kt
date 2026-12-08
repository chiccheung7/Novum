package com.novum.tv.data.remote.uhd.team

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class UhdTeamClientTest {
    @Test fun createMemberIsNotReplayedAfterRetryableServiceError() = runBlocking {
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
            // Keep Team's HTTPS address validation, routing the test exchange to
            // this local fixture before OkHttp's retry/follow-up interceptors.
            val http = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.address.port}/").build())
            }.build()
            val client = UhdTeamClient(Json, http)
            val error = runCatching {
                client.createMember(TeamCredential("https://management.example", "fixture"),
                    buildJsonObject { put("username", "fixture-member") })
            }.exceptionOrNull() as TeamHttpException
            assertEquals(503, error.status)
            assertEquals("Creating a member must make exactly one HTTP request", 1, calls.get())
        } finally { server.stop(0) }
    }

    @Test fun teamUsesExplicitManagementCredentialAndPatchWithOnlySubmittedFields() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(requests)
        client.updateSettings(TeamCredential("https://management.example/api/v2/team", "management-fixture"),
            buildJsonObject { put("allow_download", false) })
        val request = requests.single()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v2/team/settings", request.url.encodedPath)
        assertEquals("management-fixture", request.header("Authorization"))
        assertNull(request.header("X-Emby-Token"))
        assertNull(request.header("X-Emby-Authorization"))
        assertEquals("no-store", request.header("Cache-Control"))
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertEquals("{\"allow_download\":false}", body)
        assertFalse(request.url.toString().contains("management-fixture"))
        assertFalse(TeamCredential("https://management.example", "management-fixture").toString().contains("management-fixture"))
    }

    @Test fun memberCursorIsForwardedUnchangedAndFilterIsNotInventedTotal() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(requests)
        client.members(TeamCredential("https://management.example", "fixture"),
            mapOf("cursor" to "opaque:+/=", "q" to "member", "expired" to "false", "sort_by" to "expires_at", "sort_order" to "asc"))
        assertEquals("opaque:+/=", requests.single().url.queryParameter("cursor"))
        assertEquals("false", requests.single().url.queryParameter("expired"))
        assertNull(requests.single().url.queryParameter("token"))
    }

    @Test fun cooldownPreventsRepeatedRequestsAndErrorsDoNotExposeKeyOrAddress() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Limited")
                .header("Retry-After", "6").body("{}".toResponseBody()).build()
        }.build()
        val client = UhdTeamClient(Json, http)
        val credential = TeamCredential("https://private-management.example", "private-management-fixture")
        repeat(2) {
            val error = runCatching { client.overview(credential) }.exceptionOrNull() as TeamHttpException
            assertEquals(429, error.status)
            assertTrue(error.retryAfterSeconds!! in 1..6)
            assertFalse(error.toString().contains("private-management"))
        }
        assertEquals(1, requests.size)
    }

    @Test fun coverPreviewCannotSendManagementKeyToAnotherOrigin() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(requests)
        val error = runCatching { client.coverImage(TeamCredential("https://management.example", "fixture"), "https://other.example/image.webp") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(requests.isEmpty())
    }

    @Test fun invalidManagementAddressesAreRejectedBeforeAnyRequest() {
        listOf("http://management.example", "https://user:pass@management.example", "https://management.example?token=value", "https://management.example#part").forEach {
            assertTrue(runCatching { UhdTeamClient.canonicalBase(it) }.isFailure)
        }
        assertEquals("https://management.example/proxy", UhdTeamClient.canonicalBase("https://management.example/proxy/api/v2/team/"))
    }

    private fun client(requests: MutableList<Request>): UhdTeamClient = UhdTeamClient(Json,
        OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"ok\":true,\"data\":{}}".toResponseBody("application/json".toMediaType())).build()
        }.build())
}
