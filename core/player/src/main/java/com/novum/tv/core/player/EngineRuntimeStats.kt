package com.novum.tv.core.player

/** Only measured runtime values belong here; null means unavailable, never zero. */
enum class VideoDecoderMode { Hardware, Software }

/** Bounded identifiers and scalar measurements only: no media URLs, labels or errors. */
data class EngineRuntimeStats(
    val decoderName: String? = null,
    val videoCodec: String? = null,
    val decoderMode: VideoDecoderMode? = null,
    val hardwareDecoder: String? = null,
    val droppedFrames: Long? = null,
    val decoderDroppedFrames: Long? = null,
    val decodedFrames: Long? = null,
    val renderedFrames: Long? = null,
    val cacheAheadMs: Long? = null,
    val bufferedPercentage: Int? = null,
) {
    init {
        require(listOf(decoderName, videoCodec, hardwareDecoder).all { it == null || safeRuntimeIdentifier(it) == it })
        require(listOf(droppedFrames, decoderDroppedFrames, decodedFrames, renderedFrames, cacheAheadMs).all { it == null || it >= 0 })
        require(bufferedPercentage == null || bufferedPercentage in 0..100)
    }

    companion object { val EMPTY = EngineRuntimeStats() }
}

private val RUNTIME_IDENTIFIER = Regex("[A-Za-z0-9][A-Za-z0-9._+\\-]*")
internal fun safeRuntimeIdentifier(value: String?): String? = value
    ?.takeIf { it.length in 1..128 && it.matches(RUNTIME_IDENTIFIER) }

/** The extension includes its MIME type in the decoder name; keep that known suffix safe. */
internal fun safeDecoderIdentifier(value: String?): String? = safeRuntimeIdentifier(
    if (value?.startsWith("ffmpeg-") == true) value.replace("-video/", "-video.") else value,
)

internal fun Long?.nonNegative(): Long? = this?.takeIf { it >= 0 }
internal fun Int?.nonNegativeLong(): Long? = this?.takeIf { it >= 0 }?.toLong()
internal fun secondsToRuntimeMs(value: Double?): Long? = value
    ?.takeIf { it.isFinite() && it >= 0 && it <= Long.MAX_VALUE / 1_000.0 }
    ?.times(1_000)?.toLong()

internal fun mpvRuntimeStats(
    codec: String?, decoder: String?, hwdec: String?, outputDrops: Int?, decoderDrops: Int?, cacheSeconds: Double?,
): EngineRuntimeStats {
    val hardware = safeRuntimeIdentifier(hwdec)
    return EngineRuntimeStats(
        decoderName = safeDecoderIdentifier(decoder), videoCodec = safeRuntimeIdentifier(codec),
        decoderMode = when (hardware) { "no" -> VideoDecoderMode.Software; "mediacodec", "mediacodec-copy" -> VideoDecoderMode.Hardware; else -> null },
        hardwareDecoder = hardware?.takeIf { it == "mediacodec" || it == "mediacodec-copy" },
        droppedFrames = outputDrops.nonNegativeLong(), decoderDroppedFrames = decoderDrops.nonNegativeLong(),
        cacheAheadMs = secondsToRuntimeMs(cacheSeconds),
    )
}

internal fun vlcRuntimeStats(decoded: Int?, displayed: Int?, lost: Int?): EngineRuntimeStats = EngineRuntimeStats(
    decodedFrames = decoded.nonNegativeLong(), renderedFrames = displayed.nonNegativeLong(), droppedFrames = lost.nonNegativeLong(),
)

/** Native event callbacks may be frequent; sample diagnostics at most twice per second. */
internal class RuntimeStatsSampler(private val intervalMs: Long = 500L) {
    private var sampledAt: Long? = null
    private var value = EngineRuntimeStats.EMPTY

    fun sample(nowMs: Long, read: () -> EngineRuntimeStats): EngineRuntimeStats {
        val previous = sampledAt
        if (previous == null || nowMs < previous || nowMs - previous >= intervalMs) {
            value = read()
            sampledAt = nowMs
        }
        return value
    }

    fun reset() { sampledAt = null; value = EngineRuntimeStats.EMPTY }
}
