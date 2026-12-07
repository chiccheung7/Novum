package com.novum.tv.data.remote.danmu

import javax.inject.Inject
import javax.inject.Singleton
import com.novum.tv.core.network.ServerAddress
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Url
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * UHDNOW 弹幕服务接口（dandanplay v2 协议，经 UHD 网关代理）。
 *
 * 端点结构：`{服务器}/api/v1/danmu/{token}/api/v2/{方法}`——token 走 URL 路径
 * 而不是请求头，弹幕服务据此鉴权。协议与 dandanplay 官方 API 一致：
 *
 * - `match`：POST `{fileName}` → 按资源文件名自动匹配分集；
 * - `search/anime`：GET `?keyword=` → 按片名搜动画；
 * - `bangumi/{id}`：GET → 动画的分集列表；
 * - `comment/{episodeId}`：GET `?format=json` → 弹幕列表（`p` 字段 = 时间/模式/颜色）。
 *
 * 所有方法返回 [JsonObject]：该协议字段类型松散（`episodeId` 可能是字符串也可能是
 * 数字），强类型 DTO 会因个别服务端实现差异整批解析失败，由仓储层按字段逐个提取。
 */
interface DanmuApi {

    /** 按资源文件名匹配弹幕分集。 */
    @POST
    suspend fun match(@Url url: String, @Body body: JsonObject): JsonObject

    /** 按片名搜索动画。 */
    @GET
    suspend fun search(@Url url: String): JsonObject

    /** 取指定动画的分集列表。 */
    @GET
    suspend fun episodes(@Url url: String): JsonObject

    /** 取指定分集的弹幕列表。 */
    @GET
    suspend fun comments(@Url url: String): JsonObject
}

/**
 * 弹幕 API 客户端：共用 [DanmuApi]，每次通过绝对 URL 传入服务器与 token。
 *
 * 与 [com.novum.tv.data.remote.emby.EmbyClientFactory] 的差异：
 * - 鉴权走 URL 路径里的 token（弹幕服务自己的鉴权体系），不注入 Emby 头；
 * - 沿用网关兼容的浏览器 UA；403 仍按订阅、剩余流量和接入域名限制解释。
 */
@Singleton
class DanmuClient @Inject constructor(
    private val json: Json,
    private val holder: com.novum.tv.data.remote.emby.SessionHolder,
) {

    private val sharedApi: DanmuApi by lazy { create() }

    /** 弹幕服务的 URL 前缀（含 token）；未登录或地址无效时为 null。 */
    fun baseUrl(): String? {
        // Server + token form one identity: capture once so a concurrent account switch
        // cannot combine one server with another account's token.
        return danmuBaseUrl(holder.capture())
    }

    /**
     * Build a prefix from one immutable session identity. Internal for regression coverage.
     */
    internal fun danmuBaseUrl(session: com.novum.tv.data.remote.emby.SessionSnapshot): String? {
        val token = session.token
        if (session.server.isBlank() || token.isBlank()) return null
        // Every segment, including the opaque token, stays in the path before any routing query.
        return ServerAddress.resourceUrlBuilder(holder.uhdAccessServer(session), "api", "v1", "danmu", token, "api", "v2")
            ?.build()?.toString()
    }

    /**
     * 共用的 HTTP 客户端：连接池与线程池按进程复用。
     *
     * 弹幕服务的 token 在 URL 里，重新登录会换前缀；若按前缀各建一个
     * OkHttpClient，旧客户端连同连接池/调度器会一直留在内存里。
     */
    private val httpClient: OkHttpClient by lazy { danmuHttpClient(holder) }

    /** 所有请求均使用 @Url，无需按含 token 的前缀重复构建或缓存 API。 */
    fun api(): DanmuApi = sharedApi

    private fun create(): DanmuApi =
        Retrofit.Builder()
            // 实际请求全部通过 @Url 传入绝对地址；这里只满足 Retrofit 必填
            .baseUrl("https://localhost/")
            .client(httpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(DanmuApi::class.java)
}

/** One cooldown spans every endpoint, token and access origin used by this client. */
internal class DanmuCooldown(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var availableAtMillis = nowMillis()

    @Synchronized
    fun remainingSeconds(): Long {
        val remaining = availableAtMillis - nowMillis()
        return if (remaining <= 0L) 0L else 1L + (remaining - 1L) / 1_000L
    }

    @Synchronized
    fun extend(seconds: Long) {
        val now = nowMillis()
        val duration = if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else seconds * 1_000L
        val deadline = if (now > 0L && duration > Long.MAX_VALUE - now) Long.MAX_VALUE else now + duration
        availableAtMillis = maxOf(availableAtMillis, deadline)
    }
}

/** The contract uses delta-seconds; accept an HTTP-date as well without using wall time for cooldowns. */
internal fun danmuRetryAfterSeconds(value: String?, nowEpochMillis: Long = System.currentTimeMillis()): Long {
    val header = value?.trim().orEmpty()
    header.toLongOrNull()?.takeIf { it >= 0L }?.let { return it }
    val date = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("GMT")
        }.parse(header)
    }.getOrNull()
    if (date != null) {
        val delay = (date.time - nowEpochMillis).coerceAtLeast(0L)
        return delay / 1_000L + if (delay % 1_000L == 0L) 0L else 1L
    }
    // UHD restores one request every six seconds. Missing/invalid headers must not cause a retry burst.
    return 6L
}

internal fun danmuHttpClient(
    holder: com.novum.tv.data.remote.emby.SessionHolder,
    cooldown: DanmuCooldown = DanmuCooldown(),
): OkHttpClient = OkHttpClient.Builder()
    .cache(null)
    .connectTimeout(6, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .addInterceptor { chain ->
        val request = chain.request().newBuilder()
            .header("User-Agent", com.novum.tv.data.remote.emby.EmbyClientFactory.BROWSER_USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .build()
        val remaining = cooldown.remainingSeconds()
        val response = if (remaining > 0L) {
            danmuCooldownResponse(request, remaining)
        } else {
            chain.proceed(request)
        }
        val result = response.newBuilder().header("Cache-Control", "private, no-store")
        if (response.code == 429) {
            val waitSeconds = if (remaining > 0L) remaining else danmuRetryAfterSeconds(response.header("Retry-After"))
            // A blocked click reports the remaining wait; it must not restart or extend it.
            if (remaining == 0L) cooldown.extend(waitSeconds)
            result.header("Retry-After", waitSeconds.toString())
        }
        result.build()
    }
    .addCleartextOriginGuard(holder)
    .build()

private fun danmuCooldownResponse(request: Request, seconds: Long): Response = Response.Builder()
    .request(request)
    .protocol(Protocol.HTTP_1_1)
    .code(429)
    .message("Danmu rate limited")
    .header("Retry-After", seconds.toString())
    .body("{}".toResponseBody("application/json".toMediaType()))
    .build()
