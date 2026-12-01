package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.settings.AppSettings
import java.util.Locale

/** 只在选轨可唯一确认、且没有条目字幕记忆时自动采纳 ASS 烧录。 */
internal fun MediaSourceDto.automaticAssBurnInIndex(
    settings: AppSettings,
    remembered: ItemPlaybackPrefsStore.ItemPrefs?,
): Int? {
    if (!settings.assBurnIn || !settings.subtitleEnabledByDefault || remembered?.subtitleDisabled == true ||
        remembered?.subtitleTrack != null || remembered?.serverSubtitleStreamIndex != null
    ) return null
    val subtitles = MediaStreams.filter { it.Type == "Subtitle" }
    fun defaultTrack(): MediaStreamDto? = if (DefaultSubtitleStreamIndex != null) {
        subtitles.singleOrNull { it.Index == DefaultSubtitleStreamIndex }
    } else {
        subtitles.singleOrNull { it.IsDefault } ?: subtitles.singleOrNull()
    }
    val scored = subtitles.map { it to it.languagePreferenceScore(settings.subtitleLanguage) }
    val bestScore = scored.maxOfOrNull { it.second } ?: 0
    // 与播放器语言偏好一致；同分时不猜，保留本地选轨与调节能力。
    val selected = if (bestScore > 0) scored.filter { it.second == bestScore }.singleOrNull()?.first
        else defaultTrack()
    val index = selected?.Index?.takeIf { it >= 0 } ?: return null
    if (subtitles.count { it.Index == index } != 1) return null
    return index.takeIf { selected.Codec?.lowercase(Locale.ROOT) in setOf("ass", "ssa") }
}

private fun MediaStreamDto.languagePreferenceScore(preference: String): Int {
    val language = Language.orEmpty().lowercase(Locale.ROOT)
    val label = listOfNotNull(DisplayTitle, Title).joinToString(" ").lowercase(Locale.ROOT)
    val traditional = language in setOf("zht", "cht", "zh-tw", "zh-hk", "zh-hant") ||
        listOf("繁", "traditional", "hant", "cht").any(label::contains)
    val simplified = language in setOf("zhs", "chs", "zh-cn", "zh-hans") ||
        listOf("简", "簡", "simplified", "hans", "chs").any(label::contains)
    val dual = listOf("双语", "中英", "简英").any(label::contains)
    val chinese = traditional || simplified || dual || language in setOf("zh", "chi", "zho")
    return when (preference.lowercase(Locale.ROOT)) {
        "" -> 0
        "chi", "zho", "zhs", "chs", "zh", "zh-cn", "zh-hans" -> when {
            traditional && !simplified -> 0
            simplified -> 400
            chinese -> 200
            else -> 0
        }
        "zht", "cht", "zh-tw", "zh-hant" -> when {
            simplified && !traditional -> 0
            traditional -> 400
            chinese -> 200
            else -> 0
        }
        "zhdual" -> when { dual -> 500; simplified -> 300; chinese -> 100; else -> 0 }
        else -> if (Locale.forLanguageTag(language).language == Locale.forLanguageTag(preference).language) 300 else 0
    }
}
