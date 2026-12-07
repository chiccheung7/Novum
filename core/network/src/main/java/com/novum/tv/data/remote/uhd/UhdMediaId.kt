package com.novum.tv.data.remote.uhd

/** Native IDs remain opaque; the prefix prevents accidental Emby requests. */
object UhdMediaId {
    private val kinds = setOf("movie", "tv", "episode", "season", "collection", "person")
    private const val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    data class Ref(val kind: String, val rawId: String)

    fun encode(kind: String, rawId: String): String {
        require(kind in kinds && rawId.isNotBlank() && rawId.length <= 2048)
        val bytes = rawId.toByteArray(Charsets.UTF_8)
        val encoded = buildString {
            var bits = 0
            var count = 0
            bytes.forEach { byte ->
                bits = (bits shl 8) or (byte.toInt() and 255)
                count += 8
                while (count >= 6) {
                    count -= 6
                    append(alphabet[(bits ushr count) and 63])
                }
            }
            if (count > 0) append(alphabet[(bits shl (6 - count)) and 63])
        }
        return "uhd.$kind.$encoded"
    }

    fun decode(value: String): Ref? {
        if (value.length > 11000) return null
        val parts = value.split('.', limit = 3)
        if (parts.size != 3 || parts[0] != "uhd" || parts[1] !in kinds) return null
        val data = parts[2]
        if (data.isEmpty() || data.length % 4 == 1) return null
        val out = ArrayList<Byte>()
        var bits = 0
        var count = 0
        data.forEach { char ->
            val next = alphabet.indexOf(char)
            if (next < 0) return null
            bits = (bits shl 6) or next
            count += 6
            if (count >= 8) {
                count -= 8
                out += ((bits ushr count) and 255).toByte()
            }
        }
        if (count > 0 && (bits and ((1 shl count) - 1)) != 0) return null
        val raw = out.toByteArray().toString(Charsets.UTF_8)
        if (raw.isBlank() || raw.length > 2048 || encode(parts[1], raw) != value) return null
        return Ref(parts[1], raw)
    }
}
