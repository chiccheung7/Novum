package com.novum.tv.data.repository

import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.DanmuEpisode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 同季手选来源优先。每一步只在未命中时继续，限流、鉴权或网络错误均直接返回。 */
suspend fun DanmuRepository.resolveDanmu(
    fileName: String?,
    target: DanmuTarget?,
    savedSource: String?,
    allowSearch: Boolean,
    sameSession: () -> Boolean,
): NovumResult<DanmuEpisode?> {
    val unmatched = NovumResult.Success(null)
    if (!sameSession()) return unmatched
    if (target != null && savedSource != null) {
        val rows = episodes(savedSource)
        currentCoroutineContext().ensureActive()
        if (!sameSession()) return unmatched
        if (rows is NovumResult.Failure) return rows
        val list = rows.valueOrNull().orEmpty()
        val index = target.episodeIndex(list)
        if (index != null) return NovumResult.Success(list[index])
    }
    if (!fileName.isNullOrBlank() && sameSession()) {
        val result = match(fileName)
        currentCoroutineContext().ensureActive()
        if (!sameSession()) return unmatched
        if (result is NovumResult.Failure) return result
        val matches = result.valueOrNull().orEmpty()
        val chosen = if (target == null) matches.firstOrNull() else target.fileMatch(matches)
        if (chosen != null) return NovumResult.Success(DanmuEpisode(chosen.episodeId, chosen.title, chosen.episodeNumber))
    }
    if (!allowSearch || target == null || target.season == 0 || !sameSession()) return unmatched
    val series = target.series?.trim()?.takeIf { it.isNotEmpty() } ?: return unmatched
    val results = searchAnime(series)
    currentCoroutineContext().ensureActive()
    if (!sameSession()) return unmatched
    if (results is NovumResult.Failure) return results
    val anime = target.searchResult(results.valueOrNull().orEmpty()) ?: return unmatched
    if (anime.bangumiId == savedSource || !sameSession()) return unmatched
    val rows = episodes(anime.bangumiId)
    currentCoroutineContext().ensureActive()
    if (!sameSession()) return unmatched
    return rows.map { list -> target.episodeIndex(list, target.needsSeasonOnEpisode(anime))?.let(list::get) }
}
