package com.novum.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shifts 16-bit PCM against Media3's audio clock. Positive delay inserts silence before the
 * original samples; negative delay drops samples. Merely holding samples in a private queue
 * does not delay their AudioTrack timestamps and would truncate the queue at end of stream.
 *
 * Runtime changes apply only the difference from the offset already produced, in whole PCM
 * frames. Increasing the offset inserts silence; decreasing it drops subsequent input. A
 * partially applied drop can be cancelled by the next setting change. Flush starts a new
 * timeline. Encoded passthrough bypasses this processor.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DelayAudioProcessor(private val delayMsProvider: () -> Long) : AudioProcessor {
    private var pendingInputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var configuredPcm = false
    private var sampleRate = 0
    private var frameBytes = 0
    private var appliedOffsetFrames = 0L
    private var outputStorage: ByteBuffer = EMPTY
    private var outputBuffer: ByteBuffer = EMPTY
    private var inputEnded = false

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // A new configuration is pending until flush; the old format can still be drained.
        pendingInputFormat = inputAudioFormat.takeIf {
            it.encoding == C.ENCODING_PCM_16BIT && it.channelCount > 0 && it.sampleRate > 0
        } ?: AudioProcessor.AudioFormat.NOT_SET
        return pendingInputFormat
    }

    // Keep zero delay in the PCM chain so later setting changes still receive input.
    override fun isActive(): Boolean = pendingInputFormat != AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        var silenceBytes = 0
        if (configuredPcm) {
            val delayMs = delayMsProvider().coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
            val targetFrames = Math.round(sampleRate * delayMs / 1_000.0)
            val difference = targetFrames - appliedOffsetFrames
            if (difference > 0) {
                silenceBytes = Math.toIntExact(difference * frameBytes)
                appliedOffsetFrames = targetFrames
            } else if (difference < 0) {
                val dropFrames = minOf(-difference, (inputBuffer.remaining() / frameBytes).toLong())
                inputBuffer.position(inputBuffer.position() + (dropFrames * frameBytes).toInt())
                appliedOffsetFrames -= dropFrames
            }
        }
        val size = Math.addExact(silenceBytes, inputBuffer.remaining())
        if (size == 0) {
            outputBuffer = EMPTY
            return
        }
        replaceOutputBuffer(size)
        // Reused direct storage can contain old samples; explicitly overwrite every silent byte.
        var remainingSilence = silenceBytes
        while (remainingSilence >= SILENCE.size) {
            outputBuffer.put(SILENCE)
            remainingSilence -= SILENCE.size
        }
        if (remainingSilence > 0) outputBuffer.put(SILENCE, 0, remainingSilence)
        outputBuffer.put(inputBuffer)
        outputBuffer.flip()
    }

    private fun replaceOutputBuffer(size: Int) {
        if (outputStorage.capacity() < size) {
            outputStorage = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } else {
            outputStorage.clear()
        }
        outputBuffer = outputStorage
    }

    override fun queueEndOfStream() { inputEnded = true }
    override fun getOutput(): ByteBuffer = outputBuffer.also { outputBuffer = EMPTY }
    override fun isEnded(): Boolean = inputEnded && !outputBuffer.hasRemaining()

    @Deprecated("Use flush(StreamMetadata) instead", ReplaceWith("flush(AudioProcessor.StreamMetadata.DEFAULT)"))
    override fun flush() = flush(AudioProcessor.StreamMetadata.DEFAULT)

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        inputEnded = false
        outputBuffer = EMPTY
        configuredPcm = isActive()
        appliedOffsetFrames = 0
        if (configuredPcm) {
            sampleRate = pendingInputFormat.sampleRate
            frameBytes = pendingInputFormat.channelCount * 2
        }
    }

    override fun reset() {
        pendingInputFormat = AudioProcessor.AudioFormat.NOT_SET
        flush(AudioProcessor.StreamMetadata.DEFAULT)
        outputStorage = EMPTY
    }

    private companion object {
        const val MIN_DELAY_MS = -2_000L
        const val MAX_DELAY_MS = 2_000L
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        val SILENCE = ByteArray(4_096)
    }
}
