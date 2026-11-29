package com.novum.tv.ui.screen.settings

/** Plain, remote-readable release notes; this is intentionally not a Markdown renderer. */
internal fun formatUpdateReleaseNotes(markdown: String): String {
    val lines = markdown
        .replace("\r\n", "\n").replace('\r', '\n')
        .replace(HTML_COMMENT, "")
        .replace(HTML_BREAK, "\n")
        .replace(HTML_BLOCK_TAG, "\n")
        .replace(HTML_INLINE_TAG, "")
        .lineSequence()
    val paragraphs = mutableListOf<String>()
    var inCodeBlock = false
    for (rawLine in lines) {
        var line = rawLine.trim()
        if (line.startsWith("```") || line.startsWith("~~~")) {
            inCodeBlock = !inCodeBlock
            paragraphs += ""
            continue
        }
        if (inCodeBlock) {
            paragraphs += line
            continue
        }
        // Rules, setext underlines, table separator rows and link definitions add no prose.
        if (isMarkdownSeparator(line) || line.matches(LINK_DEFINITION)) {
            paragraphs += ""
            continue
        }
        val heading = HEADING.containsMatchIn(line)
        if (heading) paragraphs += ""
        if (line.startsWith('>')) line = line.dropWhile { it == '>' || it.isWhitespace() }
        for ((pattern, replacement) in MARKDOWN_REPLACEMENTS) line = line.replace(pattern, replacement)
        line = line
            .replace("**", "").replace("__", "").replace("~~", "")
            .replace(EMPHASIS, "$2")
            .replace(MARKDOWN_ESCAPE, "$1")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        if (line.startsWith('|') && line.endsWith('|')) {
            line = line.trim('|').split('|').joinToString(" · ") { it.trim() }
        }
        paragraphs += line.replace(HORIZONTAL_SPACE, " ").trim()
        if (heading) paragraphs += ""
    }
    val text = paragraphs.joinToString("\n").replace(EXCESS_BLANK_LINES, "\n\n").trim()
    if (text.length <= MAX_UPDATE_RELEASE_NOTES_LENGTH) return text

    // A generous UI bound protects pathological metadata, while normal multi-section notes
    // remain intact. Prefer a paragraph/line boundary near the limit and mark any omission.
    val available = MAX_UPDATE_RELEASE_NOTES_LENGTH - 3
    val boundary = text.lastIndexOf('\n', available).takeIf { it >= available * 9 / 10 }
        ?: text.lastIndexOf(' ', available).takeIf { it >= available * 9 / 10 }
        ?: available
    val end = if (text[boundary - 1].isHighSurrogate()) boundary - 1 else boundary
    return text.take(end).trimEnd() + "\n\n…"
}

internal const val MAX_UPDATE_RELEASE_NOTES_LENGTH = 12_000

private fun isMarkdownSeparator(line: String): Boolean {
    if (line.length < 3) return false
    if (line.all { it == '=' }) return true
    val marks = line.filterNot { it.isWhitespace() }
    if (marks.length >= 3 && marks.all { it == '-' || it == '*' || it == '_' }) return true
    return '|' in line && line.trim('|').split('|').all { cell ->
        val rule = cell.trim().trim(':')
        rule.length >= 3 && rule.all { it == '-' }
    }
}

private val HTML_COMMENT = Regex("<!--[\\s\\S]*?-->")
private val HTML_BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val HTML_BLOCK_TAG = Regex("</?(?:p|div|details|summary|ul|ol|li|h[1-6]|pre)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val HTML_INLINE_TAG = Regex("</?(?:strong|em|b|i|del|code)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val LINK_DEFINITION = Regex("""\[[^\]]+]:\s+\S+.*""")
private val HEADING = Regex("^#{1,6}\\s+")
private val EMPHASIS = Regex("(?<!\\w)([*_])([^*_\\n]+)\\1(?!\\w)")
private val MARKDOWN_ESCAPE = Regex("\\\\([\\\\`*_{}\\[\\]()#+.!>~-])")
private val HORIZONTAL_SPACE = Regex("[\\t ]+")
private val EXCESS_BLANK_LINES = Regex("\n{3,}")
private val MARKDOWN_REPLACEMENTS = listOf(
    HEADING to "",
    Regex("\\s+#+$") to "",
    Regex("^[-*+]\\s+\\[[xX]\\]\\s+") to "✓ ",
    Regex("^[-*+]\\s+\\[ \\]\\s+") to "□ ",
    Regex("^[-*+]\\s+") to "• ",
    Regex("^(\\d+)\\)\\s+") to "$1. ",
    Regex("""!?\[([^\]\n]+)]\([^\n)]*\)""") to "$1",
    Regex("""\[([^\]\n]+)]\[[^\]\n]*]""") to "$1",
    Regex("`+([^`\\n]+)`+") to "$1",
)
