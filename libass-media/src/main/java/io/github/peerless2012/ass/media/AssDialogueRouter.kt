package io.github.peerless2012.ass.media

import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.SpannedString
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import java.util.Locale

/** Plain bottom dialogue shares the SRT renderer. Author-positioned or animated events stay native. */
@UnstableApi
class AssDialogueRouter(header: String) {
    private data class Style(val alignment: Int, val angle: Double?, val color: Int?, val bold: Boolean, val italic: Boolean,
        val underline: Boolean, val strike: Boolean) {
        val isPlainBottom: Boolean get() = alignment == 2 && angle == 0.0
    }
    private data class Dialogue(val start: Long, val end: Long, val layer: Int, val order: Int, val cue: Cue)
    private val styles = mutableMapOf<String, Style>()
    private val events = linkedMapOf<String, Dialogue>()
    private var eventFormat = DEFAULT_EVENT_FORMAT
    private var sorted = emptyList<Dialogue>()
    private var prefixEnds = LongArray(0)
    private var dirty = true
    private var cachedFrom = Long.MAX_VALUE
    private var cachedUntil = Long.MIN_VALUE
    private var cachedCues = emptyList<Cue>()

    init { readHeader(header) }

    /** Matroska uses ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text. */
    fun routeChunk(start: Long, duration: Long, chunk: String): Boolean {
        val fields = chunk.split(',', limit = 9)
        if (fields.size != 9 || duration <= 0) return false
        val order = fields[0].trim().toIntOrNull() ?: return false
        val layer = fields[1].trim().toIntOrNull() ?: return false
        if (!hasDefaultEventMargins(fields[4], fields[5], fields[6])) return false
        val cue = dialogueCue(fields[2], fields[7], fields[8]) ?: return false
        put("chunk:$order:$start:$duration", Dialogue(start, saturatedEnd(start, duration), layer, order, cue))
        return true
    }

    /** Remove only positively recognised dialogue. Unclassified native events keep their source. */
    fun routeFullFile(source: String): String {
        events.clear()
        styles.clear()
        eventFormat = DEFAULT_EVENT_FORMAT
        readHeader(source)
        dirty = true
        var section = ""
        var eventIndex = 0
        return buildString(source.length) {
            source.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith('[')) section = trimmed.lowercase(Locale.ROOT)
                var routed = false
                if (section == "[events]" && trimmed.startsWith("Dialogue:", ignoreCase = true)) {
                    val fields = trimmed.substringAfter(':').trimStart().split(',', limit = eventFormat.size)
                    if (fields.size == eventFormat.size && eventFormat.lastOrNull() == "text") {
                        fun value(name: String): String = eventFormat.indexOf(name).takeIf { it >= 0 }
                            ?.let(fields::get).orEmpty()
                        val start = parseTime(value("start"))
                        val end = parseTime(value("end"))
                        val cue = if (hasDefaultEventMargins(value("marginl"), value("marginr"), value("marginv")))
                            dialogueCue(value("style"), value("effect"), value("text")) else null
                        if (start != null && end != null && end > start && cue != null) {
                            val layer = value("layer").trim().toIntOrNull() ?: 0
                            put("file:$eventIndex", Dialogue(start, end, layer, eventIndex, cue))
                            routed = true
                        }
                    }
                    eventIndex++
                }
                if (!routed) { append(line); append('\n') }
            }
        }
    }

    fun cuesAt(timeMs: Long): List<Cue> {
        if (!dirty && timeMs >= cachedFrom && timeMs < cachedUntil) return cachedCues
        if (dirty) {
            sorted = events.values.sortedWith(compareBy<Dialogue> { it.start }.thenBy { it.order })
            var maximumEnd = Long.MIN_VALUE
            prefixEnds = LongArray(sorted.size) { index ->
                maximumEnd = maxOf(maximumEnd, sorted[index].end)
                maximumEnd
            }
            dirty = false
        }
        // Binary search skips ended intervals. Playback reuses cues until a start/end boundary.
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (sorted[middle].start <= timeMs) low = middle + 1 else high = middle
        }
        val end = low
        low = 0
        high = end
        while (low < high) {
            val middle = (low + high) ushr 1
            if (prefixEnds[middle] <= timeMs) low = middle + 1 else high = middle
        }
        val active = (low until end).map { sorted[it] }.filter { it.end > timeMs }
            .sortedWith(compareBy<Dialogue> { it.layer }.thenBy { it.order })
        cachedCues = active.map { it.cue }
        cachedFrom = timeMs
        cachedUntil = minOf(sorted.getOrNull(end)?.start ?: Long.MAX_VALUE,
            active.minOfOrNull { it.end } ?: Long.MAX_VALUE)
        return cachedCues
    }

    fun clear() {
        events.clear()
        sorted = emptyList()
        prefixEnds = LongArray(0)
        cachedCues = emptyList()
        cachedFrom = Long.MAX_VALUE
        cachedUntil = Long.MIN_VALUE
        dirty = true
    }

    private fun put(key: String, event: Dialogue) {
        if (events[key] != event) { events[key] = event; dirty = true }
    }

    private fun readHeader(header: String) {
        var section = ""
        var styleFormat = emptyList<String>()
        header.lineSequence().forEach { line ->
            val trimmed = line.trim().trimStart('\uFEFF')
            when {
                trimmed.startsWith('[') -> section = trimmed.lowercase(Locale.ROOT)
                trimmed.startsWith("Format:", ignoreCase = true) -> {
                    val fields = trimmed.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
                    if (section == "[events]") eventFormat = fields
                    else if (section == "[v4+ styles]" || section == "[v4 styles]") styleFormat = fields
                }
                (section == "[v4+ styles]" || section == "[v4 styles]") &&
                    trimmed.startsWith("Style:", ignoreCase = true) && styleFormat.isNotEmpty() -> {
                    val fields = trimmed.substringAfter(':').trimStart().split(',', limit = styleFormat.size)
                    if (fields.size == styleFormat.size) {
                        fun value(name: String): String = styleFormat.indexOf(name).takeIf { it >= 0 }
                            ?.let(fields::get)?.trim().orEmpty()
                        // Legacy SSA styles omit Angle. Invalid or nonzero ASS angles stay native.
                        val angle = if ("angle" in styleFormat)
                            value("angle").toDoubleOrNull()?.takeIf { it.isFinite() } else 0.0
                        styles[value("name").lowercase(Locale.ROOT)] = Style(
                            value("alignment").toIntOrNull() ?: 0, angle, parseColor(value("primarycolour")),
                            value("bold").toIntOrNull()?.let { it != 0 } ?: false,
                            value("italic").toIntOrNull()?.let { it != 0 } ?: false,
                            value("underline").toIntOrNull()?.let { it != 0 } ?: false,
                            value("strikeout").toIntOrNull()?.let { it != 0 } ?: false,
                        )
                    }
                }
            }
        }
    }

    private fun dialogueCue(styleName: String, effect: String, source: String): Cue? {
        val initial = styles[styleName.trim().lowercase(Locale.ROOT)] ?: return null
        if (!initial.isPlainBottom || effect.isNotBlank()) return null
        var state = initial
        val output = SpannableStringBuilder()
        var cursor = 0
        while (cursor < source.length) {
            val brace = source.indexOf('{', cursor).takeIf { it >= 0 } ?: source.length
            appendStyledText(output, source.substring(cursor, brace), state)
            if (brace == source.length) break
            val close = source.indexOf('}', brace + 1).takeIf { it >= 0 } ?: return null
            val block = source.substring(brace + 1, close)
            // Unsupported overrides stay on the original track, never silently discard them.
            for (tag in block.split('\\').drop(1)) {
                val command = tag.trim()
                state = when {
                    command.startsWith("fn") -> state
                    command.startsWith("r") -> (if (command.length == 1) initial
                        else styles[command.drop(1).lowercase(Locale.ROOT)])?.takeIf { it.isPlainBottom } ?: return null
                    command.matches(ALIGNMENT_TAG) -> state
                    command.matches(BOOLEAN_TAG) -> {
                        val enabled = command.drop(1).toIntOrNull()?.let { it != 0 } ?: return null
                        when (command.first()) {
                            'b' -> state.copy(bold = enabled)
                            'i' -> state.copy(italic = enabled)
                            'u' -> state.copy(underline = enabled)
                            else -> state.copy(strike = enabled)
                        }
                    }
                    command.startsWith("1c") || command.startsWith("c") -> {
                        val value = command.drop(if (command.startsWith("1c")) 2 else 1)
                        val color = if (value.isEmpty()) initial.color else parseColor(value, state.color ?: -1) ?: return null
                        state.copy(color = color)
                    }
                    command.startsWith("alpha") || command.startsWith("1a") -> {
                        val value = command.drop(if (command.startsWith("alpha")) 5 else 2).trim()
                        val alpha = value.removePrefix("&H").removeSuffix("&").toIntOrNull(16)
                            ?.takeIf { it in 0..255 } ?: return null
                        state.copy(color = ((255 - alpha) shl 24) or ((state.color ?: -1) and 0x00ffffff))
                    }
                    command.matches(SECONDARY_COLOR_TAG) -> state
                    command.matches(SIMPLE_METRIC_TAG) -> state
                    command.matches(WRAP_TAG) -> state
                    else -> return null
                }
            }
            cursor = close + 1
        }
        if (output.isBlank()) return null
        return Cue.Builder().setText(SpannedString(output)).setTextAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }

    private fun hasDefaultEventMargins(left: String, right: String, vertical: String): Boolean =
        left.trim().toIntOrNull() == 0 && right.trim().toIntOrNull() == 0 && vertical.trim().toIntOrNull() == 0

    private fun appendStyledText(output: SpannableStringBuilder, source: String, style: Style) {
        val from = output.length
        output.append(source.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", "\u00a0"))
        val end = output.length
        if (from == end) return
        fun span(value: Any) = output.setSpan(value, from, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        style.color?.let { span(ForegroundColorSpan(it)) }
        val weight = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
        if (weight != 0) span(StyleSpan(weight))
        if (style.underline) span(UnderlineSpan())
        if (style.strike) span(StrikethroughSpan())
    }

    private fun parseColor(value: String, fallback: Int = -1): Int? {
        val normalized = value.trim().removeSuffix("&")
        val hex = normalized.startsWith("&H", ignoreCase = true)
        val digits = if (hex) normalized.drop(2) else normalized
        val bits = if (hex) digits.toLongOrNull(16)
            else normalized.toLongOrNull()
        bits ?: return null
        if (bits !in Int.MIN_VALUE.toLong()..0xffffffffL) return null
        val color = bits.toInt()
        val alpha = if (hex && digits.length > 6) 255 - (color ushr 24) else fallback ushr 24
        return (alpha shl 24) or ((color and 0xff) shl 16) or
            (color and 0x00ff00) or ((color ushr 16) and 0xff)
    }

    private fun parseTime(value: String): Long? {
        val match = TIMECODE.matchEntire(value.trim()) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull()?.takeIf { it < 60 } ?: return null
        val seconds = match.groupValues[3].toLongOrNull()?.takeIf { it < 60 } ?: return null
        val fraction = match.groupValues[4].padEnd(2, '0').toLongOrNull() ?: return null
        return try { Math.addExact(Math.multiplyExact(hours, 3_600_000L), minutes * 60_000 + seconds * 1_000 + fraction * 10) }
        catch (_: ArithmeticException) { null }
    }

    private fun saturatedEnd(start: Long, duration: Long): Long = try { Math.addExact(start, duration) }
        catch (_: ArithmeticException) { Long.MAX_VALUE }

    private companion object {
        val DEFAULT_EVENT_FORMAT = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        val ALIGNMENT_TAG = Regex("(?:an|a)2")
        val BOOLEAN_TAG = Regex("[bius]-?\\d+")
        val SECONDARY_COLOR_TAG = Regex("(?:[234][ca])&H[0-9a-fA-F]+&?")
        val SIMPLE_METRIC_TAG = Regex("(?:fs|fscx|fscy|fsp|bord|xbord|ybord|shad|xshad|yshad|be|blur)-?[0-9.]+")
        val WRAP_TAG = Regex("q[0-3]|p0")
        val TIMECODE = Regex("^(\\d+):(\\d{1,2}):(\\d{2})[.:](\\d{1,2})$")
    }
}
