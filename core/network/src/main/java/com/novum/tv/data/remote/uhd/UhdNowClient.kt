package com.novum.tv.data.remote.uhd

import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

data class UhdIdentity(val server: String, val token: String, val owner: SessionSnapshot? = null) {
    override fun toString(): String = "UhdIdentity(redacted)"
}

data class UhdLogin(val token: String, val expiresAt: String) {
    override fun toString(): String = "UhdLogin(redacted)"
}

/** No URL, submitted credentials, or response body appears in the exception text. */
class UhdHttpException(
    val status: Int,
    val serverMessage: String? = null,
    val retryAfterSeconds: Long? = null,
) : IOException("UHD request failed (HTTP $status)")

/** Native Stream transport, deliberately independent of the Emby authentication client. */
@Singleton
class UhdNowClient(
    private val json: Json,
    private val sessions: SessionHolder,
    private val httpClient: OkHttpClient,
) {
    @Inject
    constructor(json: Json, sessions: SessionHolder) : this(json, sessions, defaultClient(sessions))

    /** Reuse the authenticated session endpoint's warm connection and origin guard for its download. */
    internal fun speedTestTransport(): OkHttpClient.Builder = httpClient.newBuilder()

    fun identity(server: String, token: String): UhdIdentity {
        checkedBase(server)
        require(token.none { it == '\r' || it == '\n' }) { "Invalid UHD credential" }
        return UhdIdentity(server.trimEnd('/'), token)
    }

    fun capture(owner: SessionSnapshot = sessions.capture()): UhdIdentity =
        identity(sessions.uhdAccessServer(owner), owner.token).copy(owner = owner)

    suspend fun login(server: String, username: String, password: String): UhdLogin {
        require(username.isNotBlank() && password.isNotBlank())
        return loginResult(post("login", buildJsonObject {
            put("username", username)
            put("password", password)
        }, identity(server, "")))
    }

    suspend fun loginWithCode(server: String, code: String): UhdLogin {
        require(code.matches(Regex("[0-9]{8}"))) { "A login code must contain eight digits" }
        return loginResult(post("login/code", buildJsonObject { put("code", code) }, identity(server, "")))
    }

    suspend fun calendarDays(mode: String, identity: UhdIdentity = capture()): JsonArray =
        get("library/calendar/days", mapOf("mode" to checkedLibraryMode(mode)), identity) as? JsonArray
            ?: throw SerializationException("UHD calendar days missing")

    suspend fun calendarItems(weekday: Int, mode: String, identity: UhdIdentity = capture()): JsonObject {
        require(weekday in 1..7)
        return get("library/calendar/items", mapOf("weekday" to weekday.toString(), "mode" to checkedLibraryMode(mode)), identity).jsonObject
    }

    private fun checkedLibraryMode(mode: String): String = mode.takeIf { it == "normal" || it == "anime" }
        ?: throw IllegalArgumentException("Invalid UHD library mode")

    suspend fun traffic(identity: UhdIdentity = capture()): JsonObject = get("traffic/me", identity = identity).jsonObject
    suspend fun subscription(identity: UhdIdentity = capture()): JsonObject = get("subscriptions/me", identity = identity).jsonObject
    suspend fun domains(identity: UhdIdentity = capture()): JsonArray =
        get("playback/domains", identity = identity) as? JsonArray
            ?: throw SerializationException("UHD domains missing")

    suspend fun resolveDomain(domainId: String, identity: UhdIdentity = capture()): String =
        get("playback/domains/${segment(domainId)}/resolve", identity = identity).jsonObject
            .get("domain").stringOrNull()?.also(::checkedBase)
            ?: throw SerializationException("UHD delivery domain missing")

    /** Path is relative to /api/v1/stream; dynamic segments must use [segment]. */
    suspend fun get(path: String, queries: Map<String, String?> = emptyMap(), identity: UhdIdentity = capture()): JsonElement =
        request("GET", path, queries, null, identity)

    suspend fun post(path: String, body: JsonObject = JsonObject(emptyMap()), identity: UhdIdentity = capture()): JsonElement =
        request("POST", path, emptyMap(), body, identity)

    suspend fun put(path: String, body: JsonObject, identity: UhdIdentity = capture()): JsonElement =
        request("PUT", path, emptyMap(), body, identity)

    suspend fun patch(path: String, body: JsonObject, identity: UhdIdentity = capture()): JsonElement =
        request("PATCH", path, emptyMap(), body, identity)

    suspend fun delete(path: String, identity: UhdIdentity = capture()): JsonElement =
        request("DELETE", path, emptyMap(), null, identity)

    private suspend fun request(method: String, path: String, queries: Map<String, String?>, body: JsonObject?, identity: UhdIdentity): JsonElement {
        identity.owner?.let { if (sessions.capture() !== it) throw UhdHttpException(401) }
        require(!path.contains('?') && !path.contains('#') && !path.contains("://"))
        val relative = path.removePrefix("/").removePrefix("api/v1/stream/")
        val url = checkedBase(identity.server).newBuilder()
            .addPathSegments("api/v1/stream")
            .addEncodedPathSegments(relative)
            .apply { queries.forEach { (key, value) -> if (value != null) addQueryParameter(key, value) } }
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT)
            .header("Cache-Control", "no-store")
            .apply { if (identity.token.isNotEmpty()) header("Authorization", identity.token) }
            .method(method, if (method in setOf("POST", "PUT", "PATCH")) oneShotBody(body ?: JsonObject(emptyMap())) else null)
            .build()
        val result = httpClient.newCall(request).awaitJson()
        identity.owner?.let { if (sessions.capture() !== it) throw UhdHttpException(401) }
        return result
    }

    private suspend fun Call.awaitJson(): JsonElement = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("UHD network request failed"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (response.isRedirect) throw UhdHttpException(response.code)
                        val retry = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0)
                        if (!response.isSuccessful) throw UhdHttpException(response.code, retryAfterSeconds = retry)
                        val source = response.body.source()
                        source.request(MAX_JSON_BYTES + 1)
                        if (source.buffer.size > MAX_JSON_BYTES) throw SerializationException("UHD response exceeds size limit")
                        val root = json.parseToJsonElement(source.readUtf8()).jsonObject
                        if ((root["ok"] as? JsonPrimitive)?.booleanOrNull != true) throw UhdHttpException(502)
                        if (continuation.isActive) continuation.resume(root["data"] ?: JsonNull)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    private fun loginResult(data: JsonElement): UhdLogin {
        val obj = data.jsonObject
        val token = obj["token"].stringOrNull()?.takeIf { it.isNotBlank() } ?: throw SerializationException("UHD login token missing")
        val expires = obj["expires_at"].stringOrNull()?.takeIf { it.isNotBlank() } ?: throw SerializationException("UHD login expiry missing")
        return UhdLogin(token, expires)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val MAX_JSON_BYTES = 8L * 1024 * 1024

        // Login codes are consumed once. OkHttp may otherwise replay a POST after
        // HTTP 503 + Retry-After: 0 even with retryOnConnectionFailure disabled.
        private fun oneShotBody(body: JsonObject): RequestBody {
            val delegate = body.toString().toRequestBody(JSON)
            return object : RequestBody() {
                override fun contentType() = delegate.contentType()
                override fun contentLength() = delegate.contentLength()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
            }
        }

        /** Encode one opaque ID; a slash in an ID never becomes another route. */
        fun segment(raw: String): String = HttpUrl.Builder().scheme("https").host("localhost")
            .addPathSegment(raw).build().encodedPath.removePrefix("/")

        fun resolveResource(base: String, path: String): String? {
            if (path.isBlank()) return null
            val root = runCatching { checkedBase(base) }.getOrNull() ?: return null
            val resolved = root.resolve(path) ?: return null
            // Contract resource paths are relative to their authenticated access/delivery origin.
            if (root.scheme != resolved.scheme || root.host != resolved.host || root.port != resolved.port ||
                resolved.username.isNotEmpty() || resolved.password.isNotEmpty()) return null
            return resolved.toString()
        }

        /** Query credential is restricted to a resolved, contract-approved delivery origin. */
        fun authenticatedResource(base: String, path: String, token: String): String? =
            resolveResource(base, path)?.toHttpUrlOrNull()?.newBuilder()
                ?.setQueryParameter("token", token)?.build()?.toString()

        private fun checkedBase(server: String): HttpUrl {
            val parsed = server.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid UHD server address")
            require(parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null && parsed.fragment == null) {
                "Invalid UHD server address"
            }
            return parsed.newBuilder().encodedPath(parsed.encodedPath.trimEnd('/') + "/").build()
        }

        private fun defaultClient(sessions: SessionHolder): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
            // Never send a raw Authorization credential through an automatic redirect.
            .followRedirects(false).followSslRedirects(false).cache(null)
            .retryOnConnectionFailure(false)
            .addCleartextOriginGuard(sessions).build()
    }
}

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
