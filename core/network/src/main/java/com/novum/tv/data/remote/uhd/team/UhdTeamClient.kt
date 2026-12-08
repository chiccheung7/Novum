package com.novum.tv.data.remote.uhd.team

import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.uhd.UhdNowClient
import java.io.IOException
import java.security.MessageDigest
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

/** A management credential is never constructed from the current playback session. */
data class TeamCredential(val baseUrl: String, val apiKey: String, val revision: Long = 0) {
    override fun toString() = "TeamCredential(redacted)"
}

class TeamHttpException(val status: Int, val retryAfterSeconds: Long? = null) : IOException("Team request failed (HTTP $status)")

@Singleton
class UhdTeamClient(private val json: Json, private val http: OkHttpClient) {
    @Inject constructor(json: Json) : this(json, defaultHttp())
    private val cooldowns = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 16
    }

    suspend fun overview(credential: TeamCredential): JsonObject = request(credential, "GET", "").objectValue()
    suspend fun members(credential: TeamCredential, query: Map<String, String?>): JsonObject =
        request(credential, "GET", "members", query = query).objectValue()
    suspend fun member(credential: TeamCredential, id: String): JsonObject =
        request(credential, "GET", "members/${UhdNowClient.segment(id)}").objectValue()
    suspend fun createMember(credential: TeamCredential, body: JsonObject): JsonObject =
        request(credential, "POST", "members", body).objectValue()
    suspend fun updateMember(credential: TeamCredential, id: String, body: JsonObject): JsonObject =
        request(credential, "PATCH", "members/${UhdNowClient.segment(id)}", body).objectValue()
    suspend fun deleteMember(credential: TeamCredential, id: String) { request(credential, "DELETE", "members/${UhdNowClient.segment(id)}") }
    suspend fun setPassword(credential: TeamCredential, id: String, body: JsonObject) {
        request(credential, "PUT", "members/${UhdNowClient.segment(id)}/password", body)
    }
    suspend fun setTraffic(credential: TeamCredential, id: String, body: JsonObject): JsonObject =
        request(credential, "PUT", "members/${UhdNowClient.segment(id)}/traffic-usage", body).objectValue()
    suspend fun updateSettings(credential: TeamCredential, body: JsonObject): JsonObject =
        request(credential, "PATCH", "settings", body).objectValue()
    suspend fun covers(credential: TeamCredential): JsonArray =
        request(credential, "GET", "collections") as? JsonArray ?: throw SerializationException("Team covers missing")
    suspend fun resetCover(credential: TeamCredential, id: String) {
        request(credential, "DELETE", "collections/${UhdNowClient.segment(id)}/cover")
    }

    /** Preview uses a dedicated transport and sends the management key only to its own origin. */
    suspend fun coverImage(credential: TeamCredential, path: String): ByteArray {
        val base = base(credential.baseUrl)
        val url = base.resolve(path) ?: throw IllegalArgumentException("Invalid cover address")
        require(base.scheme == url.scheme && base.host == url.host && base.port == url.port && url.username.isEmpty() && url.password.isEmpty()) {
            "封面地址与团队管理地址不同源，不能使用管理凭证预览。"
        }
        return execute(Request.Builder().url(url).headers(credential).get().build(), binary = true) as ByteArray
    }

    private suspend fun request(credential: TeamCredential, method: String, path: String, body: JsonObject? = null,
        query: Map<String, String?> = emptyMap()): JsonElement {
        val url = base(credential.baseUrl).newBuilder().addPathSegments("api/v2/team")
            .apply { if (path.isNotEmpty()) addEncodedPathSegments(path); query.forEach { (key, value) -> if (value != null) addQueryParameter(key, value) } }.build()
        val request = Request.Builder().url(url).headers(credential)
            .header("Accept", "application/json")
            .method(method, if (method in setOf("POST", "PATCH", "PUT")) oneShotBody(body ?: JsonObject(emptyMap())) else null).build()
        return execute(request, binary = false) as JsonElement
    }

    private fun Request.Builder.headers(credential: TeamCredential): Request.Builder {
        require(credential.apiKey.isNotBlank() && credential.apiKey.all { it.code in 32..126 }) { "请输入有效的平台 API Key。" }
        return header("Authorization", credential.apiKey).header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT)
            .header("Cache-Control", "no-store")
    }

    private suspend fun execute(request: Request, binary: Boolean): Any = suspendCancellableCoroutine { continuation ->
        val cooldownKey = MessageDigest.getInstance("SHA-256").digest(request.header("Authorization").orEmpty().toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val waitNanos = synchronized(cooldowns) { cooldowns[cooldownKey]?.let { it - System.nanoTime() } ?: 0L }
        if (waitNanos > 0) {
            continuation.resumeWithException(TeamHttpException(429, (waitNanos + 999_999_999) / 1_000_000_000))
            return@suspendCancellableCoroutine
        }
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("团队管理网络请求失败，请稍后重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!response.isSuccessful || response.isRedirect) {
                            val seconds = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0)
                            if (response.code == 429 && seconds != null) synchronized(cooldowns) {
                                val nanos = runCatching { Math.multiplyExact(seconds, 1_000_000_000L) }.getOrDefault(Long.MAX_VALUE)
                                cooldowns[cooldownKey] = runCatching { Math.addExact(System.nanoTime(), nanos) }.getOrDefault(Long.MAX_VALUE)
                            }
                            throw TeamHttpException(response.code, seconds)
                        }
                        val source = response.body.source()
                        source.request(MAX_BYTES + 1)
                        if (source.buffer.size > MAX_BYTES) throw SerializationException("Team response exceeds size limit")
                        val value: Any = if (binary) source.readByteArray() else {
                            val root = json.parseToJsonElement(source.readUtf8()).objectValue()
                            if ((root["ok"] as? JsonPrimitive)?.booleanOrNull != true) throw TeamHttpException(502)
                            root["data"] ?: JsonNull
                        }
                        if (continuation.isActive) continuation.resume(value)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val MAX_BYTES = 8L * 1024 * 1024

        // Management mutations may create or alter server state. Prevent OkHttp from
        // replaying a consumed request body after a retryable transport failure.
        private fun oneShotBody(body: JsonObject): RequestBody {
            val delegate = body.toString().toRequestBody(JSON)
            return object : RequestBody() {
                override fun contentType() = delegate.contentType()
                override fun contentLength() = delegate.contentLength()
                override fun isOneShot() = true
                override fun writeTo(sink: okio.BufferedSink) = delegate.writeTo(sink)
            }
        }

        fun canonicalBase(value: String): String = base(value).toString().trimEnd('/')
        private fun base(value: String): HttpUrl {
            val url = value.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("请输入用户后台提供的团队 API 地址。")
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
                "团队管理 API 地址必须为 HTTPS，且不能包含凭证、查询参数或片段。"
            }
            val cleanPath = url.encodedPath.trimEnd('/').removeSuffix("/api/v2/team")
            return url.newBuilder().encodedPath("$cleanPath/").build()
        }
        private fun defaultHttp() = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).cache(null)
            .retryOnConnectionFailure(false).build()
    }
}

private fun JsonElement.objectValue() = this as? JsonObject ?: throw SerializationException("Team response object missing")
