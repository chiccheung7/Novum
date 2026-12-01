package io.github.peerless2012.ass.media.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssTrackOutputTest {
    @Test fun acceptsMedia3CentisecondPrefixAndIgnoresUnusedBufferCapacity() {
        val text = "Dialogue: 0:00:00:00,0:00:02:35,1,0,Default,,0,0,0,,Hello"
        val bytes = (text + ",unused capacity").toByteArray()
        val parsed = parseAssMatroskaSample(bytes, text.length)!!
        assertEquals(2350L, parsed.durationMs)
        assertEquals("1,0,Default,,0,0,0,,Hello", bytes.decodeToString(parsed.dataOffset, text.length))
    }

    @Test fun toleratesShortAndMalformedSamples() {
        for (text in listOf("", "no delimiters", "one,comma", "prefix,bad,end", "prefix,0:00:00:00,text")) {
            assertNull(parseAssMatroskaSample(text.toByteArray(), text.length))
        }
    }

    @Test fun validatesTimeFieldsAndOverflow() {
        assertEquals(3_723_450L, parseAssTimecodeMs("1:02:03.45"))
        assertEquals(2_500L, parseAssTimecodeMs("00:02:5"))
        assertNull(parseAssTimecodeMs("1:99:00.00"))
        assertNull(parseAssTimecodeMs("99999999999999999:00:00.00"))
    }
}
