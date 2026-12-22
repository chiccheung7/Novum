package com.novum.tv.ui.screen.player

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TextAppearanceSpan
import android.text.style.TypefaceSpan
import androidx.media3.common.text.Cue
import androidx.compose.ui.graphics.toArgb
import com.novum.tv.ui.theme.NovumPalette
import java.util.Locale
import kotlin.math.abs

/** User text controls take precedence over the sizes and font weights embedded in ASS/TTML. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun withUserSubtitleStyle(cue: Cue, primaryLanguage: String = ""): Cue {
    if (cue.bitmap != null || cue.text.isNullOrEmpty()) return cue
    val text = SpannableStringBuilder(cue.text)
    text.getSpans(0, text.length, AbsoluteSizeSpan::class.java).forEach(text::removeSpan)
    text.getSpans(0, text.length, RelativeSizeSpan::class.java).forEach(text::removeSpan)
    text.getSpans(0, text.length, TypefaceSpan::class.java).forEach(text::removeSpan)
    text.getSpans(0, text.length, StyleSpan::class.java).forEach { span ->
        // A source BOLD_ITALIC span must not force bold after the user selects normal/light.
        replaceSpan(text, span, (span.style and Typeface.ITALIC).takeIf { it != 0 }?.let(::StyleSpan))
    }
    text.getSpans(0, text.length, TextAppearanceSpan::class.java).forEach { span ->
        val start = text.getSpanStart(span)
        val end = text.getSpanEnd(span)
        val flags = text.getSpanFlags(span)
        replaceSpan(text, span, (span.textStyle and Typeface.ITALIC).takeIf { it != 0 }?.let(::StyleSpan))
        // A TextAppearanceSpan with NORMAL style can also reset the caption typeface to normal;
        // retain its colour without retaining any competing font/weight/size behaviour.
        span.textColor?.let { text.setSpan(ForegroundColorSpan(it.defaultColor), start, end, flags) }
    }
    return cue.buildUpon().setText(styleBilingualRows(text, primaryLanguage))
        .setTextSize(Cue.DIMEN_UNSET, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()
}

private fun replaceSpan(text: SpannableStringBuilder, old: Any, replacement: Any?) {
    val start = text.getSpanStart(old)
    val end = text.getSpanEnd(old)
    val flags = text.getSpanFlags(old)
    text.removeSpan(old)
    if (replacement != null) text.setSpan(replacement, start, end, flags)
}

/** Only distinct scripts establish a bilingual pair; two speakers/wrapped monolingual rows do not. */
private fun styleBilingualRows(text: Spanned, primaryLanguage: String): CharSequence {
    val rows = mutableListOf<Pair<CharSequence, SubtitleScript>>()
    var start = 0
    for (end in 0..text.length) {
        if (end != text.length && text[end] != '\n') continue
        val row = text.subSequence(start, end)
        rows += row to subtitleScript(row)
        start = end + 1
    }
    // All-kanji rows within Japanese, and hanja rows within Korean, are not sufficient evidence
    // of another language. Keep them with that script, including Japanese/English three-row cues.
    val cjkScript = rows.firstOrNull { it.second == SubtitleScript.Japanese || it.second == SubtitleScript.Korean }?.second
    val classified = if (cjkScript != null) rows.map { (row, script) ->
        row to if (script == SubtitleScript.Han) cjkScript else script
    } else rows
    val scripts = classified.map { it.second }.toSet()
    if (rows.size < 2 || SubtitleScript.Unknown in scripts || scripts.size != 2) return text
    val preferred = preferredSubtitleScript(primaryLanguage)
    val primary = preferred?.takeIf(scripts::contains)
        ?: SubtitleScript.Han.takeIf { preferred == null && it in scripts }
        ?: classified.first().second
    val ordered = classified.filter { it.second == primary } + classified.filter { it.second != primary }
    return SpannableStringBuilder().apply {
        ordered.forEachIndexed { index, (row, script) ->
            if (index > 0) append('\n')
            val from = length
            append(row)
            if (script != primary) {
                // Each row is appended independently so removing its source colour cannot
                // affect the primary-language row copied from the same cue.
                getSpans(from, length, ForegroundColorSpan::class.java).forEach(::removeSpan)
                setSpan(RelativeSizeSpan(SECONDARY_SUBTITLE_SCALE), from, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // Apply after the source spans so secondary dialogue shares the detail
                // genre row's colour and opacity even when the file specifies a colour.
                setSpan(ForegroundColorSpan(NovumPalette.PaperFaint.toArgb()), from, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}

private enum class SubtitleScript { Han, Japanese, Korean, Latin, Cyrillic, Arabic, Unknown }

private fun subtitleScript(text: CharSequence): SubtitleScript {
    val scripts = text.toString().codePoints().toArray().map(Character.UnicodeScript::of)
    return when {
        scripts.any { it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA } -> SubtitleScript.Japanese
        Character.UnicodeScript.HANGUL in scripts -> SubtitleScript.Korean
        Character.UnicodeScript.HAN in scripts -> SubtitleScript.Han
        else -> when (scripts.filter { it !in setOf(Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED) }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key) {
            Character.UnicodeScript.LATIN -> SubtitleScript.Latin
            Character.UnicodeScript.CYRILLIC -> SubtitleScript.Cyrillic
            Character.UnicodeScript.ARABIC -> SubtitleScript.Arabic
            else -> SubtitleScript.Unknown
        }
    }
}

private fun preferredSubtitleScript(language: String): SubtitleScript? = when (language.lowercase(Locale.ROOT).substringBefore('-')) {
    "zh", "chi", "zho", "zhs", "zht", "chs", "cht", "zhdual" -> SubtitleScript.Han
    "ja", "jpn" -> SubtitleScript.Japanese
    "ko", "kor" -> SubtitleScript.Korean
    "en", "eng", "fr", "fra", "fre", "de", "deu", "ger", "es", "spa", "it", "ita", "pt", "por" -> SubtitleScript.Latin
    "ru", "rus", "uk", "ukr" -> SubtitleScript.Cyrillic
    "ar", "ara", "fa", "fas", "per" -> SubtitleScript.Arabic
    else -> null
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun isBottomSubtitleDialogue(cue: Cue): Boolean =
    (cue.bitmap == null && !cue.text.isNullOrBlank() && cue.lineType == Cue.LINE_TYPE_FRACTION &&
        cue.line in 0.7f..1f && cue.lineAnchor == Cue.ANCHOR_TYPE_END &&
        abs(cue.position - 0.5f) <= 0.01f && cue.positionAnchor == Cue.ANCHOR_TYPE_MIDDLE &&
        cue.verticalType != Cue.VERTICAL_TYPE_LR && cue.verticalType != Cue.VERTICAL_TYPE_RL)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun shiftPositionedSubtitleCues(cues: List<Cue>, shiftFraction: Float, lineHeightFraction: Float = 0f): List<Cue> {
    if (!shiftFraction.isFinite() || shiftFraction == 0f) return cues
    val dialogue = cues.filter(::isBottomSubtitleDialogue)
    if (dialogue.isEmpty()) return cues
    // Clamp the group as a whole, retaining relative positions. Leave room above END anchors
    // for the glyphs too, otherwise SubtitlePainter's own top-edge clamp collapses nearby rows.
    val topClearance = lineHeightFraction.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    val maximumShift = dialogue.minOf { cue ->
        cue.line - topClearance * ((cue.text?.count { it == '\n' } ?: 0) + 1)
    }.coerceAtLeast(0f)
    val shift = shiftFraction.coerceIn(dialogue.maxOf { it.line } - 1f, maximumShift)
    return cues.map { cue -> if (isBottomSubtitleDialogue(cue))
        cue.buildUpon().setLine(cue.line - shift, cue.lineType).build() else cue }
}

internal const val SECONDARY_SUBTITLE_SCALE = 0.82f
