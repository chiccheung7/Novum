package io.github.peerless2012.ass.media.extractor

import java.util.Locale

/** Reserve before allocating an attachment buffer. A budget belongs to one media item. */
internal class AssFontBudget {
    private var bytes = 0L
    private val admitted = mutableSetOf<Pair<String, Int>>()

    fun reserve(name: String?, mime: String?, size: Int): Boolean {
        if (name.isNullOrBlank() || name.length > 512 || '\u0000' in name ||
            mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) !in FONT_MIMES ||
            size <= 0 || size > MAX_FONT_BYTES || bytes + size > MAX_TOTAL_FONT_BYTES) return false
        // Seeking through the attachments a second time must not allocate or register them again.
        if (!admitted.add(name to size)) return false
        bytes += size
        return true
    }

    companion object {
        const val MAX_FONT_BYTES = 16 * 1024 * 1024
        const val MAX_TOTAL_FONT_BYTES = 32 * 1024 * 1024
        private val FONT_MIMES = setOf(
            "font/ttf", "font/otf", "font/sfnt", "font/collection", "font/woff", "font/woff2",
            "application/font-sfnt", "application/font-woff", "application/x-truetype-font",
            "application/vnd.ms-opentype", "application/x-font-ttf", "application/x-font-truetype",
        )
    }
}
