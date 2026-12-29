package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.network.ServerAddress
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.danmu.DanmuClient
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuComment
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.DanmuMatch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import retrofit2.HttpException

/**
 * 弹幕仓储：UHDNOW 弹幕服务的匹配/搜索/取弹幕。
 *
 * 弹幕是 UHD 原生能力（Emby 协议没有），只在 UHDNOW 服务器上可用；
 * 弹幕错误只更新弹幕状态，不改变播放或媒体账户会话。
 */
interface DanmuRepository {

    /**
     * 按资源文件名自动匹配弹幕分集。
     *
     * @param fileName 资源文件名（PlaybackInfo 里 MediaSource 的 Path/Name）。
     * @return 服务端确认的候选分集，按返回顺序排列。
     */
    suspend fun match(fileName: String): NovumResult<List<DanmuMatch>>

    /** 按片名搜索动画（手动匹配入口）。 */
    suspend fun searchAnime(keyword: String): NovumResult<List<DanmuAnime>>

    /** 取指定动画的分集列表（手动匹配选定动画后）。 */
    suspend fun episodes(bangumiId: String): NovumResult<List<DanmuEpisode>>

    /** 取指定分集的弹幕列表（已按时间排序）。 */
    suspend fun comments(episodeId: String): NovumResult<List<DanmuComment>>
}

/**
 * 默认实现：直连 UHDNOW 弹幕端点（dandanplay v2 协议）。
 *
 * 鉴权说明：token 由 [DanmuClient] 拼进 URL 路径；Emby 协议 token 能否通过
 * 弹幕服务校验属于服务端行为，HTTP 状态按弹幕契约解释，不触发媒体账户登出。
 */
@Singleton
class DefaultDanmuRepository @Inject constructor(
    private val client: DanmuClient,
    private val mediaStrings: com.novum.tv.data.text.MediaStrings,
    private val logger: NovumLogger,
    private val dispatchers: DispatcherProvider,
) : DanmuRepository {

    override suspend fun match(fileName: String): NovumResult<List<DanmuMatch>> =
        danmuResult(mediaStrings, logger, TAG) {
            val response = client.api().match(
                url = requireUrl("match").build().toString(),
                body = buildJsonObject { put("fileName", fileName) },
            )
            withContext(dispatchers.default) { parseMatches(response) }
        }

    override suspend fun searchAnime(keyword: String): NovumResult<List<DanmuAnime>> =
        danmuResult(mediaStrings, logger, TAG) {
            val response = client.api().search(
                url = requireUrl("search", "anime").setQueryParameter("keyword", keyword).build().toString(),
            )
            withContext(dispatchers.default) { parseAnimes(response) }
        }

    override suspend fun episodes(bangumiId: String): NovumResult<List<DanmuEpisode>> =
        danmuResult(mediaStrings, logger, TAG) {
            val response = client.api().episodes(
                url = requireUrl("bangumi", bangumiId).build().toString(),
            )
            withContext(dispatchers.default) { parseEpisodes(response) }
        }

    override suspend fun comments(episodeId: String): NovumResult<List<DanmuComment>> =
        danmuResult(mediaStrings, logger, TAG) {
            val response = client.api().comments(
                url = requireUrl("comment", episodeId).setQueryParameter("format", "json").build().toString(),
            )
            // Retrofit resumes the caller's context; up to 200k rows must not be sorted on Main.
            withContext(dispatchers.default) {
                val context = currentCoroutineContext()
                parseComments(response) { context.ensureActive() }
            }
        }

    /** Capture the prefix once; endpoint paths must precede the server's routing query. */
    private fun requireUrl(vararg pathSegments: String): HttpUrl.Builder =
        ServerAddress.resourceUrlBuilder(client.baseUrl() ?: throw DanmuUnavailableException(), *pathSegments)
            ?: throw DanmuUnavailableException()
}

/** 日志标签（弹幕请求失败留痕）。 */
private const val TAG = "DanmuRepo"

/** Missing credentials are a local danmu failure, never a media-account logout signal. */
class DanmuUnavailableException : Exception("danmu session unavailable")

/**
 * 专用 HTTP 映射保留 401/403/404 的服务含义；429 的剩余等待由客户端统一执行。
 * 路径含凭据：日志和返回的领域错误均不携带原始异常、URL 或响应正文。
 * CancellationException 原样抛出。
 */
private suspend fun <T> danmuResult(
    mediaStrings: com.novum.tv.data.text.MediaStrings,
    logger: NovumLogger,
    tag: String,
    block: suspend () -> T,
): NovumResult<T> =
    try {
        NovumResult.Success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unavailable: DanmuUnavailableException) {
        NovumResult.Failure(NovumError.Server(401, mediaStrings.danmuHttpError(401)))
    } catch (http: HttpException) {
        val code = http.code()
        val message = if (code == 429) {
            val seconds = http.response()?.headers()?.get("Retry-After")?.toLongOrNull()
            seconds?.let(mediaStrings::danmuRateLimited) ?: mediaStrings.danmuRateLimited()
        } else {
            mediaStrings.danmuHttpError(code)
        }
        logger.w(tag, "Danmu request failed (HTTP $code)")
        NovumResult.Failure(NovumError.Server(code, message))
    } catch (error: Exception) {
        val sanitized = when (error.toNovumError()) {
            is NovumError.Network -> NovumError.Network()
            is NovumError.Parse -> NovumError.Parse()
            else -> NovumError.Unknown()
        }
        logger.w(tag, "Danmu request failed (${sanitized.javaClass.simpleName})")
        NovumResult.Failure(sanitized)
    }

// ---- 协议解析（纯函数，单测直接覆盖）----

/** 只有服务端确认匹配时才使用候选。播放器根据当前剧名和季集信息消歧。 */
internal fun parseMatches(response: JsonObject): List<DanmuMatch> {
    if (response.parsedBoolean("isMatched") != true) return emptyList()
    return response.objList("matches").take(200).mapNotNull { row ->
        DanmuMatch(
            episodeId = row.idValue("episodeId") ?: return@mapNotNull null,
            title = row.textValue("episodeTitle"),
            animeTitle = row.textValue("animeTitle"),
            episodeNumber = row.textValue("episodeNumber"),
        )
    }.distinctBy { it.episodeId }
}

/** 解析 search/anime 响应：`{animes: [{bangumiId, animeTitle}]}`（上限 200 条）。 */
internal fun parseAnimes(response: JsonObject): List<DanmuAnime> =
    response.objList("animes").take(200).mapNotNull { row ->
        val bangumiId = row.idValue("bangumiId") ?: return@mapNotNull null
        DanmuAnime(bangumiId, row.textValue("animeTitle"))
    }.distinctBy { it.bangumiId }

/** 解析 bangumi 响应：`{bangumi: {episodes: [{episodeId, episodeTitle}]}}`（上限 2000 条）。 */
internal fun parseEpisodes(response: JsonObject): List<DanmuEpisode> {
    val bangumi = response["bangumi"] as? JsonObject ?: return emptyList()
    return bangumi.objList("episodes").take(2000).mapNotNull { row ->
        val episodeId = row.idValue("episodeId") ?: return@mapNotNull null
        DanmuEpisode(episodeId, row.textValue("episodeTitle"), row.textValue("episodeNumber"))
    }.distinctBy { it.episodeId }
}

/**
 * 解析 comment 响应：`{comments: [{p: "秒,模式,颜色,…", m: "文本"}]}`
 *
 * dandanplay 的 `p` 字段至少三段：时间（秒）、模式（1/4/5）、颜色（RGB）。
 * 解析口径与 UHDNOW 官方网页播放器一致：非法时间/模式丢弃、控制字符清洗、
 * 文本截 160 字、总量上限 20 万条（超过视为服务端异常，整批拒绝）。
 */
internal fun parseComments(response: JsonObject, checkActive: () -> Unit = {}): List<DanmuComment> {
    checkActive()
    val rows = (response["comments"] as? JsonArray) ?: throw IllegalStateException("comments missing")
    require(rows.size <= MAX_COMMENTS) { "Too many danmu comments" }
    val parsed = ArrayList<DanmuComment>(rows.size)
    for (index in rows.indices) {
        if (index % COMMENT_CHECK_INTERVAL == 0) checkActive()
        val row = rows[index] as? JsonObject ?: continue
        val fields = row.textValue("p")?.split(',') ?: continue
        val seconds = fields.getOrNull(0)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in 0.0..MAX_SECONDS } ?: continue
        val mode = fields.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in DANMU_MODES } ?: continue
        val color = fields.getOrNull(2)?.toLongOrNull()
            ?.takeIf { it in 0L..0xFFFFFFL } ?: 0xFFFFFFL
        val text = row.textValue("m")
            ?.replace(CONTROL_CHARS, "")
            ?.trim()
            ?.take(MAX_TEXT_LENGTH)
            ?.takeIf { it.isNotBlank() } ?: continue
        parsed += DanmuComment(
            text = text,
            timeMs = (seconds * 1000).toLong(),
            mode = mode,
            color = 0xFF000000L or color,
        )
    }
    checkActive()
    var comparisons = 0
    // Sorting can dominate an unsorted episode. Check inside its comparator as
    // well, and keep the stable in-place sort instead of copying the whole list.
    parsed.sortWith { left, right ->
        if (comparisons++ % COMMENT_CHECK_INTERVAL == 0) checkActive()
        left.timeMs.compareTo(right.timeMs)
    }
    checkActive()
    return parsed
}

/** Bound cancellation latency without a context lookup for every row/comparison. */
private const val COMMENT_CHECK_INTERVAL = 256

/** 服务端接受的弹幕模式：1=滚动 4=底部 5=顶部。 */
internal val DANMU_MODES = setOf(1, 4, 5)

/** 单集弹幕总量上限（超过视为服务端异常）。 */
internal const val MAX_COMMENTS = 200_000

/** 弹幕时间上限（7 天，协议口径）。 */
internal const val MAX_SECONDS = 604_800.0

/** 单条弹幕文本上限。 */
internal const val MAX_TEXT_LENGTH = 160

/** 文本清洗：控制字符（含换行/制表符，弹幕是单行文本）。 */
internal val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")

/** id 字段取值：字符串（长度 ≤ 256）或正整数，都规范成 String。 */
internal fun JsonObject.idValue(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    val text = primitive.contentOrNull ?: primitive.longOrNull?.toString() ?: return null
    return text.takeIf { it.length in 1..256 }
}

internal fun JsonObject.textValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.take(300)

internal fun JsonObject.parsedBoolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.objList(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
