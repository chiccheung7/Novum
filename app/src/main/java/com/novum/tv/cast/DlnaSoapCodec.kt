package com.novum.tv.cast

import java.net.URI
import java.net.InetAddress
import java.util.Locale

/** Small, testable parts of the UPnP control protocol. */
internal object DlnaSoapCodec {
    private val xmlToken = Regex(
        """<!\[CDATA\[(.*?)]]>|&(?:lt|gt|amp|quot|apos|#(?:x[0-9A-Fa-f]{1,6}|[0-9]{1,7}));""",
        RegexOption.DOT_MATCHES_ALL,
    )

    fun action(value: String?): String? = value
        ?.trim()
        ?.removeSurrounding("\"")
        ?.substringAfter('#')
        ?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9]{0,63}")) }

    fun bodyAction(body: String): String? = Regex(
        """<(?:[\w.-]+:)?Body(?:\s[^>]*)?>\s*<(?:[\w.-]+:)?([A-Za-z][A-Za-z0-9]{0,63})(?:\s|/?>)""",
    ).find(body)?.groupValues?.get(1)

    fun resourceType(metadata: String): String? = Regex(
        """<(?:[\w.-]+:)?res\s[^>]*?protocolInfo=["'][^:]+:[^:]+:([a-z0-9.+-]+/[a-z0-9.+-]+)[:;]""",
        RegexOption.IGNORE_CASE,
    ).find(metadata)?.groupValues?.get(1)

    fun tag(xml: String, name: String): String? {
        val expression = Regex(
            "<(?:[\\w.-]+:)?$name(?:\\s[^>]*)?>(.*?)</(?:[\\w.-]+:)?$name\\s*>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        return expression.find(xml)?.groupValues?.get(1)?.decodeXml()?.trim()
    }

    fun mediaUrl(value: String): String? {
        val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) return null
        val host = uri.host.removeSurrounding("[", "]").lowercase(Locale.ROOT)
        if (host.trimEnd('.') == "localhost" || host.trimEnd('.').endsWith(".localhost")) return null
        if (uri.port == 0 || uri.port > 65535) return null
        if (host.all { it.isDigit() || it == '.' } || ':' in host) {
            val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
            if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress) return null
        }
        return uri.toASCIIString()
    }

    fun seekMillis(value: String): Long? {
        val match = Regex("^(\\d+):([0-5]\\d):([0-5]\\d)(?:[.,](\\d{1,3}))?$").matchEntire(value.trim())
            ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val fraction = match.groupValues[4].padEnd(3, '0').toLongOrNull() ?: 0L
        return runCatching {
            Math.addExact(
                Math.multiplyExact(
                    Math.addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(hours, 60L), minutes), 60L), seconds),
                    1000L,
                ),
                fraction,
            )
        }.getOrNull()
    }

    fun formatTime(positionMs: Long): String {
        val seconds = positionMs.coerceAtLeast(0L) / 1000L
        return "%02d:%02d:%02d".format(Locale.ROOT, seconds / 3600L, seconds / 60L % 60L, seconds % 60L)
    }

    // Decode one XML layer only. CDATA can contain a literal '&amp;' in a signed URL,
    // and a nested DIDL-Lite title gets its own decoding pass when the tag is read.
    private fun String.decodeXml(): String = xmlToken.replace(this) { token ->
        when (val raw = token.value) {
            "&lt;" -> "<"
            "&gt;" -> ">"
            "&quot;" -> "\""
            "&apos;" -> "'"
            "&amp;" -> "&"
            else -> if (raw.startsWith("<!")) token.groupValues[1] else {
                val code = if (raw.startsWith("&#x")) raw.substring(3, raw.lastIndex).toInt(16)
                    else raw.substring(2, raw.lastIndex).toInt()
                if (code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF) {
                    String(Character.toChars(code))
                } else raw
            }
        }
    }
}
