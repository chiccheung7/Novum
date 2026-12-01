package io.github.peerless2012.ass.media.extractor

import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.text.AssSubtitleExtractorOutput

/** MIT upstream adapter with bounded attachments and null-safe attachment metadata. */
@UnstableApi
class AssMatroskaExtractor(
    subtitleParserFactory: SubtitleParser.Factory,
    private val assHandler: AssHandler,
    flags: Int = 0,
) : MatroskaExtractor(subtitleParserFactory, flags) {
    private var currentAttachmentName: String? = null
    private var currentAttachmentMime: String? = null
    internal val subtitleSample: ParsableByteArray get() = subtitleSampleField.get(this) as ParsableByteArray

    override fun getElementType(id: Int): Int = when (id) {
        ID_ATTACHMENTS, ID_ATTACHED_FILE -> EbmlProcessor.ELEMENT_TYPE_MASTER
        ID_FILE_NAME, ID_FILE_MIME_TYPE -> EbmlProcessor.ELEMENT_TYPE_STRING
        ID_FILE_DATA -> EbmlProcessor.ELEMENT_TYPE_BINARY
        else -> super.getElementType(id)
    }

    override fun isLevel1Element(id: Int) = super.isLevel1Element(id) || id == ID_ATTACHMENTS

    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
        when (id) {
            ID_EBML -> {
                // init() is final. Wrap after its internal SubtitleTranscodingExtractorOutput so
                // raw SSA still reaches libass before the no-op parser consumes it.
                val output = extractorOutputField.get(this) as ExtractorOutput
                if (output !is AssSubtitleExtractorOutput) {
                    extractorOutputField.set(this, AssSubtitleExtractorOutput(output, assHandler, this))
                }
                super.startMasterElement(id, contentPosition, contentSize)
            }
            ID_ATTACHED_FILE -> clearAttachment()
            else -> super.startMasterElement(id, contentPosition, contentSize)
        }
    }

    override fun endMasterElement(id: Int) {
        when (id) {
            ID_VIDEO -> {
                val video = getCurrentTrack(id)
                assHandler.setVideoSize(video.width, video.height)
                super.endMasterElement(id)
            }
            ID_ATTACHED_FILE -> clearAttachment()
            else -> super.endMasterElement(id)
        }
    }

    override fun stringElement(id: Int, value: String) {
        when (id) {
            ID_FILE_NAME -> currentAttachmentName = value
            ID_FILE_MIME_TYPE -> currentAttachmentMime = value
            else -> super.stringElement(id, value)
        }
    }

    override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
        if (id != ID_FILE_DATA) {
            super.binaryElement(id, contentSize, input)
            return
        }
        val reservation = assHandler.reserveFont(currentAttachmentName, currentAttachmentMime, contentSize)
        if (reservation == null) {
            if (contentSize > 0) input.skipFully(contentSize)
            return
        }
        // Reservation checks both the 16 MiB individual and 32 MiB media budget before allocation.
        val bytes = ByteArray(contentSize)
        input.readFully(bytes, 0, bytes.size)
        assHandler.addFont(reservation, bytes)
    }

    private fun clearAttachment() {
        currentAttachmentName = null
        currentAttachmentMime = null
    }

    companion object {
        private const val ID_EBML = 0x1A45DFA3
        private const val ID_VIDEO = 0xE0
        private const val ID_ATTACHMENTS = 0x1941A469
        private const val ID_ATTACHED_FILE = 0x61A7
        private const val ID_FILE_NAME = 0x466E
        private const val ID_FILE_MIME_TYPE = 0x4660
        private const val ID_FILE_DATA = 0x465C

        internal val extractorOutputField = MatroskaExtractor::class.java
            .getDeclaredField("extractorOutput").apply { isAccessible = true }
        internal val subtitleSampleField = MatroskaExtractor::class.java
            .getDeclaredField("subtitleSample").apply { isAccessible = true }
    }
}
