package io.github.peerless2012.ass.media.parser

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi

/** Modified upstream header adapter: accepts absent, short, empty and NUL-terminated headers. */
@UnstableApi
object AssHeaderParser {
    private const val EVENTS = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text"

    fun parse(format: Format, useOriginalHeaders: Boolean = true): ByteArray {
        val data = format.initializationData
        val header = when {
            data.size >= 2 -> data[1]
            data.size == 1 && !data[0].decodeToString().trimStart().startsWith("Format:") -> data[0]
            else -> return ByteArray(0)
        }
        val terminated = header.lastOrNull() == 0.toByte()
        var text = header.decodeToString().trimEnd('\u0000')
        if (terminated && !text.contains("[Events]", ignoreCase = true)) text += "\n$EVENTS"
        if (!useOriginalHeaders && data.isNotEmpty()) {
            val replacement = data[0].decodeToString()
            if (replacement.startsWith("Format:")) {
                val lines = text.lines().toMutableList()
                val events = lines.indexOfFirst { it.trim().equals("[Events]", ignoreCase = true) }
                if (events >= 0 && events + 1 < lines.size && lines[events + 1].startsWith("Format:")) {
                    lines[events + 1] = replacement
                    text = lines.joinToString("\n")
                }
            }
        }
        return text.toByteArray(Charsets.UTF_8)
    }
}
