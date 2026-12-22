package com.novum.tv.data.line

import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 一条可用线路。
 *
 * @param baseUrl 线路根地址（含 scheme 与端口，不带尾部斜杠）。
 * @param latencyMs API 响应延迟（Emby 使用 HEAD；UHDNow 使用已认证的 API GET，不是视频吞吐）；未测量或探测失败为 [Long.MAX_VALUE]。
 * @param name 线路显示名（官方 `data[].name`；递归兜底解析无 name 时为 null，
 *   展示层回退 [shortName]）。
 */
data class ServerLine(
    val baseUrl: String,
    val latencyMs: Long,
    val name: String? = null,
) {
    /** 展示用短名（去掉 scheme，便于信息面板一行放下）。 */
    val shortName: String get() = baseUrl.substringAfter("://")

    /** 展示名：官方名优先，无则回退域名短名。 */
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: shortName
}

internal data class UhdAccessDomain(val id: String, val line: ServerLine)

internal data class UhdDomainDirectory(val entries: List<UhdAccessDomain>, val discoveryResponse: ServerLine)

internal fun uhdAccessBaseUrl(value: String?): String? = value?.toHttpUrlOrNull()
    ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null }
    ?.toString()?.trimEnd('/')

/**
 * 多线路发现与 API 响应延迟测量，支持手动锁线和服务端线路名。
 *
 * Emby 通过 `GET /System/Ext/ServerDomains` 发现线路，并用
 * `HEAD /System/Info/Public` 测 API 响应时间；UHDNow 通过
 * `GET /api/v1/stream/playback/domains` 发现线路，并在每个接入域名发起已认证 GET。
 * Emby 线路响应会结构化提取 `data[].name/url`，不认识时递归兜底提取 http(s) URL。
 * 两类服务都按 API 响应时间升序排列；这不是视频吞吐测速。未被当前 HTTP 会话或固定线路授权的 HTTP
 * 地址只供线路选择器展示，不探测，也不会进入自动选线结果。
 *
 * 在线路列表中，手动锁定的线路置顶。Emby 切换媒体流地址，UHDNow 切换接入地址，
 * 并在每次播放前从该接入地址解析媒体交付地址。
 *
 * 容错原则：
 * - Emby 线路目录不可用时，回退到当前服务器；
 * - UHDNow 线路目录不可用时，由调用方处理请求错误；
 * - 结果进程内缓存 [CACHE_TTL_MS]；[invalidate] 供手动切线后强制重探。
 */
@Singleton
class LineProbe @Inject constructor(
    private val clients: EmbyApiProvider,
    private val sessionHolder: SessionHolder,
    private val logger: NovumLogger,
    private val uhdClient: UhdNowClient? = null,
) {

    private class CacheEntry(val at: Long, owner: SessionSnapshot, val lines: List<ServerLine>) {
        private val session = WeakReference(owner)

        fun isFresh(owner: SessionSnapshot, now: Long): Boolean =
            session.get() === owner && now - at < CACHE_TTL_MS
    }

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /**
     * 取线路列表：手动锁线置顶（且不被 exclude 过滤），其余按延迟升序。
     * [onDiscovered] 在目录发现完成后回调一次，适合先渲染线路列表，再等待延迟探测。
     *
     * @param excludeBaseUrl 需要排除的线路（换线重试时排除刚失败的那条；
     *   仅在未手动锁线时生效——锁定的线路用户点名要用的，不给自动换线让位）。
     * @param includeUnapprovedHttp 线路选择器可设为 true，以展示需用户确认的 HTTP 线路；
     *   该选项不会触发未授权 HTTP 请求。
     */
    suspend fun lines(
        excludeBaseUrl: String? = null,
        pinnedLine: String? = null,
        pinnedLineCleartextConfirmed: Boolean = false,
        includeUnapprovedHttp: Boolean = false,
        onDiscovered: ((List<ServerLine>) -> Unit)? = null,
    ): List<ServerLine> {
        val owner = sessionHolder.capture()
        return withContext(Dispatchers.IO) {
            val key = owner.playbackPrefsNamespace() ?: return@withContext emptyList()
            if (sessionHolder.capture() !== owner) return@withContext emptyList()
            sessionHolder.setPinnedLineCleartextPermission(pinnedLine, key, pinnedLineCleartextConfirmed)
            val now = System.currentTimeMillis()
            val cached = cache[key]?.takeIf { it.isFresh(owner, now) }?.lines
            val base = cached?.also { onDiscovered?.invoke(it) } ?: probe(owner, onDiscovered)
            if (sessionHolder.capture() !== owner) return@withContext emptyList()
            if (cached == null && owner.serviceKind != ServiceKind.UhdNow) cache[key] = CacheEntry(now, owner, base)
            val eligible = if (includeUnapprovedHttp) base else base.filter {
                sessionHolder.isCleartextAllowed(it.baseUrl)
            }
            val pinned = pinnedLine?.takeIf {
                it.isNotBlank() && (includeUnapprovedHttp || sessionHolder.isCleartextAllowed(it))
            }
            val pinnedEntry = pinned?.let { url -> eligible.find { it.baseUrl == url } }
            val rest = eligible.filter {
                (excludeBaseUrl == null || it.baseUrl != excludeBaseUrl) && it.baseUrl != pinned
            }
            // 锁线已由调用方核对账号归属；暂未发现/下线的同账号线路仍尊重手动选择。
            listOfNotNull(pinnedEntry ?: pinned?.let { ServerLine(it, Long.MAX_VALUE) }) + rest
        }
    }

    /** 手动切线后强制重探（清缓存；TTL 内的测速数据随线路变化失去意义）。 */
    fun invalidate() {
        sessionHolder.playbackPrefsNamespace()?.let(cache::remove)
    }

    /** A single discovery also measures the account origin when it is an advertised line. */
    internal suspend fun discoverUhdDomains(owner: SessionSnapshot): UhdDomainDirectory {
        val client = checkNotNull(uhdClient)
        val identity = client.identity(owner.accountServer.ifBlank { owner.server }, owner.token).copy(owner = owner)
        val started = System.nanoTime()
        val domains = client.domains(identity)
        val response = ServerLine(
            checkNotNull(uhdAccessBaseUrl(identity.server)),
            ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1L),
        )
        val entries = domains.mapNotNull { it as? JsonObject }
            .sortedBy { (it["sort_order"] as? JsonPrimitive)?.intOrNull ?: 0 }
            .mapNotNull { row ->
                val id = (row["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val base = uhdAccessBaseUrl((row["domain"] as? JsonPrimitive)?.contentOrNull)
                    ?: return@mapNotNull null
                val name = (row["name"] as? JsonPrimitive)?.contentOrNull
                UhdAccessDomain(id, ServerLine(base, Long.MAX_VALUE, name))
            }.distinctBy { it.line.baseUrl }
        return UhdDomainDirectory(entries, response)
    }

    /** Rank the currently advertised access lines. Stable sorting preserves server order on ties. */
    internal suspend fun rankUhdDomains(
        owner: SessionSnapshot,
        directory: UhdDomainDirectory,
        excludeBaseUrl: String? = null,
    ): List<ServerLine> = withContext(Dispatchers.IO) {
        val client = uhdClient ?: return@withContext emptyList()
        val key = owner.playbackPrefsNamespace() ?: return@withContext emptyList()
        if (owner.serviceKind != ServiceKind.UhdNow || sessionHolder.capture() !== owner) return@withContext emptyList()
        val candidates = directory.entries.map { it.line }
        val now = System.currentTimeMillis()
        val cached = cache[key]?.takeIf { entry ->
            entry.isFresh(owner, now) &&
                entry.lines.map { it.baseUrl }.toSet() == candidates.map { it.baseUrl }.toSet()
        }
        val measured = directory.discoveryResponse
        val cachedLatencies = cached?.lines?.associate { it.baseUrl to it.latencyMs }.orEmpty()
        val ranked = coroutineScope {
            candidates.filter { it.baseUrl != excludeBaseUrl }.map { line ->
                async {
                    val latency = when {
                        !sessionHolder.isCleartextAllowed(line.baseUrl) -> Long.MAX_VALUE
                        cachedLatencies.containsKey(line.baseUrl) -> cachedLatencies.getValue(line.baseUrl)
                        measured.baseUrl == line.baseUrl -> measured.latencyMs
                        else -> measureUhdLatency(client, owner, line.baseUrl)
                    }
                    line.copy(latencyMs = latency)
                }
            }.awaitAll().sortedBy { it.latencyMs }
        }
        if (sessionHolder.capture() !== owner) return@withContext emptyList()
        if (ranked.size == candidates.size) cache[key] = CacheEntry(cached?.at ?: now, owner, ranked)
        ranked
    }

    /** 发现线路并测量 API 响应时间。 */
    private suspend fun probe(
        owner: SessionSnapshot,
        onDiscovered: ((List<ServerLine>) -> Unit)? = null,
    ): List<ServerLine> {
        if (owner.serviceKind == ServiceKind.UhdNow) {
            if (uhdClient == null) return emptyList()
            val directory = discoverUhdDomains(owner)
            onDiscovered?.invoke(directory.entries.map { it.line })
            return rankUhdDomains(owner, directory)
        }
        val server = owner.server
        if (owner.serviceKind == ServiceKind.Jellyfin) {
            return listOf(ServerLine(server.trimEnd('/'), Long.MAX_VALUE)).also { onDiscovered?.invoke(it) }
        }
        val discovered = runCatchingSuspend {
            linesFromJson(clients.api(server, owner).serverDomains(), server)
        }.getOrElse {
            logger.w("LineProbe", "ServerDomains 不可用，退化为单线路")
            listOf(ServerLine(server.trimEnd('/'), 0L))
        }.ifEmpty {
            // Some compatible Emby endpoints return an empty object while the
            // current server remains perfectly usable. Treat that response as
            // a single current route instead of exposing an empty picker.
            listOf(ServerLine(server.trimEnd('/'), 0L))
        }
        onDiscovered?.invoke(discovered.map { it.copy(latencyMs = Long.MAX_VALUE) })
        if (discovered.size == 1) {
            // 单线路无需为了排序额外联网；0 是发现阶段的占位值，不能当作实测最快。
            return discovered.map { it.copy(latencyMs = Long.MAX_VALUE) }
        }
        return coroutineScope {
            discovered.map { line ->
                async(Dispatchers.IO) {
                    if (sessionHolder.isCleartextAllowed(line.baseUrl)) {
                        line.copy(latencyMs = measureLatency(line.baseUrl))
                    } else {
                        line.copy(latencyMs = Long.MAX_VALUE)
                    }
                }
            }.awaitAll()
                .sortedBy { it.latencyMs }
                .also { logger.d("LineProbe", "线路延迟排序: " + it.joinToString { l -> "${l.latencyMs}ms" }) }
        }
    }

    /**
     * HEAD 请求测 API 响应头耗时；非 2xx/失败返回 [Long.MAX_VALUE]（排到最后）。
     *
     * 用 HttpURLConnection 而非 OkHttp：探测发生在 IO 线程，避免为 3 条线路
     * 引入新的客户端实例与连接池。
     */
    private fun measureLatency(baseUrl: String): Long {
        if (!sessionHolder.isCleartextAllowed(baseUrl)) return Long.MAX_VALUE
        val start = System.nanoTime()
        return runCatching {
            val connection = (URL("$baseUrl/System/Info/Public").openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                useCaches = false
                instanceFollowRedirects = false
            }
            try {
                if (connection.responseCode !in 200..299) Long.MAX_VALUE
                else ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1L)
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(Long.MAX_VALUE)
    }

    private suspend fun measureUhdLatency(client: UhdNowClient, owner: SessionSnapshot, baseUrl: String): Long {
        if (!sessionHolder.isCleartextAllowed(baseUrl)) return Long.MAX_VALUE
        val identity = runCatching { client.identity(baseUrl, owner.token).copy(owner = owner) }.getOrNull()
            ?: return Long.MAX_VALUE
        val start = System.nanoTime()
        return try {
            withTimeoutOrNull(PROBE_TIMEOUT_MS.toLong()) { client.domains(identity) }
                ?: return Long.MAX_VALUE
            ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    private companion object {
        /** 线路列表缓存时长。 */
        const val CACHE_TTL_MS = 10 * 60 * 1000L

        /** 单线路测速超时。 */
        const val PROBE_TIMEOUT_MS = 2_000
    }
}

/**
 * 从线路接口的 JSON 提取线路（纯函数，便于单测）。
 *
 * 两级解析：
 * 1. **官方结构**（docs.uhdnow.com/partner/emby-ext-domains）：`ok` 为真且
 *    `data` 为数组 → 逐项取 `name` + `url`；
 * 2. **递归兜底**：结构不认识时扫描所有层级的字符串，凡 http(s) 开头即候选
 *    线路（无 name，展示回退域名短名）——服务端扩展版本繁多，唯一稳定的
 *    语义是「里面出现的 http(s) 字符串就是线路」。
 *
 * 两条路径都把当前服务器地址补进列表并去重（用户登录用的地址永远是候选）。
 *
 * @param element 接口返回的 JSON。
 * @param server 当前服务器地址（作为兜底线路，排最后）。
 * @return 规范化（去尾部斜杠）后的线路，当前服务器在最后。
 */
fun linesFromJson(element: JsonElement, server: String): List<ServerLine> {
    val out = mutableListOf<ServerLine>()
    val official = parseOfficial(element)
    if (official != null) {
        out += official
    } else {
        val urls = mutableListOf<String>()
        collectHttpUrls(element, urls)
        out += urls.map { ServerLine(it, 0L) }
    }
    out += ServerLine(server, 0L)
    val seen = mutableSetOf<String>()
    return out
        .map { it.copy(baseUrl = it.baseUrl.trimEnd('/')) }
        .filter { it.baseUrl.isNotBlank() && seen.add(it.baseUrl) }
}

/** 官方结构解析：`{ ok: true, data: [{ name, url }] }`；结构不符返回 null。 */
private fun parseOfficial(element: JsonElement): List<ServerLine>? {
    val obj = element as? JsonObject ?: return null
    if (obj["ok"]?.let { (it as? JsonPrimitive)?.contentOrNull } != "true") return null
    val data = obj["data"] as? JsonArray ?: return null
    return data.mapNotNull { entry ->
        val fields = entry as? JsonObject ?: return@mapNotNull null
        val url = fields["url"]?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: return@mapNotNull null
        ServerLine(
            baseUrl = url,
            latencyMs = 0L,
            name = fields["name"]?.let { (it as? JsonPrimitive)?.contentOrNull },
        )
    }
}

/** 递归收集 http(s) 字符串（兜底路径）。 */
private fun collectHttpUrls(element: JsonElement, out: MutableList<String>) {
    when (element) {
        is JsonPrimitive -> {
            val text = element.contentOrNull ?: return
            if (text.startsWith("http://") || text.startsWith("https://")) out += text
        }

        is JsonArray -> element.forEach { collectHttpUrls(it, out) }
        is JsonObject -> element.values.forEach { collectHttpUrls(it, out) }
    }
}
