package io.github.peerless2012.ass.media

/** Renderer timestamps include a stream-specific offset; native ASS events use media time. */
internal fun assMediaTimeUs(rendererTimeUs: Long, rendererOffsetUs: Long): Long =
    subtractSaturated(rendererTimeUs, rendererOffsetUs)

internal fun subtractSaturated(value: Long, offset: Long): Long = try {
    Math.subtractExact(value, offset)
} catch (_: ArithmeticException) {
    if (offset < 0) Long.MAX_VALUE else Long.MIN_VALUE
}
