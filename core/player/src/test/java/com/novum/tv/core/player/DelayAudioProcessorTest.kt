package com.novum.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** PCM timeline assertions use nonzero samples, so silence cannot masquerade as lost audio. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DelayAudioProcessorTest {
    private val format = AudioProcessor.AudioFormat(1_000, 2, C.ENCODING_PCM_16BIT)

    @Test fun positiveDelayInsertsSilenceAndPreservesEverySampleIncludingTheTail() {
        val processor = processor { 100L }
        val input = bytes(4_000)
        processor.queueInput(ByteBuffer.wrap(input))
        processor.queueEndOfStream()

        assertFalse(processor.isEnded())
        assertArrayEquals(ByteArray(400) + input, read(processor))
        assertTrue(processor.isEnded())
    }

    @Test fun aClipShorterThanTheDelayStillProducesAllOfItsAudio() {
        val processor = processor { 2_000L }
        val input = bytes(40)
        processor.queueInput(ByteBuffer.wrap(input))
        processor.queueEndOfStream()
        assertArrayEquals(ByteArray(8_000) + input, read(processor))
        assertTrue(processor.isEnded())
    }

    @Test fun delaySilenceIsInsertedOnceAcrossVariableInputBatches() {
        val processor = processor { 10L }
        val input = bytes(400)
        val actual = ByteArrayOutputStream()
        var offset = 0
        for (size in listOf(28, 24, 16, 20, 16, 296)) {
            val source = ByteBuffer.wrap(input, offset, size).asReadOnlyBuffer()
            processor.queueInput(source)
            assertEquals(source.limit(), source.position())
            actual.write(read(processor))
            offset += size
        }
        processor.queueEndOfStream()
        actual.write(read(processor))
        assertArrayEquals(ByteArray(40) + input, actual.toByteArray())
        assertTrue(processor.isEnded())
    }

    @Test fun increasingDelayAtRuntimeInsertsOnlyTheDifference() {
        var delay = 0L
        val processor = processor { delay }
        assertTrue(processor.isActive())
        assertArrayEquals(bytes(4), feed(processor, bytes(4)))
        delay = 100L
        assertArrayEquals(ByteArray(400) + bytes(40), feed(processor, bytes(40)))
        delay = 200L
        assertArrayEquals(ByteArray(400) + bytes(40), feed(processor, bytes(40)))
        assertArrayEquals(bytes(40), feed(processor, bytes(40)))
    }

    @Test fun decreasingPositiveDelayDropsOnlyTheDifferenceAcrossInputBatches() {
        var delay = 100L
        val processor = processor { delay }
        feed(processor, bytes(40))
        delay = 0L
        assertArrayEquals(ByteArray(0), feed(processor, bytes(240)))
        val input = bytes(200)
        assertArrayEquals(input.copyOfRange(160, 200), feed(processor, input))
        assertArrayEquals(input, feed(processor, input))
    }

    @Test fun negativeDelayDropsLeadingSamplesAndPassesRemainderImmediately() {
        val processor = processor { -10L }
        val input = bytes(80)
        assertArrayEquals(input.copyOfRange(40, 80), feed(processor, input))
        assertArrayEquals(input, feed(processor, input))
    }

    @Test fun switchingFromPositiveToNegativeDropsBothOffsetsWithoutAccumulating() {
        var delay = 10L
        val processor = processor { delay }
        feed(processor, bytes(80))
        delay = -10L
        val input = bytes(120)
        assertArrayEquals(input.copyOfRange(80, 120), feed(processor, input))
        assertArrayEquals(input, feed(processor, input))
    }

    @Test fun reducingNegativeDelayRestoresTheDifferenceWithSilence() {
        var delay = -20L
        val processor = processor { delay }
        feed(processor, bytes(80))
        delay = -10L
        assertArrayEquals(ByteArray(40) + bytes(40), feed(processor, bytes(40)))
        delay = 0L
        assertArrayEquals(ByteArray(40) + bytes(40), feed(processor, bytes(40)))
        assertArrayEquals(bytes(40), feed(processor, bytes(40)))
    }

    @Test fun aPendingNegativeDropCanBeCancelledBeforeItHasFullyApplied() {
        var delay = -100L
        val processor = processor { delay }
        assertArrayEquals(ByteArray(0), feed(processor, bytes(40))) // Only -10 ms applied.
        delay = -10L
        assertArrayEquals(bytes(40), feed(processor, bytes(40)))
        delay = 0L
        assertArrayEquals(ByteArray(40) + bytes(40), feed(processor, bytes(40)))
    }

    @Test fun increasingNegativeDelayDropsOnlyTheDelta() {
        var delay = -10L
        val processor = processor { delay }
        feed(processor, bytes(40))
        delay = -20L
        val input = bytes(80)
        assertArrayEquals(input.copyOfRange(40, 80), feed(processor, input))
    }

    @Test fun zeroDelayConsumesOnlyTheInputRangeAndReusesOutputStorage() {
        val processor = processor { 0L }
        val source = ByteBuffer.wrap(bytes(24)).asReadOnlyBuffer().apply { position(4); limit(20) }
        processor.queueInput(source)
        assertEquals(20, source.position())
        val first = processor.output
        assertEquals(0, first.position())
        assertArrayEquals(bytes(24).copyOfRange(4, 20), ByteArray(first.remaining()).also(first::get))
        assertEquals(0, processor.output.remaining())
        processor.queueInput(ByteBuffer.wrap(bytes(4)))
        val second = processor.output
        assertSame(first, second)
        assertArrayEquals(bytes(4), ByteArray(second.remaining()).also(second::get))
    }

    @Test fun flushAfterEndOfStreamResetsTheOffsetForTheSeekedTimeline() {
        val processor = processor { 10L }
        feed(processor, bytes(40))
        processor.queueEndOfStream()
        assertTrue(processor.isEnded())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(processor.isEnded())
        assertArrayEquals(ByteArray(40) + bytes(40), feed(processor, bytes(40)))
    }

    @Test fun configureKeepsTheOldSampleRateUntilFlushAppliesTheNewFormat() {
        var delay = 0L
        val processor = processor { delay }
        processor.configure(AudioProcessor.AudioFormat(2_000, 2, C.ENCODING_PCM_16BIT))
        delay = 10L
        assertArrayEquals(ByteArray(40) + bytes(40), feed(processor, bytes(40)))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertArrayEquals(ByteArray(80) + bytes(40), feed(processor, bytes(40)))
    }

    @Test fun delaysAreRoundedToWholeFramesAt44100Hz() {
        val processor = DelayAudioProcessor { 1L }
        processor.configure(AudioProcessor.AudioFormat(44_100, 6, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertArrayEquals(ByteArray(44 * 12) + bytes(12), feed(processor, bytes(12)))
    }

    @Test fun emptyInputDoesNotApplyAnOffsetOrErasePendingOutput() {
        var delay = 0L
        val processor = processor { delay }
        processor.queueInput(ByteBuffer.wrap(bytes(4)))
        delay = 100L
        processor.queueInput(ByteBuffer.allocate(0))
        assertArrayEquals(bytes(4), read(processor))
        assertArrayEquals(ByteArray(400) + bytes(4), feed(processor, bytes(4)))
    }

    @Test fun reusedOutputStorageIsClearedBeforeWritingSilence() {
        var delay = 0L
        val processor = processor { delay }
        feed(processor, bytes(400))
        delay = 10L
        assertArrayEquals(ByteArray(40) + bytes(4), feed(processor, bytes(4)))
    }

    @Test fun unsupportedEncodingStaysInactiveAndResetClearsConfiguration() {
        val processor = DelayAudioProcessor { 0L }
        assertEquals(AudioProcessor.AudioFormat.NOT_SET,
            processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(processor.isActive())
        processor.configure(format)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(processor.isActive())
        processor.reset()
        assertFalse(processor.isActive())
        assertFalse(processor.isEnded())
    }

    private fun processor(delay: () -> Long) = DelayAudioProcessor(delay).also {
        it.configure(format)
        it.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }
    private fun bytes(size: Int) = ByteArray(size) { (it % 251 + 1).toByte() }
    private fun read(processor: DelayAudioProcessor): ByteArray {
        val output = processor.output
        assertEquals(0, output.position())
        assertEquals(0, output.remaining() % 4)
        return ByteArray(output.remaining()).also(output::get)
    }
    private fun feed(processor: DelayAudioProcessor, input: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(input)
        processor.queueInput(buffer)
        assertEquals(buffer.limit(), buffer.position())
        return read(processor)
    }
}
