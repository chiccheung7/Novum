package com.novum.tv.data.repository.uhd

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class UhdWatchPartyRepositoryTest {
    @Test fun snapshotPreservesLeadingZeroInviteAndNativeEpisodeIdentity() {
        val room = parseWatchPartyRoom(Json.parseToJsonElement(roomJson()).jsonObject)
        assertEquals("04281736", room.invite)
        assertEquals("episode", com.novum.tv.data.remote.uhd.UhdMediaId.decode(room.media.encodedItemId)?.kind)
        assertEquals(121_250L, room.positionAt(101_000L))
        assertEquals(120_000L, room.copy(phase = "paused").positionAt(999_999L))
        assertEquals(120_000L, room.positionAt(1L))
    }

    @Test fun roomRejectsInvalidMediaAndNonfiniteRates() {
        for (json in listOf(roomJson().replace("episode", "person"), roomJson().replace("1.25", "9.0"),
            roomJson().replace("04281736", "123"))) {
            assertTrue(runCatching { parseWatchPartyRoom(Json.parseToJsonElement(json).jsonObject) }.isFailure)
        }
    }

    @Test fun nativeHandshakeUsesRawHeaderAndFirstSnapshotMakesTheRoomReady() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.repo.join("04281736")
            assertEquals("/api/v1/stream/watch-parties/join", fixture.requests.single().url.encodedPath)
            assertEquals("fixture-token", fixture.socket.request().header("Authorization"))
            assertEquals("room-1234567890123456", fixture.socket.request().url.queryParameter("room_id"))
            assertFalse(fixture.socket.request().url.toString().contains("fixture-token"))
            assertFalse(fixture.repo.state.value.connected)
            fixture.frame("snapshot")
            assertTrue(fixture.repo.state.value.connected)
            assertTrue(fixture.repo.state.value.isHost)
            assertFalse(fixture.repo.state.value.busy)
        } finally { fixture.close() }
    }

    @Test fun revisionCommandsWaitForAckAndMembersCannotPublishHostTimeline() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.repo.join("04281736"); fixture.frame("snapshot")
            fixture.repo.playback("playing", 120_000L, 1.25f, true)
            fixture.repo.playback("paused", 120_100L, 1.25f, false)
            assertEquals(1, fixture.socket.sent.count { it.contains("playback") })
            assertTrue(fixture.socket.sent.last().contains("\"revision\":2"))
            fixture.frame("ack", revision = 3L)
            fixture.repo.playback("paused", 120_100L, 1.25f, false)
            assertTrue(fixture.socket.sent.last().contains("\"revision\":3"))
            fixture.frame("snapshot", revision = 4L, host = "other")
            val before = fixture.socket.sent.size
            fixture.repo.playback("playing", 0L, 1f, true)
            assertFalse(fixture.repo.switchAsset("other-asset"))
            assertEquals(before, fixture.socket.sent.size)
        } finally { fixture.close() }
    }

    @Test fun staleSnapshotCannotRollBackMediaAndTerminalFrameStopsMembership() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.repo.join("04281736"); fixture.frame("snapshot", revision = 5L)
            fixture.frame("snapshot", revision = 2L, host = "other")
            assertEquals(5L, fixture.repo.state.value.room!!.revision)
            assertTrue(fixture.repo.state.value.isHost)
            fixture.listener.onMessage(fixture.socket, """{"type":"removed"}""")
            assertNull(fixture.repo.state.value.room)
            assertEquals("removed", fixture.repo.state.value.error)
            assertFalse(fixture.repo.state.value.connected)
        } finally { fixture.close() }
    }

    @Test fun accountSwitchRejectsOldConnectionFramesAndCommands() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.repo.join("04281736"); fixture.frame("snapshot")
            fixture.holder.update(null)
            val before = fixture.socket.sent.size
            fixture.repo.playback("playing", 1L, 1f, true)
            fixture.frame("snapshot", revision = 9L)
            assertEquals(before, fixture.socket.sent.size)
            assertTrue(fixture.socket.cancelled)
            assertNull(fixture.repo.state.value.room)
            assertEquals("session", fixture.repo.state.value.error)
        } finally { fixture.close() }
    }

    @Test fun handshakeAuthorizationFailuresTerminateWithoutReconnect() = runTest {
        for (code in listOf(401, 403, 404)) {
            val fixture = Fixture(backgroundScope)
            fixture.repo.join("04281736")
            runCurrent()
            val socket = fixture.socket
            fixture.failHandshake(code)
            runCurrent()
            advanceTimeBy(60_000L)
            runCurrent()
            assertNull(fixture.repo.state.value.room)
            assertEquals("http$code", fixture.repo.state.value.error)
            assertFalse(fixture.repo.state.value.reconnecting)
            assertEquals(1, fixture.connections)
            assertTrue(socket.cancelled)
        }
    }

    @Test fun handshakeRateLimitWaitsForRetryAfterAndStopsBeforeGraceExpires() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.repo.join("04281736"); runCurrent()
        fixture.failHandshake(429, "12"); runCurrent()
        advanceTimeBy(11_999L); runCurrent()
        assertEquals(1, fixture.connections)
        advanceTimeBy(1L); runCurrent()
        assertEquals(2, fixture.connections)
        fixture.failHandshake(429, "120"); runCurrent()
        advanceTimeBy(180_000L); runCurrent()
        assertEquals(2, fixture.connections)
        assertEquals("http429", fixture.repo.state.value.error)
        assertFalse(fixture.repo.state.value.reconnecting)
    }

    private class Fixture(externalScope: CoroutineScope? = null) {
        val holder = SessionHolder().apply { update(Session(server = "https://access.example", token = "fixture-token",
            userId = "host-id", userName = "", serverName = "Fixture", deviceId = "fixture-device", serviceKind = ServiceKind.UhdNow)) }
        val requests = mutableListOf<Request>()
        val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var connections = 0
        lateinit var socket: FakeSocket
        lateinit var listener: WebSocketListener
        val client = UhdNowClient(Json, holder, OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"ok":true,"data":{"id":"room-1234567890123456"}}""".toResponseBody("application/json".toMediaType())).build()
        }.build())
        val repo = UhdWatchPartyRepository(client, holder, Json, scope, object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                connections++
                this@Fixture.listener = listener
                return FakeSocket(request).also { socket = it }
            }
        })
        fun frame(type: String, revision: Long = 2, host: String = "host-id") {
            listener.onMessage(socket, """{"type":"$type","room":${roomJson(revision, host)}}""")
        }
        fun failHandshake(code: Int, retryAfter: String? = null) {
            val response = Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").apply { if (retryAfter != null) header("Retry-After", retryAfter) }
                .body("{}".toResponseBody("application/json".toMediaType())).build()
            listener.onFailure(socket, IOException("Fixture handshake rejected"), response)
        }
        fun close() { scope.cancel() }
    }

    private class FakeSocket(private val initialRequest: Request) : WebSocket {
        val sent = mutableListOf<String>()
        var cancelled = false
        override fun request() = initialRequest
        override fun queueSize() = 0L
        override fun send(text: String): Boolean = sent.add(text)
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled = true }
    }

    companion object {
        fun roomJson(revision: Long = 2, host: String = "host-id") = """{
            "id":"room-1234567890123456","invite":"04281736","host_id":"$host",
            "max_members":4,"locked":false,"members":[{"user_id":"host-id","name":"Host","online":true,"status":"ready"}],
            "media":{"item_type":"episode","item_id":"raw-episode","asset_id":"asset-1"},
            "phase":"playing","position_ms":120000,"server_ms":100000,"rate":1.25,"intent":true,
            "epoch":1,"term":1,"revision":$revision} """
    }
}
