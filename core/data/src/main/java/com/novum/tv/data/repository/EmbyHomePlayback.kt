package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeRow

/** 续播与下一集只合并一次。推荐排除范围还包括被行长度上限截掉的条目。 */
internal class EmbyHomePlayback(resume: List<ItemDto>?, nextUp: List<ItemDto>?) {
    private val watching = resume.orEmpty().filterNot { it.isPlaybackComplete() }
    private val upcoming = nextUp.orEmpty().filterNot { it.isPlaybackComplete() }
    val reserved = (watching + upcoming).mapNotNull { it.heroIdentity() }.toSet()
    private val entries: List<Pair<ItemDto, Boolean>>

    init {
        // 先移除网关返回的已完播记录，避免它遮住下一集。剧集只留一张，续播优先。
        val ids = watching.mapNotNull { it.Id }.toSet()
        val series = watching.mapNotNull { it.SeriesId }.toSet()
        val next = upcoming.filter { it.Id !in ids && it.SeriesId !in series }
        entries = (watching.map { it to false } + next.map { it to true })
            .distinctBy { (dto, _) -> dto.SeriesId ?: dto.Id }
            .take(HOME_ROW_RESUME_LIMIT)
    }

    fun row(server: String, strings: MediaStrings, libraryLogos: List<Map<String, String>> = emptyList()): HomeRow? {
        if (entries.isEmpty()) return null
        val logos = buildMap {
            libraryLogos.forEach { putAll(it) }
            rememberLogos(upcoming)
            rememberLogos(watching)
        }
        return entries.mapNotNull { (dto, isNextUp) ->
            dto.toHomeEntry(server, strings, logos)?.copy(isNextUp = isNextUp)
        }.toRow(HOME_ROW_RESUME)
    }
}

internal fun List<ItemDto>.homeLogoTags(): Map<String, String> = buildMap { rememberLogos(this@homeLogoTags) }

/** 同剧的另一集可能提供唯一的标志，按图片所属条目匹配版本。 */
private fun MutableMap<String, String>.rememberLogos(items: List<ItemDto>) {
    for (dto in items) {
        val itemId = dto.Id
        val ownTag = dto.ImageTags["Logo"]
        if (!itemId.isNullOrBlank() && !ownTag.isNullOrBlank()) put(itemId, ownTag)
        val parentId = dto.ParentLogoItemId
        val parentTag = dto.ParentLogoImageTag
        if (!parentId.isNullOrBlank() && !parentTag.isNullOrBlank()) put(parentId, parentTag)
    }
}
