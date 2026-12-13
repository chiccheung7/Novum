package com.novum.tv.data.repository.uhd

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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

    @Test fun leavingAndRejoiningBeforeOldCleanupDoesNotCancelTheNewSocket() = runBlocking {
        val dispatcher = ControlledDispatcher()
        val fixture = Fixture(CoroutineScope(SupervisorJob() + dispatcher))
        try {
            fixture.repo.join("04281736")
            dispatcher.runFirst() // Start the original socket and suspend at ended.await().
            fixture.frame("snapshot")
            val oldSocket = fixture.socket

            fixture.repo.leave() // Queue the old connection's cancelled continuation.
            fixture.repo.join("04281736") // Queue a new connection after that continuation.
            dispatcher.runLast() // Deliberately start the new socket before cleaning up the old one.
            val newSocket = fixture.socket
            assertNotSame(oldSocket, newSocket)
            assertFalse(newSocket.cancelled)
            dispatcher.drain() // Run old cleanup after the new socket has been installed.

            assertEquals(2, fixture.connections)
            assertTrue(oldSocket.cancelled)
            assertFalse(newSocket.cancelled)
            fixture.frame("snapshot")
            assertTrue(fixture.repo.state.value.connected)
        } finally {
            fixture.close()
            dispatcher.drain()
        }
    }

    @Test fun silentConnectedGuestReconnectsWithoutWaitingForAnAckOrSocketFailure() = runTest {
        val fixture = Fixture(backgroundScope) { testScheduler.currentTime + 1L }
        fixture.repo.join("04281736"); runCurrent()
        fixture.frame("snapshot", host = "other-host")
        assertTrue(fixture.repo.status("ready"))
        fixture.frame("ack", host = "other-host")
        val oldSocket = fixture.socket

        advanceTimeBy(19_999L); runCurrent()
        assertTrue(fixture.repo.state.value.connected)
        advanceTimeBy(1L); runCurrent()
        assertFalse(fixture.repo.state.value.connected)
        assertTrue(fixture.repo.state.value.reconnecting)
        assertTrue(oldSocket.cancelled)
        advanceTimeBy(1_000L); runCurrent()
        assertEquals(2, fixture.connections)
        fixture.frame("snapshot", host = "other-host")
        assertTrue(fixture.repo.state.value.connected)
    }

    @Test fun validPongsKeepAnIdleGuestConnectedButMalformedFramesDoNot() = runTest {
        val fixture = Fixture(backgroundScope) { testScheduler.currentTime + 1L }
        fixture.repo.join("04281736"); runCurrent()
        fixture.frame("snapshot", host = "other-host")
        repeat(4) {
            advanceTimeBy(10_000L); runCurrent()
            val now = System.currentTimeMillis()
            fixture.listener.onMessage(fixture.socket, """{"type":"pong","client_ms":$now,"server_ms":$now}""")
            assertTrue(fixture.repo.state.value.connected)
        }
        advanceTimeBy(10_000L); runCurrent()
        fixture.listener.onMessage(fixture.socket, """{"type":"pong","client_ms":"invalid"}""")
        advanceTimeBy(10_000L); runCurrent()
        assertFalse(fixture.repo.state.value.connected)
        assertEquals(1, fixture.connections)
    }

    @Test fun failedHeartbeatEnqueueStartsReconnectImmediately() = runTest {
        val fixture = Fixture(backgroundScope) { testScheduler.currentTime + 1L }
        fixture.repo.join("04281736"); runCurrent()
        fixture.frame("snapshot", host = "other-host")
        val oldSocket = fixture.socket
        oldSocket.acceptMessages = false
        advanceTimeBy(10_000L); runCurrent()
        assertFalse(fixture.repo.state.value.connected)
        assertTrue(oldSocket.cancelled)
        advanceTimeBy(1_000L); runCurrent()
        assertEquals(2, fixture.connections)
    }

    @Test fun cancelledRoomMutationClearsBusyAndLeavesMembershipUsable() = runBlocking {
        for (leave in listOf(true, false)) {
            val fixture = Fixture()
            try {
                fixture.repo.join("04281736"); fixture.frame("snapshot")
                fixture.nextMutationCancelled = true
                val failure = runCatching { if (leave) fixture.repo.leave() else fixture.repo.lock(true) }.exceptionOrNull()
                assertTrue(failure is kotlinx.coroutines.CancellationException)
                assertFalse(fixture.repo.state.value.busy)
                assertTrue(fixture.repo.state.value.connected)
                assertNotNull(fixture.repo.state.value.room)
            } finally { fixture.close() }
        }
    }

    @Test fun assetLookupFromThePreviousMembershipCannotSwitchOrSetAnErrorInTheNewRoom() = runBlocking {
        for (failLookup in listOf(false, true)) {
            val fixture = Fixture()
            try {
                fixture.repo.join("04281736"); fixture.frame("snapshot")
                fixture.assetLookupStarted = CountDownLatch(1)
                fixture.releaseAssetLookup = CountDownLatch(1)
                fixture.failAssetLookup = failLookup
                val pending = async(Dispatchers.Default) {
                    fixture.repo.switchItem(com.novum.tv.data.remote.uhd.UhdMediaId.encode("movie", "old-movie"), null)
                }
                assertTrue(fixture.assetLookupStarted!!.await(5, TimeUnit.SECONDS))
                fixture.repo.leave()
                // A new membership may even return the same room ID; generation must differ.
                fixture.repo.join("04281736"); fixture.frame("snapshot")
                val newSocket = fixture.socket
                fixture.releaseAssetLookup!!.countDown()
                pending.await()

                assertTrue(fixture.repo.state.value.connected)
                assertNull(fixture.repo.state.value.error)
                assertFalse(newSocket.sent.any { it.contains("\"type\":\"switch\"") })
            } finally {
                fixture.releaseAssetLookup?.countDown()
                fixture.close()
            }
        }
    }

    private class ControlledDispatcher : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
        fun runFirst() { pending.removeFirst().run() }
        fun runLast() { pending.removeLast().run() }
        fun drain() { while (pending.isNotEmpty()) runFirst() }
    }

    private class Fixture(externalScope: CoroutineScope? = null,
        nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
        val holder = SessionHolder().apply { update(Session(server = "https://access.example", token = "fixture-token",
            userId = "host-id", userName = "", serverName = "Fixture", deviceId = "fixture-device", serviceKind = ServiceKind.UhdNow)) }
        val requests = CopyOnWriteArrayList<Request>()
        val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var connections = 0
        var nextMutationCancelled = false
        var assetLookupStarted: CountDownLatch? = null
        var releaseAssetLookup: CountDownLatch? = null
        var failAssetLookup = false
        lateinit var socket: FakeSocket
        lateinit var listener: WebSocketListener
        val client = UhdNowClient(Json, holder, OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            if (chain.request().url.encodedPath.endsWith("/assets")) {
                assetLookupStarted?.countDown()
                check(releaseAssetLookup?.await(5, TimeUnit.SECONDS) == true)
                val code = if (failAssetLookup) 503 else 200
                return@addInterceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("Fixture").body(
                        """{"ok":${code == 200},"data":{"videos":[{"asset_id":"old-asset"}]}}"""
                            .toResponseBody("application/json".toMediaType())).build()
            }
            val body = if (nextMutationCancelled) {
                nextMutationCancelled = false
                object : ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = 0L
                    override fun source(): okio.BufferedSource = throw kotlinx.coroutines.CancellationException("Fixture cancelled")
                    override fun close() = Unit
                }
            } else """{"ok":true,"data":{"id":"room-1234567890123456"}}""".toResponseBody("application/json".toMediaType())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body).build()
        }.build())
        val repo = UhdWatchPartyRepository(client, holder, Json, scope, object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                connections++
                this@Fixture.listener = listener
                return FakeSocket(request).also { socket = it }
            }
        }, nowMillis)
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
        var acceptMessages = true
        override fun request() = initialRequest
        override fun queueSize() = 0L
        override fun send(text: String): Boolean = acceptMessages && sent.add(text)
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
