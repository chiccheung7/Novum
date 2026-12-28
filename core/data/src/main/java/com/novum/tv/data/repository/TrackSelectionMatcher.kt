package com.novum.tv.data.repository

import com.novum.tv.model.MediaTrackOption
import java.text.Normalizer
import java.util.Locale

/** 详情页和播放器共用语言、标题及声道规则。轨道列表重排后仍按内容识别手选项。 */
object TrackSelectionMatcher {
    private val whitespace = Regex("\\s+")
    private val languageAliases = mapOf(
        "chi" to "zh", "zho" to "zh", "ger" to "de", "deu" to "de",
        "fre" to "fr", "fra" to "fr", "dut" to "nl", "nld" to "nl",
        "cze" to "cs", "ces" to "cs", "gre" to "el", "ell" to "el",
        "rum" to "ro", "ron" to "ro", "slo" to "sk", "slk" to "sk",
        "alb" to "sq", "sqi" to "sq", "arm" to "hy", "hye" to "hy",
        "baq" to "eu", "eus" to "eu", "bur" to "my", "mya" to "my",
        "geo" to "ka", "kat" to "ka", "ice" to "is", "isl" to "is",
        "mac" to "mk", "mkd" to "mk", "may" to "ms", "msa" to "ms",
        "per" to "fa", "fas" to "fa", "tib" to "bo", "bod" to "bo",
        "wel" to "cy", "cym" to "cy",
    )
    private val iso3ToIso2: Map<String, String> by lazy {
        buildMap {
            Locale.getISOLanguages().forEach { code ->
                runCatching { Locale.forLanguageTag(code).isO3Language.lowercase(Locale.ROOT) }
                    .getOrNull()?.let { put(it, code.lowercase(Locale.ROOT)) }
            }
            putAll(languageAliases)
        }
    }

    fun normalizeLabel(value: String?): String = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC)
        .trim().lowercase(Locale.ROOT).replace(whitespace, " ")

    fun normalizeLanguage(value: String?): String {
        val parts = value.orEmpty().trim().substringBefore('&').substringBefore(' ').replace('_', '-').lowercase(Locale.ROOT)
            .split('-').filter { it.isNotBlank() }
        if (parts.isEmpty() || parts.first() == "und") return ""
        return listOf(iso3ToIso2[parts.first()] ?: parts.first()).plus(parts.drop(1)).joinToString("-")
    }

    fun languageMatches(preferred: String?, actual: String?): Boolean {
        val expected = normalizeLanguage(preferred)
        if (expected.isBlank()) return true
        val observed = normalizeLanguage(actual)
        if (observed.isBlank()) return false
        if (expected == observed) return true
        return '-' !in expected && observed.substringBefore('-') == expected
    }

    fun audioLanguageTag(preference: String): String = when (val tag = normalizeLanguage(preference)) {
        "zht" -> "zh" // 旧版本还区分简繁音轨。
        else -> tag
    }

    fun subtitleLanguageTag(preference: String): String? = when (val tag = normalizeLanguage(preference)) {
        "", "zhdual" -> null
        "zhs", "chs", "zh", "zh-cn", "zh-hans" -> "zh-Hans"
        "zht", "cht", "zh-tw", "zh-hant" -> "zh-Hant"
        else -> tag
    }

    /** 同为 chi 的简繁字幕要结合标题判断。双语优先时依次回落简体和其他中文。 */
    fun subtitleLanguageScore(languageCode: String?, title: String?, preference: String): Int {
        val language = normalizeLanguage(languageCode)
        val label = normalizeLabel(title)
        val traditional = language in traditionalTags || traditionalTitles.any(label::contains)
        val simplified = language in simplifiedTags || simplifiedTitles.any(label::contains)
        val dual = dualTitles.any(label::contains)
        val chinese = traditional || simplified || dual || language.substringBefore('-') == "zh"
        return when (val tag = subtitleLanguageTag(preference)) {
            "zh-Hans" -> when { traditional && !simplified -> 0; simplified -> 400; chinese -> 200; else -> 0 }
            "zh-Hant" -> when { simplified && !traditional -> 0; traditional -> 400; chinese -> 200; else -> 0 }
            null -> if (preference.trim().equals("zhdual", true)) {
                when { dual -> 500; simplified -> 300; chinese -> 100; else -> 0 }
            } else 0
            else -> if (language.substringBefore('-') == tag.substringBefore('-')) 300 else 0
        }
    }

    private val traditionalTags = setOf("zht", "cht", "zh-tw", "zh-hk", "zh-hant")
    private val simplifiedTags = setOf("zhs", "chs", "zh-cn", "zh-hans")
    private val traditionalTitles = listOf("繁", "traditional", "hant", "cht")
    private val simplifiedTitles = listOf("简", "簡", "simplified", "hans", "chs")
    private val dualTitles = listOf("双语", "雙語", "中英", "简英", "簡英", "繁英")

    /** 只用于展示自动选择结果，不能把它写成用户手选。无匹配时依次取默认轨、首轨。 */
    fun preferredIndex(options: List<MediaTrackOption>, preference: String, subtitle: Boolean): Int? {
        val audioTag = if (subtitle) "" else audioLanguageTag(preference)
        return options.indices.maxByOrNull { index ->
            val track = options[index]
            val score = when {
                subtitle -> subtitleLanguageScore(track.language, track.rawLabel?.ifBlank { null } ?: track.label, preference)
                audioTag.isNotEmpty() && languageMatches(audioTag, track.language) -> 1
                else -> 0
            }
            // 音轨同语言优先服务端默认轨。字幕命中同分时保留播放器的首选顺序。
            score * 2 + if (track.default && (!subtitle || score == 0)) 1 else 0
        }
    }

    /** 新记录存容器标题，旧记录只有展示名。由调用方选择对应的标题字段。 */
    fun matches(title: String?, language: String?, channels: Int?, ref: ItemPlaybackPrefsStore.TrackRef): Boolean =
        (ref.channels == null || ref.channels == channels) &&
            normalizeLabel(ref.rawLabel ?: ref.label) == normalizeLabel(title) && languageMatches(ref.language, language)

    fun uniqueIndex(options: List<MediaTrackOption>, ref: ItemPlaybackPrefsStore.TrackRef): Int? =
        options.indices.singleOrNull { index ->
            val option = options[index]
            val title = if (ref.rawLabel != null) option.rawLabel else option.label
            matches(title, option.language, option.channels, ref)
        }
}
