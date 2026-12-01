package com.novum.tv.core.player

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A generated, redistributable fixture: PCM silence plus a raw S_TEXT/ASS block, no codecs. */
internal object MinimalAssMatroska {
    fun create(assHeader: String): ByteArray {
        val ebml = element(0x1A45DFA3,
            number(0x4286, 1) + number(0x42F7, 1) + number(0x42F2, 4) + number(0x42F3, 8) +
                text(0x4282, "matroska") + number(0x4287, 4) + number(0x4285, 2))
        val info = element(0x1549A966,
            number(0x2AD7B1, 1_000_000) + float(0x4489, 3_000.0) + text(0x4D80, "Novum test") + text(0x5741, "Novum test"))
        val audio = element(0xAE,
            number(0xD7, 1) + number(0x73C5, 1) + number(0x83, 2) + text(0x86, "A_PCM/INT/LIT") +
                element(0xE1, float(0xB5, 16_000.0) + number(0x9F, 1) + number(0x6264, 16)))
        val subtitle = element(0xAE,
            number(0xD7, 2) + number(0x73C5, 2) + number(0x83, 17) + number(0x88, 1) +
                text(0x86, "S_TEXT/ASS") + text(0x22B59C, "eng") + element(0x63A2, assHeader.toByteArray()))
        val tracks = element(0x1654AE6B, audio + subtitle)
        val rawAss = byteArrayOf(0x82.toByte(), 0, 0, 0) +
            "0,0,Default,,0,0,0,,Embedded ASS subtitle".toByteArray()
        val assBlock = element(0xA0, element(0xA1, rawAss) + number(0x9B, 3_000))
        val pcmBlock = element(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte()) + ByteArray(16_000 * 2 * 3))
        val cluster = element(0x1F43B675, number(0xE7, 0) + assBlock + pcmBlock)
        return ebml + element(0x18538067, info + tracks + cluster)
    }

    private fun text(id: Int, value: String): ByteArray = element(id, value.toByteArray())
    private fun float(id: Int, value: Double): ByteArray = element(id, ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(value).array())
    private fun number(id: Int, value: Long): ByteArray {
        val size = (1..8).first { it == 8 || value < (1L shl (8 * it)) }
        return element(id, ByteArray(size) { index -> (value ushr ((size - index - 1) * 8)).toByte() })
    }
    private fun element(id: Int, data: ByteArray): ByteArray {
        val idSize = (1..4).first { it == 4 || (id ushr (it * 8)) == 0 }
        val identifier = ByteArray(idSize) { (id ushr ((idSize - it - 1) * 8)).toByte() }
        val sizeBytes = (1..4).first { data.size.toLong() < (1L shl (it * 7)) - 1 }
        val encodedSize = ByteArray(sizeBytes) { (data.size ushr ((sizeBytes - it - 1) * 8)).toByte() }
        encodedSize[0] = (encodedSize[0].toInt() or (1 shl (8 - sizeBytes))).toByte()
        return identifier + encodedSize + data
    }
}
