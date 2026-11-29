package com.novum.tv.data.repository

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.network.toNovumError
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeRow
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.TimeZone
import kotlin.math.ln
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * 首页 Hero 单库候选池组装与并发区块工具。
 *
 * 单库去重、加权随机排序与并发拉取容错；会话池稳定性由 HomeHeroPool 维护。
 */

/**
 * Hero 候选池容量，提供足够多的轮播条目。
 */
internal const val HERO_LIMIT = 16

/**
 * 继续观看行容量：resume 上限 12 + NextUp 递补，全行截到 16——
 * 宽卡行过长会让图片解码堆积（快滚降载只救急不救常态）。
 */
internal const val HOME_ROW_RESUME_LIMIT = 16

/**
 * Hero 换池种子提供者：显式换池或 TTL 到期后生成新种子。公开仅为让 :app 单测
 * 注入固定种子获得确定性输出（跨模块 internal 不可见），请勿在生产代码改写。
 *
 */
var DefaultMediaRepository.heroSeedProvider: () -> Long
    get() = _heroSeedProvider
    set(value) { _heroSeedProvider = value }

internal var _heroSeedProvider: () -> Long = { kotlin.random.Random.nextLong() }

/** 源库取更大的候选池；可见最新行仍只展示 18 条。 */
internal const val HERO_CANDIDATE_LIMIT = 96
internal const val HOME_LATEST_ROW_LIMIT = 18

/**
 * Hero 只从指定源库取样，按本次请求的新种子洗牌。
 * 仅保留有背景图且不带动画题材/标签的条目，按 id 去重并限制候选池容量。
 *
 * 候选不足 [HERO_LIMIT] 条时返回全部可用条目。
 */
internal fun heroCandidates(items: List<ItemDto>): List<ItemDto> {
    // 同一条目的稀疏副本不能绕过另一份 DTO 已明确给出的动画标签。
    val animationIds = items.filter { it.hasAnimationLabel() }.mapNotNull { it.Id }.toSet()
    // 源库也可能重复下发同一条目；保留信息完整度评分较高的 DTO。
    val bestById = LinkedHashMap<String, ItemDto>()
    items.forEach { dto ->
        val id = dto.Id?.takeIf { it.isNotBlank() } ?: return@forEach
        if (id in animationIds) return@forEach
        if (dto.Type != "Movie" && dto.Type != "Series") return@forEach
        if (dto.BackdropImageTags.firstOrNull()?.isNotBlank() != true) return@forEach
        val existing = bestById[id]
        if (existing == null || scoreOf(dto) > scoreOf(existing)) {
            bestById[id] = dto
        }
    }
    return bestById.values.toList()
}

internal fun heroRotationPool(items: List<ItemDto>): List<ItemDto> =
    weightedHeroOrder(heroCandidates(items), System.currentTimeMillis(), emptyMap()).take(HERO_LIMIT)

/** Episodes in either continue-watching endpoint reserve their entire series identity. */
internal fun ItemDto.heroIdentity(): String? = when (Type) {
    "Episode" -> SeriesId?.takeIf { it.isNotBlank() }
    else -> Id?.takeIf { it.isNotBlank() }
}

/** Weighted sampling without replacement: old/low-rated items remain eligible. */
internal fun weightedHeroOrder(items: List<ItemDto>, nowMs: Long, exposures: Map<String, Long>): List<ItemDto> {
    val random = Random(_heroSeedProvider())
    val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return items.map { item ->
        val date = sequenceOf(item.DateLastMediaAdded, item.DateCreated, item.PremiereDate)
            .mapNotNull { value -> value?.let { runCatching { dateFormat.parse(it.take(10))?.time }.getOrNull() } }
            .maxOrNull()
        val ageDays = date?.let { ((nowMs - it).coerceAtLeast(0L) / 86_400_000.0) }
        val freshness = ageDays?.let { 1.0 + 1.2 / (1.0 + it / 30.0) } ?: 1.0
        val completeness = 1.0 + scoreOf(item) * 0.06
        val rating = 1.0 + (item.CommunityRating?.takeIf { it.isFinite() }?.coerceIn(0f, 10f) ?: 5f) * 0.015
        val lastShown = exposures[item.Id]
        val exposure = if (lastShown != null && nowMs - lastShown < 86_400_000L) 0.35 else 1.0
        val watched = if (item.UserData?.Played == true || (item.UserData?.PlayedPercentage ?: 0.0) >= 100.0) 0.25 else 1.0
        val weight = freshness * completeness * rating * exposure * watched
        item to (-ln(random.nextDouble().coerceAtLeast(0.000000001)) / weight)
    }.sortedBy { it.second }.map { it.first }
}

/** 只依据明确的题材/内容标签，不从片名推断动画；该限制只用于 Hero。 */
internal fun ItemDto.hasAnimationLabel(): Boolean =
    (Genres.asSequence() + Tags.asSequence()).any { it.trim().lowercase(Locale.ROOT) in ANIMATION_LABELS }

private val ANIMATION_LABELS = setOf("动画", "動畫", "动漫", "動漫", "animation", "anime")

/** 条目信息完整度打分（Hero 去重时保留信息更全的那份）。 */
private fun scoreOf(dto: ItemDto): Int =
    (if (dto.CommunityRating != null) 4 else 0) +
        (if (dto.OfficialRating != null) 2 else 0) +
        (if (dto.ProductionYear != null) 1 else 0) +
        (if (dto.Overview != null) 1 else 0)

/**
 * 确定性 Fisher–Yates 洗牌：同 (输入, seed) 恒同输出。
 * 显式种子让测试可重复，生产每次请求使用新种子。
 */
internal fun <T> List<T>.seededShuffle(seed: Long): List<T> {
    val list = toMutableList()
    val rng = kotlin.random.Random(seed)
    for (i in list.size - 1 downTo 1) {
        val j = rng.nextInt(i + 1)
        list[i] = list[j].also { list[j] = list[i] }
    }
    return list
}

/**
 * 并发拉取的容错封装：区块接口失败时返回 null，不让单点异常扩散到整页。
 *
 * @param block 区块请求。
 */
internal fun <T> CoroutineScope.asyncOrNull(block: suspend () -> T): Deferred<T?> = async {
    try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        // A failed optional block may be tolerated, but an expired session must
        // reach the repository so the UI can offer re-authentication instead
        // of showing a convincing but empty home page.
        if (throwable.toNovumError() is NovumError.Unauthorized) throw throwable
        null
    }
}

/** 空列表转 null，界面据此跳过空区块。 */
internal fun List<HomeEntry>.toRow(id: String): HomeRow? =
    takeIf { isNotEmpty() }?.let { HomeRow(id = id, items = it) }
