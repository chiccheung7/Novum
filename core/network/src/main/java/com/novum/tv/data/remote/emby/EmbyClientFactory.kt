package com.novum.tv.data.remote.emby

import com.novum.tv.core.network.ServerAddress
import com.novum.tv.data.session.ServiceKind
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * 按地址提供 [EmbyApi] 的能力抽象，便于在单元测试中替换为假实现。
 */
interface EmbyApiProvider {
    /**
     * 获取指定服务器的 API。
     *
     * @param baseUrl 规范化后的地址（不含尾部斜杠）。
     */
    fun api(baseUrl: String): EmbyApi

    /** Bind an operation to one captured session, including calls that have not started executing. */
    fun api(baseUrl: String, session: SessionSnapshot): EmbyApi = api(baseUrl)
}

/**
 * 按服务器地址与请求会话身份构建并缓存 [EmbyApi]。
 *
 * 为什么按地址缓存：多线路场景下用户可能切换到另一台服务器，
 * 每个 baseUrl 与会话组合需要独立 Retrofit 实例；缓存复用 Retrofit 的方法解析结果。
 * 所有实例共用一个 OkHttpClient。绑定会话的实例始终使用其捕获的身份。
 *
 * @param json 全局 JSON 配置（忽略未知字段，兼容不同 Emby 版本）。
 * @param sessionHolder 提供 Token 与设备 id。
 */
@Singleton
class EmbyClientFactory @Inject constructor(
    private val json: Json,
    private val sessionHolder: SessionHolder,
) : EmbyApiProvider {

    // SessionSnapshot is a data class, but equal credentials in a new login are
    // a distinct request identity. Null represents the unbound login/discovery API.
    private class ApiKey(val baseUrl: String, private val owner: SessionSnapshot?) {
        override fun equals(other: Any?): Boolean =
            other is ApiKey && baseUrl == other.baseUrl && owner === other.owner

        override fun hashCode(): Int = 31 * baseUrl.hashCode() + System.identityHashCode(owner)
    }

    // Bound and unbound APIs share one budget, including callers retaining old sessions.
    private val cache = object : LinkedHashMap<ApiKey, EmbyApi>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ApiKey, EmbyApi>?): Boolean =
            size > MAX_CACHED_APIS
    }

    private val httpClient: OkHttpClient by lazy { createHttpClient() }

    /**
     * 获取指定服务器的 API。
     *
     * @param baseUrl 规范化后的地址（不含尾部斜杠）。
     */
    override fun api(baseUrl: String): EmbyApi = cachedApi(baseUrl, owner = null)

    override fun api(baseUrl: String, session: SessionSnapshot): EmbyApi = cachedApi(baseUrl, session)

    private fun cachedApi(baseUrl: String, owner: SessionSnapshot?): EmbyApi {
        val key = ApiKey(ServerAddress.toBaseUrl(baseUrl), owner)
        return synchronized(cache) {
            cache.getOrPut(key) { createApi(key.baseUrl, httpClient, owner) }
        }
    }

    private fun createHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            // 电视盒子网络抖动常见，连接超时不宜过长，避免登录页长时间无反馈
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val builder = chain.request().newBuilder()
                    // UHDNOW 网关会拦截没有浏览器 UA 的请求（直接 403），必须伪装成浏览器
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Accept", "application/json")
                chain.proceed(builder.build())
            }
            .addEmbySessionAuthentication(sessionHolder, includeClientDescription = true)
            .addCleartextOriginGuard(sessionHolder)
            .build()

    private fun createApi(baseUrl: String, client: OkHttpClient, owner: SessionSnapshot? = null): EmbyApi {
        val base = ServerAddress.toBaseUrl(baseUrl).toHttpUrl()
        return Retrofit.Builder()
            .baseUrl(base)
            .callFactory(Call.Factory { request ->
                val session = owner ?: sessionHolder.capture()
                val builder = request.newBuilder().tag(SessionSnapshot::class.java, session)
                if (session.serviceKind == ServiceKind.Jellyfin) builder.url(request.url.jellyfinApiUrl(base))
                client.newCall(builder.build())
            })
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(EmbyApi::class.java)
    }

    companion object {
        internal const val MAX_CACHED_APIS = 8

        /**
         * 网关白名单 UA。
         *
         * 部分 Emby 托管商（如 UHDNOW）在 nginx 层按 UA 过滤，默认的 `okhttp/x.y.z`
         * 会被直接 403；这里统一使用桌面 Chrome 的 UA。
         */
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0 Safari/537.36"
    }
}
