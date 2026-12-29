package com.novum.tv.data.repository

import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.DanmuMatch
import java.text.Normalizer

/** 媒体库编号是播放目标。弹幕 ID 和列表顺序都不是集号。 */
data class DanmuTarget(val series: String?, val season: Int?, val number: Int) {
    private val title = series?.let(::seriesKey)?.takeIf(String::isNotEmpty)

    /** 只有不冲突的唯一候选可以直接加载。服务端只返回一条且没有编号时保留文件名匹配。 */
    internal fun fileMatch(matches: List<DanmuMatch>): DanmuMatch? {
        val compatible = matches.filter { match ->
            val anime = match.animeTitle
            // 第 0 季往往是特别篇，不能仅凭相同的集号关联到正片。
            if (season == 0 && seasonNumber(match.title) != 0) return@filter false
            (title == null || anime == null || seriesKey(anime) == title) &&
                compatibleSeason(anime) && compatibleSeason(match.title) &&
                (episodeNumber(match.title, match.episodeNumber)?.let { it == number } ?: (matches.size == 1))
        }
        if (season == null || compatible.size <= 1) return compatible.singleOrNull()
        return compatible.singleOrNull { seasonNumber(it.animeTitle) == season || seasonNumber(it.title) == season }
    }

    /** 先找明确标出本季的同名作品。无季标记的合集还要逐集核对季号。 */
    internal fun searchResult(animes: List<DanmuAnime>): DanmuAnime? {
        if (title == null || season == 0) return null
        val same = animes.filter { it.title?.let(::seriesKey) == title && compatibleSeason(it.title) }
        if (season == null) return same.singleOrNull()
        val specific = same.filter { seasonNumber(it.title) == season }
        return specific.ifEmpty { same }.singleOrNull()
    }

    /** 手动选择过的来源可使用另一种译名，但不能跨季或借用重复的集号。 */
    fun episodeIndex(episodes: List<DanmuEpisode>, requireSeason: Boolean = false): Int? {
        if (season == 0 || number <= 0) return null
        return episodes.indices.singleOrNull { index ->
            val row = episodes[index]
            episodeNumber(row.title, row.episodeNumber) == number && compatibleSeason(row.title) &&
                (!requireSeason || seasonNumber(row.title) == season)
        }
    }

    fun sourceCompatible(anime: DanmuAnime): Boolean = season != 0 && compatibleSeason(anime.title)

    internal fun needsSeasonOnEpisode(anime: DanmuAnime): Boolean =
        season != null && season > 1 && seasonNumber(anime.title) == null

    private fun compatibleSeason(text: String?): Boolean =
        season == null || seasonNumber(text)?.let { it == season } != false
}

private val seasonPattern = Regex(
    """第\s*([0-9一二三四五六七八九十两]+)\s*季|(?<![a-z])s(?:eason)?[ ._-]*(\d{1,3})(?!\d)""",
    RegexOption.IGNORE_CASE,
)
private val episodePattern = Regex(
    """第\s*([0-9零一二三四五六七八九十百两]+)\s*[集话話期回]|(?<![a-z])(?:e(?:p(?:isode)?)?|#)[ ._-]*(\d+)(?!\d)|^\s*(\d+)(?=$|[\s.:、-])""",
    RegexOption.IGNORE_CASE,
)
private val extraPattern = Regex(
    """(?:^|[\s\[【(])(?:sp(?:ecial)?|ova|oad|pv|op|ed)(?![a-z])|特别篇|特別篇|番外|预告|花絮|加更|彩蛋|总集篇|總集篇""",
    RegexOption.IGNORE_CASE,
)
private val fractionalOrRange = Regex(
    """(?:^|第|(?<![a-z])(?:e(?:p(?:isode)?)?|#))\s*\d+(?:\.\d|\s*[-~至]\s*\d)""", RegexOption.IGNORE_CASE,
)
private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
private fun seriesKey(text: String) = seasonPattern.replace(normalize(text), "").filter(Char::isLetterOrDigit).lowercase()
private fun seasonNumber(text: String?): Int? = text?.let { seasonPattern.find(normalize(it))?.number() }

/** null 表示没有编号，0 表示明确不属于可复用的正片。 */
private fun episodeNumber(title: String?, raw: String?): Int? {
    val text = normalize(title.orEmpty()).trim()
    if (extraPattern.containsMatchIn(text) || fractionalOrRange.containsMatchIn(text)) return 0
    val label = episodePattern.find(text)?.number()
    if (raw == null) return label
    val explicit = normalize(raw).trim().toIntOrNull() ?: return 0
    return if (label == null || label == explicit) explicit else 0
}

/** 标题只有单集名称时也显示服务端的集号，避免列表中出现一排无法辨认的名称。 */
fun DanmuEpisode.displayTitle(): String {
    val name = title ?: return episodeNumber ?: episodeId
    val number = episodeNumber ?: return name
    return if (episodePattern.containsMatchIn(normalize(name))) name else "$number · $name"
}

private fun MatchResult.number(): Int? {
    val digits = groupValues.drop(1).first { it.isNotEmpty() }
    digits.toIntOrNull()?.let { return it }
    var total = 0
    var digit = 0
    for (c in digits) {
        when (c) {
            '百', '十' -> {
                total += digit.coerceAtLeast(1) * if (c == '百') 100 else 10
                digit = 0
            }
            '两' -> digit = 2
            else -> digit = "零一二三四五六七八九".indexOf(c).takeIf { it >= 0 } ?: return null
        }
    }
    return total + digit
}
