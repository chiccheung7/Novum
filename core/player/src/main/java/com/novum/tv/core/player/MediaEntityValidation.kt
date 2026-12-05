package com.novum.tv.core.player

/** Byte identity rules shared by range prefetch and HTTP protocol recovery. */
internal data class MediaByteRange(val start: Long, val end: Long, val total: Long)

internal fun mediaHeader(headers: Map<String, List<String>>, name: String): String? = headers.entries
    .filter { it.key.equals(name, true) }.singleOrNull()?.value?.singleOrNull()

internal fun isStrongMediaEtag(value: String): Boolean = value.length <= 512 && STRONG_ETAG.matches(value)

internal fun hasIdentityMediaEncoding(headers: Map<String, List<String>>): Boolean {
    val entries = headers.entries.filter { it.key.equals("Content-Encoding", true) }
    return entries.isEmpty() || entries.singleOrNull()?.value?.singleOrNull()?.equals("identity", true) == true
}

internal fun parseMediaByteRange(value: String): MediaByteRange? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE).matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    return MediaByteRange(start, end, total).takeIf { start >= 0 && end >= start && total > end }
}

internal fun isMediaFileType(value: String): Boolean {
    val type = value.substringBefore(';').lowercase()
    return (type.startsWith("video/") || type.startsWith("audio/") ||
        type in setOf("application/octet-stream", "application/x-matroska")) &&
        !type.contains("mpegurl") && !type.contains("dash")
}

private val STRONG_ETAG = Regex("\"[!#-~\\u0080-\\u00ff]*\"")
