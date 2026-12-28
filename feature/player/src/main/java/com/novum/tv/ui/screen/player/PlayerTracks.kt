package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.core.player.subtitleLabel
import java.util.Locale

/** The outgoing player can still hold identical track groups when the version changes. */
internal fun prepareTrackSelection(
    player: Player,
    remembered: ItemPlaybackPrefsStore.ItemPrefs?,
    enabledByDefault: Boolean,
) {
    val current = player.trackSelectionParameters
    val builder = current.buildUpon()
    if (remembered?.subtitleTrack?.sourceId != null) builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
    if (remembered?.audioTrack?.sourceId != null) builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
    // Only the new item's onTracksChanged can confirm a detail-page subtitle selection.
    val enabled = shouldEnableSubtitles(remembered, enabledByDefault, preparedPlayer = null)
    val next = builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled).build()
    if (current != next) player.trackSelectionParameters = next
}

private fun shouldEnableSubtitles(
    remembered: ItemPlaybackPrefsStore.ItemPrefs?,
    enabledByDefault: Boolean,
    preparedPlayer: Player?,
): Boolean {
    if (remembered?.subtitleDisabled == true) return false
    if (enabledByDefault) return true
    val ref = remembered?.subtitleTrack ?: return false
    return ref.sourceId == null || (preparedPlayer != null && trackTarget(preparedPlayer, C.TRACK_TYPE_TEXT, ref) != null)
}

/** Reset the TEXT gate for every plan so an earlier local subtitle choice cannot leak. */
internal fun applySubtitleEnabledState(
    player: Player,
    remembered: ItemPlaybackPrefsStore.ItemPrefs?,
    enabledByDefault: Boolean,
): Boolean {
    val enabled = shouldEnableSubtitles(remembered, enabledByDefault, player)
    if ((C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes) == enabled) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled).build()
    }
    return enabled
}

/** The media item's tag follows actual playback, including fallback and same-player plan replacement. */
internal fun currentSubtitleLabel(player: Player): String {
    return player.subtitleLabel()
}

internal fun canSelectTrack(player: Player, option: TrackOption, isText: Boolean): Boolean {
    if (!option.supported) return false
    if (option.id == TEXT_OFF_ID) return isText
    val parts = option.id.split(':')
    val groupIndex = parts.getOrNull(0)?.toIntOrNull() ?: return false
    val trackIndex = parts.getOrNull(1)?.toIntOrNull() ?: return false
    val group = player.currentTracks.groups.getOrNull(groupIndex) ?: return false
    if (option.runtimeGroup != null && option.runtimeGroup != group.mediaTrackGroup) return false
    return group.type == (if (isText) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO) &&
        trackIndex in 0 until group.length && group.isTrackSupported(trackIndex)
}

/** Validate before updating the recovery snapshot; stale/unsupported rows must not replace memory. */
internal fun selectManualTrack(
    player: Player, option: TrackOption, isText: Boolean, remember: () -> Unit,
): Boolean {
    if (!canSelectTrack(player, option, isText)) return false
    remember()
    selectTrack(player, option, isText)
    return true
}

/**
 * 恢复条目记忆的字幕轨（手动改过的选项按条目记忆）：
 * 「关闭字幕」记忆 → 关文本轨；具体轨记忆 → 按「标题+语言」定位钉选。
 *
 * @return 字幕是否由记忆接管（接管则语言偏好/zhdual 不再介入）。
 */
internal fun applyRememberedSubtitle(
    player: Player,
    remembered: ItemPlaybackPrefsStore.ItemPrefs?,
): Boolean {
    if (remembered == null) return false
    if (remembered.subtitleDisabled) {
        if (C.TRACK_TYPE_TEXT !in player.trackSelectionParameters.disabledTrackTypes) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
        return true
    }
    val ref = remembered.subtitleTrack ?: return false
    val applied = overrideTrackByRef(player, C.TRACK_TYPE_TEXT, ref)
    if (applied && C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
    }
    return applied
}

/** 恢复条目记忆的音轨；无记忆或轨不匹配（换版本后轨道变了）时不动。 */
internal fun applyRememberedAudio(player: Player, remembered: ItemPlaybackPrefsStore.ItemPrefs?) {
    remembered?.audioTrack?.let { overrideTrackByRef(player, C.TRACK_TYPE_AUDIO, it) }
}

/**
 * 按「标题+语言」记忆定位轨道组并钉选（与手动切轨同机制）。
 *
 * 目标组已选中时直接返回 true（防 onTracksChanged 回写参数造成事件循环）；
 * 找不到匹配组返回 false（回落语言偏好路径）。
 */
private fun overrideTrackByRef(
    player: Player,
    type: Int,
    ref: ItemPlaybackPrefsStore.TrackRef,
): Boolean {
    val target = trackTarget(player, type, ref) ?: return false
    if (target.group.isTrackSelected(target.index)) return true
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(type)
        .setOverrideForType(TrackSelectionOverride(target.group.mediaTrackGroup, target.index))
        .build()
    return true
}

private fun trackTarget(player: Player, type: Int, ref: ItemPlaybackPrefsStore.TrackRef): TrackTarget? {
    val sourceId = ref.sourceId
    if (sourceId != null && (sourceId.isBlank() || sourceId != player.activePlaybackPlan()?.mediaSourceId)) return null
    val groups = player.currentTracks.groups.filter { it.type == type }
    if (sourceId == null) {
        // Player memory has the runtime format ID. Preserve the legacy fallback for older records.
        return ref.formatId?.let { id -> groups.firstMatchingTrack { it.id == id && trackMatchesRef(it, ref) } }
            ?: groups.firstMatchingTrack { trackMatchesRef(it, ref) }
    }
    // Server stream indices and Media3 indices differ. A second match, even if unsupported,
    // makes it impossible to tell which track the user picked on the details page.
    var target: TrackTarget? = null
    for (group in groups) {
        for (index in 0 until group.length) {
            if (!trackMatchesRef(group.getTrackFormat(index), ref)) continue
            if (target != null || !group.isTrackSupported(index)) return null
            target = TrackTarget(group, index)
        }
    }
    return target
}

/**
 * 记忆命中判定：容器原始标题（[ItemPlaybackPrefsStore.TrackRef.rawLabel]）相等为主，
 * 语言码与声道数做次级校验。
 *
 * 新记录比对 `Format.label`（容器没给标题时两边都是空串，改由语言/声道定位）——
 * 内嵌音/字幕轨通常没有 Format.label，旧实现拿「展示名 == Format.label」比对，
 * 这类轨的记忆永远恢复不了；旧记录（无 rawLabel）仍按展示名比对，行为与此前一致。
 */
internal fun trackMatchesRef(
    format: Format,
    ref: ItemPlaybackPrefsStore.TrackRef,
): Boolean {
    if (ref.sourceId != null) {
        if (ref.channels != null && format.channelCount != ref.channels) return false
        val title = EngineTrackContinuity.normalizeLabel(ref.rawLabel ?: ref.label)
        if (title != EngineTrackContinuity.normalizeLabel(format.label)) return false
        val language = EngineTrackContinuity.normalizeLanguage(ref.language?.trim()?.substringBefore('&')?.substringBefore(' '))
        val actual = EngineTrackContinuity.normalizeLanguage(format.language)
        return language.isEmpty() || language == actual || ('-' !in language && actual.substringBefore('-') == language)
    }
    val labelMatches = if (ref.rawLabel != null) {
        format.label.orEmpty() == ref.rawLabel
    } else {
        format.label == ref.label
    }
    val languageMatches = ref.language == null || format.language == ref.language
    val channelsMatch = ref.channels == null || format.channelCount == ref.channels
    return labelMatches && languageMatches && channelsMatch
}

/** Chinese scripts must be matched explicitly; ISO chi/zh alone cannot distinguish 简/繁. */
internal fun applySubtitleLanguagePreference(player: Player, preferredLanguage: String) {
    if (preferredLanguage.isBlank()) return
    var target: TrackTarget? = null
    var bestScore = 0
    player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEach { group ->
        for (index in 0 until group.length) {
            if (!group.isTrackSupported(index)) continue
            val score = subtitleLanguageScore(group.getTrackFormat(index), preferredLanguage)
            if (score > bestScore) {
                bestScore = score
                target = TrackTarget(group, index)
            }
        }
    }
    val chosen = target ?: return
    if (chosen.group.isTrackSelected(chosen.index)) return
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setOverrideForType(TrackSelectionOverride(chosen.group.mediaTrackGroup, chosen.index))
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()
}

/** 设置沿用 Emby 三字母语言码，播放器可能给出两字母码或带地区的语言标签。 */
internal fun subtitleLanguageTag(preference: String): String? = when (val tag = EngineTrackContinuity.normalizeLanguage(preference)) {
    "", "zhdual" -> null
    "zhs", "chs", "zh", "zh-cn", "zh-hans" -> "zh-Hans"
    "zht", "cht", "zh-tw", "zh-hant" -> "zh-Hant"
    else -> tag
}

internal fun subtitleLanguageScore(format: Format, preference: String): Int {
    val language = EngineTrackContinuity.normalizeLanguage(format.language)
    val label = format.label.orEmpty().lowercase()
    val traditional = language in setOf("zht", "cht", "zh-tw", "zh-hk", "zh-hant") ||
        listOf("繁", "traditional", "hant", "cht").any(label::contains)
    val simplified = language in setOf("zhs", "chs", "zh-cn", "zh-hans") ||
        listOf("简", "簡", "simplified", "hans", "chs").any(label::contains)
    val dual = DUAL_SUBTITLE_TITLE_KEYWORDS.any(label::contains)
    val chinese = traditional || simplified || dual || language == "zh"
    return when (val tag = subtitleLanguageTag(preference)) {
        "zh-Hans" -> when { traditional && !simplified -> 0; simplified -> 400; chinese -> 200; else -> 0 }
        "zh-Hant" -> when { simplified && !traditional -> 0; traditional -> 400; chinese -> 200; else -> 0 }
        null -> if (preference.trim().equals("zhdual", true)) when { dual -> 500; simplified -> 300; chinese -> 100; else -> 0 } else 0
        else -> if (language.substringBefore('-') == tag.substringBefore('-')) 300 else 0
    }
}

/**
 * 应用一条轨道选择。
 *
 * @param player 播放器。
 * @param option 目标轨道；[TEXT_OFF_ID] 表示关闭字幕。
 * @param isText true=字幕，false=音轨。
 */
internal fun selectTrack(player: Player, option: TrackOption, isText: Boolean) {
    if (!canSelectTrack(player, option, isText)) return
    val params = player.trackSelectionParameters.buildUpon()
    if (option.id == TEXT_OFF_ID) {
        params.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        player.trackSelectionParameters = params.build()
        return
    }
    val parts = option.id.split(":")
    val groupIndex = parts.getOrNull(0)?.toIntOrNull() ?: return
    val trackIndex = parts.getOrNull(1)?.toIntOrNull() ?: return
    val group = player.currentTracks.groups.getOrNull(groupIndex) ?: return
    val expectedType = if (isText) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
    if (group.type != expectedType || trackIndex !in 0 until group.length || !group.isTrackSupported(trackIndex)) return
    // Keep exactly one manual override for this type; leave other track types intact.
    params.clearOverridesOfType(expectedType)
    params.setOverrideForType(
        TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
    )
    if (isText) params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
    player.trackSelectionParameters = params.build()
}

private data class TrackTarget(val group: Tracks.Group, val index: Int)

/** 自适应轨道组可以包含多个格式，选项与记忆都必须定位到组内实际索引。 */
private fun List<Tracks.Group>.firstMatchingTrack(predicate: (Format) -> Boolean): TrackTarget? {
    for (group in this) {
        for (index in 0 until group.length) {
            if (group.isTrackSupported(index) && predicate(group.getTrackFormat(index))) return TrackTarget(group, index)
        }
    }
    return null
}

internal fun buildTrackOptions(
    tracks: Tracks,
    type: Int,
    audioFallback: String,
    textFallback: String,
    channelsTemplate: String,
): List<TrackOption> = buildList {
    tracks.groups.forEachIndexed { groupIndex, group ->
        if (group.type != type) return@forEachIndexed
        for (trackIndex in 0 until group.length) {
            val format = group.getTrackFormat(trackIndex)
            add(
                TrackOption(
                    id = "$groupIndex:$trackIndex",
                    label = buildTrackLabel(format, type, audioFallback, textFallback, channelsTemplate),
                    selected = group.isTrackSelected(trackIndex),
                    language = format.language,
                    rawLabel = format.label.orEmpty(),
                    formatId = format.id,
                    runtimeGroup = group.mediaTrackGroup,
                    sampleMimeType = format.sampleMimeType,
                    supported = group.isTrackSupported(trackIndex),
                    channels = if (type == C.TRACK_TYPE_AUDIO) format.channelCount.takeIf { it > 0 } else null,
                    codec = if (type == C.TRACK_TYPE_AUDIO) audioCodecLabel(format) else null,
                ),
            )
        }
    }
}

/**
 * 轨道展示名：优先容器 label → 语言本地名 → 类型兜底；多声道音轨补声道数。
 * 兜底文案与声道模板由调用方在组合期解析后传入（本函数不在组合上下文）。
 */
internal fun buildTrackLabel(
    format: Format,
    type: Int,
    audioFallback: String,
    textFallback: String,
    channelsTemplate: String,
): String {
    val base = format.label?.takeIf { it.isNotBlank() }
        ?: format.language
            ?.takeIf { it.isNotBlank() && it != "und" }
            ?.let { Locale.forLanguageTag(it).displayLanguage }
        ?: if (type == C.TRACK_TYPE_AUDIO) audioFallback else textFallback
    return if (type == C.TRACK_TYPE_AUDIO && format.channelCount > 2) {
        "$base · ${String.format(channelsTemplate, format.channelCount)}"
    } else {
        base
    }
}

/**
 * 音轨编码展示名：从 Media3 [Format] 的 codec/MIME 提取并规范化。
 * 与详情页音频徽章同口径；无编码信息时返回 null（不占用行尾位置）。
 */
internal fun audioCodecLabel(format: Format): String? {
    val mime = format.sampleMimeType ?: format.codecs
    val raw = mime
        ?.substringAfterLast('/', missingDelimiterValue = mime)
        ?.substringBefore(',')
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: return null
    return when (raw.uppercase()) {
        "TRUEHD", "MLP" -> "TrueHD"
        "EAC3", "EC-3" -> "E-AC3"
        "AC3" -> "AC-3"
        "DTS-HD", "DTSHD" -> "DTS-HD"
        "DTSX" -> "DTS:X"
        "VORBIS" -> "Vorbis"
        "OPUS" -> "Opus"
        else -> raw.uppercase()
    }
}

/** 双语轨标题关键词（服务端 DisplayTitle 常见写法）。 */
private val DUAL_SUBTITLE_TITLE_KEYWORDS = listOf("双语", "中英", "简英")

/** 字幕「关闭」项的稳定 id。 */
internal const val TEXT_OFF_ID = "text:off"

private val atmosLabel = Regex("""(?i)(?<![a-z])(?:atmos|joc)(?![a-z])|全景声""")
private val negatedAtmos = Regex("""(?i)(?:(?<![a-z])(?:no|non|not|without)|无|非|不含)[ _-]*(?:dolby|杜比)?[ _-]*(?:atmos|joc|全景声)""")

/** A manifest may include the video codec too. Never borrow JOC from an alternate audio codec. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun String.hasJocCodec(): Boolean {
    if (',' !in this) return trim().equals("ec+3", ignoreCase = true)
    if (!contains("ec+3", ignoreCase = true)) return false
    val audio = split(',').singleOrNull { !MimeTypes.isVideo(MimeTypes.getMediaMimeType(it.trim())) }
    return audio?.trim().equals("ec+3", ignoreCase = true)
}

/** Identifies the selected track, independent of PCM versus passthrough speaker output. */
internal fun Format.isAtmosTrack(): Boolean {
    if (sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC) return true
    if (sampleMimeType != MimeTypes.AUDIO_E_AC3 && sampleMimeType != MimeTypes.AUDIO_TRUEHD) return false
    if (sampleMimeType == MimeTypes.AUDIO_E_AC3 && codecs?.hasJocCodec() == true) return true
    val title = label ?: return false
    return atmosLabel.containsMatchIn(title) && !negatedAtmos.containsMatchIn(title)
}

/**
 * Media3 merges sidecar subtitles with the main source. MergingMediaPeriod prefixes both
 * the group and its formats with the source index, but the decoder still sees the original
 * format. Only the primary source can supply video/audio. Keep all other IDs opaque.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Tracks.Group.matchesDecoderId(track: Format, decoderId: String): Boolean {
    val id = track.id ?: return false
    if (id == decoderId) return true
    return decoderId.isNotBlank() && mediaTrackGroup.id.startsWith("0:") &&
        id.startsWith("0:") && id.length == decoderId.length + 2 && id.endsWith(decoderId)
}

/** A decoder may still report the previous format while a new selection is loading. */
internal fun Tracks.selectedVideoFormat(active: Format?): Format? {
    var only: Format? = null
    var count = 0
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        for (index in 0 until group.length) {
            if (!group.isTrackSelected(index)) continue
            val track = group.getTrackFormat(index)
            if (track == active) return active
            val activeId = active?.id
            if (activeId != null && group.matchesDecoderId(track, activeId) &&
                track.sampleMimeType == active.sampleMimeType &&
                (track.codecs == null || active.codecs == null || track.codecs == active.codecs) &&
                (track.height <= 0 || active.height <= 0 || track.height == active.height)
            ) return active
            only = track
            count++
        }
    }
    return only.takeIf { count == 1 }
}

private fun Format.acceptsAudioRefinement(active: Format): Boolean {
    if (language != null && active.language != null && language != active.language) return false
    if (channelCount > 0 && active.channelCount > 0 && channelCount != active.channelCount) return false
    return sampleMimeType == active.sampleMimeType ||
        (sampleMimeType == MimeTypes.AUDIO_E_AC3 && active.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC)
}

/** An adaptive selection can include multiple tracks. Only the active one identifies its format. */
internal fun Tracks.hasSelectedAtmos(active: Format?): Boolean {
    var selected: Format? = null
    var count = 0
    val activeId = active?.id?.takeIf { it.isNotBlank() }
    var activeSelection: Format? = null
    var idMatches = 0
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (index in 0 until group.length) {
            val track = group.getTrackFormat(index)
            val isSelected = group.isTrackSelected(index)
            if (activeId != null && group.matchesDecoderId(track, activeId)) {
                idMatches++
                if (isSelected) activeSelection = track
            }
            if (!isSelected) continue
            if (track == active) return track.isAtmosTrack()
            selected = track
            count++
        }
    }
    // A decoder can refine the manifest format after preparation. Its previous track can also
    // linger while switching, so only accept new evidence from an unambiguous selected ID.
    if (active != null && idMatches == 1) {
        val match = activeSelection ?: return false
        return match.acceptsAudioRefinement(active) && (match.isAtmosTrack() || active.isAtmosTrack())
    }
    if (count != 1 || selected == null) return false
    if (active == null) return selected.isAtmosTrack()
    if (selected.id != null && active.id != null && selected.id != active.id) return false
    return selected.sampleMimeType == active.sampleMimeType && selected.isAtmosTrack()
}
