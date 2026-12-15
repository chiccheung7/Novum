package io.github.peerless2012.ass.media.text

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.TrackOutput
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor

/** Observe only raw SSA; all sample data and metadata still reach Media3 unchanged. */
@UnstableApi
class AssTrackOutput(
    private val delegate: TrackOutput,
    private val assHandler: AssHandler,
    private val extractor: AssMatroskaExtractor,
) : TrackOutput by delegate {
    private var isAss = false
    private var track: AssTrack? = null

    override fun format(format: Format) {
        isAss = format.sampleMimeType == MimeTypes.TEXT_SSA || format.codecs == MimeTypes.TEXT_SSA
        // Bind to the actual native track, not merely its ID (IDs repeat across media items).
        track = if (isAss) assHandler.createTrack(format) else null
        delegate.format(format)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (isAss && timeUs != C.TIME_UNSET) {
            val sample = extractor.subtitleSample
            parseAssMatroskaSample(sample.data, sample.limit())?.let { chunk ->
                assHandler.readTrackDialogue(track, timeUs / 1_000L, chunk.durationMs,
                    sample.data, chunk.dataOffset, sample.limit() - chunk.dataOffset)
            }
        }
        delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}

internal data class AssMatroskaChunk(val durationMs: Long, val dataOffset: Int)

/** Media3 prefixes each block with Dialogue:start,end, and uses ':' before centiseconds. */
internal fun parseAssMatroskaSample(data: ByteArray, limit: Int): AssMatroskaChunk? {
    if (limit <= 0 || limit > data.size) return null
    val first = (0 until limit).firstOrNull { data[it] == ','.code.toByte() } ?: return null
    val second = (first + 1 until limit).firstOrNull { data[it] == ','.code.toByte() } ?: return null
    if (second + 1 >= limit) return null
    val duration = parseAssTimecodeMs(data.decodeToString(first + 1, second)) ?: return null
    return duration.takeIf { it > 0 }?.let { AssMatroskaChunk(it, second + 1) }
}

private val ASS_TIMECODE = Regex("^(?:(\\d+):)?(\\d{1,2}):(\\d{2})[:.](\\d{1,2})$")

internal fun parseAssTimecodeMs(value: String): Long? {
    val match = ASS_TIMECODE.matchEntire(value.trim()) ?: return null
    val hours = match.groupValues[1].ifEmpty { "0" }.toLongOrNull() ?: return null
    val minutes = match.groupValues[2].toLongOrNull()?.takeIf { it < 60 } ?: return null
    val seconds = match.groupValues[3].toLongOrNull()?.takeIf { it < 60 } ?: return null
    val fraction = match.groupValues[4].padEnd(2, '0').toLongOrNull() ?: return null
    return try {
        Math.addExact(Math.multiplyExact(hours, 3_600_000L), minutes * 60_000 + seconds * 1_000 + fraction * 10)
    } catch (_: ArithmeticException) { null }
}
