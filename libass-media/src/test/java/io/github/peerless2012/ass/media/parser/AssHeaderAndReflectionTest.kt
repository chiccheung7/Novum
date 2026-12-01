package io.github.peerless2012.ass.media.parser

import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorOutput
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AssHeaderAndReflectionTest {
    @Test fun acceptsMissingAndEmptyHeaders() {
        assertTrue(AssHeaderParser.parse(Format.Builder().build()).isEmpty())
        assertTrue(AssHeaderParser.parse(Format.Builder().setInitializationData(listOf(byteArrayOf())).build()).isEmpty())
    }

    @Test fun repairsTerminatedHeaderWithoutIndexingPastLastLine() {
        val header = "[Script Info]\nPlayResX: 1280\n\u0000".toByteArray()
        val format = Format.Builder().setInitializationData(listOf("Format: Layer, Start".toByteArray(), header)).build()
        assertTrue(AssHeaderParser.parse(format).decodeToString().contains("[Events]"))
        val truncated = Format.Builder().setInitializationData(listOf("Format: Layer".toByteArray(), "[Events]".toByteArray())).build()
        assertEquals("[Events]", AssHeaderParser.parse(truncated, false).decodeToString())
    }

    @Test fun pinnedMedia3StillHasTheFieldsProtectedByConsumerRules() {
        assertEquals(ExtractorOutput::class.java, AssMatroskaExtractor.extractorOutputField.type)
        assertEquals(ParsableByteArray::class.java, AssMatroskaExtractor.subtitleSampleField.type)
    }
}
