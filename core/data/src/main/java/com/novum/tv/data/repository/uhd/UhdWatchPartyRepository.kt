package com.novum.tv.data.repository.uhd

import com.novum.tv.core.data.di.ApplicationScope
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdIdentity
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One joined room belongs to one immutable login, and survives navigation between player screens. */
@Singleton
class UhdWatchPartyRepository(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
    private val json: Json,
    private val scope: CoroutineScope,
    private val socketFactory: WebSocket.Factory,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    @Inject
    constructor(client: UhdNowClient, sessions: SessionHolder, json: Json,
        @ApplicationScope scope: CoroutineScope) : this(client, sessions, json, scope,
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).addCleartextOriginGuard(sessions).build())
    private val mutableState = MutableStateFlow(WatchPartyState())
    val state = mutableState.asStateFlow()
    private val operations = Mutex()
    @Volatile private var identity: UhdIdentity? = null
    @Volatile private var roomId: String? = null
    @Volatile private var socket: WebSocket? = null
    private var connection: Job? = null
    @Volatile private var generation = 0L
    @Volatile private var socketSerial = 0L
    @Volatile private var pendingAt = 0L
    private var userId = ""

    suspend fun create(assetId: String) = enter {
        require(assetId.isNotBlank() && assetId.length <= 2048)
        client.post("watch-parties", buildJsonObject { put("asset_id", assetId) }, it).jsonObject
    }

    suspend fun join(invite: String) = enter {
        require(invite.matches(Regex("[0-9]{8}")))
        client.post("watch-parties/join", buildJsonObject { put("invite", invite) }, it).jsonObject
    }

    private suspend fun enter(request: suspend (UhdIdentity) -> JsonObject) = operations.withLock {
        if (roomId != null && !sameOwner()) reset("session")
        if (roomId != null) return@withLock
        mutableState.value = WatchPartyState(busy = true)
        try {
            val owner = sessions.capture()
            check(owner.serviceKind == ServiceKind.UhdNow && owner.token.isNotBlank())
            val captured = client.capture(owner)
            userId = owner.userId.ifBlank {
                (client.subscription(captured)["user_id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            }
            check(userId.isNotBlank())
            val result = request(captured)
            val id = (result["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            require(id.matches(Regex("[A-Za-z0-9-]{16,128}")))
            check(sessions.capture() === owner)
            identity = captured
            roomId = id
            mutableState.value = WatchPartyState(busy = true)
            connect(captured, id)
        } catch (cancelled: CancellationException) {
            mutableState.value = WatchPartyState()
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = WatchPartyState(error = errorKey(error))
        }
    }

    /** Leaving is explicit; navigating to the next episode must not release membership. */
    suspend fun leave(endRoom: Boolean = false) = operations.withLock {
        val captured = identity
        val id = roomId
        if (captured == null || id == null) { reset(); return@withLock }
        mutableState.update { it.copy(busy = true) }
        try {
            val path = "watch-parties/${UhdNowClient.segment(id)}" + if (endRoom) "" else "/membership"
            client.delete(path, captured)
            reset()
        } catch (cancelled: CancellationException) {
            mutableState.update { it.copy(busy = false) }
            throw cancelled
        }
        catch (error: Exception) {
            if (error is UhdHttpException && error.status in setOf(401, 404)) reset()
            else mutableState.update { it.copy(busy = false, error = errorKey(error)) }
        }
    }

    fun clearError() { mutableState.update { it.copy(error = null) } }

    suspend fun lock(locked: Boolean) = hostOperation { id, captured ->
        client.patch("watch-parties/$id", buildJsonObject { put("locked", locked) }, captured)
    }

    suspend fun transfer(userId: String) = hostOperation { id, captured ->
        client.put("watch-parties/$id/host", buildJsonObject { put("user_id", userId) }, captured)
    }

    suspend fun kick(userId: String) = hostOperation { id, captured ->
        client.delete("watch-parties/$id/members/${UhdNowClient.segment(userId)}", captured)
    }

    private suspend fun hostOperation(action: suspend (String, UhdIdentity) -> Unit) = operations.withLock {
        if (!state.value.isHost || !state.value.connected) return@withLock
        val id = roomId ?: return@withLock
        val captured = identity ?: return@withLock
        mutableState.update { it.copy(busy = true) }
        try { action(UhdNowClient.segment(id), captured); mutableState.update { it.copy(busy = false) } }
        catch (cancelled: CancellationException) {
            mutableState.update { it.copy(busy = false) }
            throw cancelled
        }
        catch (error: Exception) { mutableState.update { it.copy(busy = false, error = errorKey(error)) } }
    }

    fun playback(state: String, positionMs: Long, rate: Float, playing: Boolean): Boolean {
        if (!this.state.value.isHost || state !in setOf("loading", "playing", "paused", "buffering", "ended")) return false
        return command("playback") { put("state", state); put("position_ms", positionMs.coerceIn(0L, 604_800_000L))
            put("rate", rate.coerceIn(.25f, 3f)); put("playing", playing) }
    }

    fun switchAsset(assetId: String, positionMs: Long = 0L, rate: Float = 1f, playing: Boolean = true): Boolean {
        if (!state.value.isHost || assetId.isBlank()) return false
        return command("switch") { put("asset_id", assetId); put("position_ms", positionMs.coerceIn(0L, 604_800_000L))
            put("rate", rate.coerceIn(.25f, 3f)); put("playing", playing) }
    }

    suspend fun switchItem(itemId: String, preferredAssetId: String?) {
        if (!state.value.isHost) return
        val captured = identity ?: return
        val id = roomId ?: return
        val run = generation
        fun ownsRoom(): Boolean = generation == run && identity === captured && roomId == id && sameOwner()
        try {
            val ref = uhdRef(itemId, "movie", "episode")
            val endpoint = if (ref.kind == "movie") "movies" else "episodes"
            val assets = client.get(nativePath(endpoint, ref.rawId, "assets"), identity = captured).asObject()
            val videos = assets.rows("videos")
            val asset = if (preferredAssetId == null) videos.firstOrNull() else videos.firstOrNull { it.text("asset_id") == preferredAssetId }
            val assetId = asset?.requiredText("asset_id") ?: error("Missing room asset")
            // Asset lookup may finish after leaving and joining another room on the
            // same account. That old action must not publish into the new membership.
            operations.withLock {
                if (ownsRoom() && !switchAsset(assetId)) mutableState.update { it.copy(error = "command") }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            operations.withLock {
                if (ownsRoom()) mutableState.update { it.copy(error = errorKey(error)) }
            }
        }
    }

    fun status(status: String): Boolean {
        if (status !in setOf("loading", "ready", "buffering", "error", "gesture")) return false
        return command("status") { put("status", status) }
    }

    /** Disposal can coincide with a pending playback ack; serialize the final pause after it. */
    fun pauseWhenLeaving(positionMs: Long, rate: Float) {
        val id = roomId ?: return
        val room = state.value.room ?: return
        scope.launch {
            repeat(35) {
                val current = state.value
                if (roomId != id || !current.isHost || current.room?.epoch != room.epoch ||
                    current.room.media != room.media) return@launch
                if (pendingAt == 0L && state.value.connected) {
                    playback("paused", positionMs, rate, false)
                    return@launch
                }
                delay(100L)
            }
        }
    }

    /** Keep revision-bearing commands serialized until ack, without holding a thread while waiting. */
    @Synchronized
    private fun command(type: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): Boolean {
        val current = state.value
        val room = current.room ?: return false
        if (!current.connected || !sameOwner()) return false
        val now = nowMillis()
        if (pendingAt != 0L) {
            if (now - pendingAt >= 3_000L) {
                mutableState.update { it.copy(connected = false, reconnecting = true) }
                socket?.cancel()
            }
            return false
        }
        pendingAt = now
        val sent = socket?.send(buildJsonObject { put("type", type); put("revision", room.revision); body() }.toString()) == true
        if (!sent) pendingAt = 0L
        return sent
    }

    private fun connect(captured: UhdIdentity, id: String) {
        val run = ++generation
        connection?.cancel()
        connection = scope.launch {
            var disconnectedSince = 0L
            var attempt = 0
            while (isActive && run == generation) {
                if (!sameOwner()) { reset("session"); break }
                val serial = ++socketSerial
                var retryAfterMillis = 0L
                val ended = CompletableDeferred<Boolean>()
                val lastInboundAt = AtomicLong(nowMillis())
                val url = captured.server.toHttpUrl().newBuilder()
                    .addPathSegments("api/v1/stream/watch-party-socket").addQueryParameter("room_id", id).build()
                val request = Request.Builder().url(url).header("Authorization", captured.token)
                    .header("User-Agent", com.novum.tv.data.remote.emby.EmbyClientFactory.BROWSER_USER_AGENT)
                    .header("Cache-Control", "no-store").build()
                val currentSocket = socketFactory.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (run != generation || serial != socketSerial) { webSocket.cancel(); return }
                        pendingAt = 0L
                        if (!webSocket.send(buildJsonObject { put("type", "heartbeat"); put("client_ms", System.currentTimeMillis()) }.toString())) {
                            ended.complete(false)
                        }
                        // Connected only after a valid snapshot, so playback stays paused during reconnect.
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (run != generation || serial != socketSerial) { webSocket.cancel(); return }
                        if (!sameOwner()) { reset("session"); webSocket.cancel(); return }
                        if (text.length > 128 * 1024) { webSocket.close(1009, "Frame too large"); return }
                        try {
                            val frame = json.parseToJsonElement(text).jsonObject
                            when ((frame["type"] as? JsonPrimitive)?.contentOrNull) {
                                "snapshot", "ack" -> {
                                    val room = parseWatchPartyRoom(frame["room"]!!.jsonObject)
                                    if (room.id != id) return
                                    lastInboundAt.set(nowMillis())
                                    if ((frame["type"] as? JsonPrimitive)?.contentOrNull == "ack") pendingAt = 0L
                                    mutableState.update { old ->
                                        if (old.room != null && room.revision < old.room.revision) old
                                        else old.copy(room = room, connected = true, busy = false, reconnecting = false,
                                            isHost = room.hostId == userId, error = null)
                                    }
                                }
                                "pong" -> {
                                    val sent = (frame["client_ms"] as? JsonPrimitive)?.longOrNull ?: return
                                    val server = (frame["server_ms"] as? JsonPrimitive)?.longOrNull ?: return
                                    val now = System.currentTimeMillis()
                                    if (now - sent in 0L..10_000L) {
                                        lastInboundAt.set(nowMillis())
                                        mutableState.update { it.copy(serverOffsetMs = server - (sent + (now - sent) / 2)) }
                                    }
                                }
                                "error" -> {
                                    lastInboundAt.set(nowMillis())
                                    pendingAt = 0L
                                    val stale = (frame["code"] as? JsonPrimitive)?.contentOrNull == "PARTY_STALE"
                                    if (!stale) mutableState.update { it.copy(error = "command") }
                                }
                                "closed", "removed", "replaced" -> {
                                    val reason = (frame["type"] as? JsonPrimitive)?.contentOrNull
                                    mutableState.value = WatchPartyState(error = reason)
                                    roomId = null; identity = null
                                    ended.complete(true)
                                    webSocket.close(1000, "Room ended")
                                }
                            }
                        } catch (_: Exception) {
                            mutableState.update { it.copy(error = "protocol") }
                        }
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { ended.complete(false) }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, null)
                        ended.complete(false)
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val code = response?.code
                        val retrySeconds = response?.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(1L) ?: 6L
                        response?.close()
                        if (run != generation || serial != socketSerial) { ended.complete(true); return }
                        if (code in setOf(401, 403, 404)) {
                            reset("http$code")
                            ended.complete(true)
                        } else if (code == 429) {
                            // A room membership only has about sixty seconds of reconnect grace.
                            // Do not attempt a retry sooner than the server allows, or after expiry.
                            if (retrySeconds > 50L) { reset("http429"); ended.complete(true) }
                            else { retryAfterMillis = retrySeconds * 1_000L; ended.complete(false) }
                        } else ended.complete(false)
                    }
                })
                if (run != generation || serial != socketSerial) { currentSocket.cancel(); break }
                socket = currentSocket
                val heartbeat = launch {
                    while (isActive) {
                        if (!sameOwner()) { ended.complete(true); break }
                        if (!currentSocket.send(buildJsonObject { put("type", "heartbeat"); put("client_ms", System.currentTimeMillis()) }.toString())) {
                            ended.complete(false)
                            break
                        }
                        delay(10_000L)
                    }
                }
                val firstSnapshotDeadline = launch {
                    delay(15_000L)
                    if (!state.value.connected) ended.complete(false)
                }
                val ackDeadline = launch {
                    while (isActive) {
                        delay(1_000L)
                        val pending = pendingAt
                        val now = nowMillis()
                        // send() may keep succeeding while TCP has stopped receiving. Close
                        // within the membership grace period even for guests with no commands.
                        if (now - lastInboundAt.get() >= 20_000L || pending != 0L && now - pending >= 3_000L) {
                            ended.complete(false)
                            break
                        }
                    }
                }
                val terminal = try { ended.await() } finally {
                    ackDeadline.cancel(); firstSnapshotDeadline.cancel(); heartbeat.cancel()
                    currentSocket.cancel()
                    if (socket === currentSocket) socket = null
                }
                if (run != generation) break
                if (terminal || !sameOwner()) { if (!sameOwner() && roomId != null) reset("session"); break }
                val now = nowMillis()
                if (state.value.connected) { disconnectedSince = now; attempt = 0 }
                if (disconnectedSince == 0L) disconnectedSince = now
                mutableState.update { it.copy(connected = false, busy = false, reconnecting = true) }
                val retryDelay = maxOf(retryAfterMillis, (1_000L shl attempt.coerceAtMost(3)).also { attempt++ })
                if (now - disconnectedSince + retryDelay > 55_000L) { reset(if (retryAfterMillis > 0L) "http429" else "network"); break }
                delay(retryDelay)
            }
        }
    }

    private fun sameOwner(): Boolean = identity?.owner?.let { sessions.capture() === it } == true

    private fun reset(error: String? = null) {
        generation++
        socketSerial++
        connection?.cancel(); connection = null
        socket?.cancel(); socket = null; identity = null; roomId = null; pendingAt = 0L
        mutableState.value = WatchPartyState(error = error)
    }

    private fun errorKey(error: Exception): String = if (error is UhdHttpException) "http${error.status}" else "network"
}
