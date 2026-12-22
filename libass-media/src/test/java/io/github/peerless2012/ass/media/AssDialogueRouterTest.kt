package io.github.peerless2012.ass.media

import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssDialogueRouterTest {
    @Test fun extractsOnlyPlainBottomDialogueAndRetainsDecorativeOrPositionedEvents() {
        val router = AssDialogueRouter(HEADER)
        val source = HEADER + listOf(
            "Dialogue: 0,0:00:01.00,0:00:03.00,Bottom,,0,0,0,,Plain\\N对白",
            "Dialogue: 0,0:00:01.00,0:00:03.00,Top,,0,0,0,,Top sign",
            "Dialogue: 0,0:00:01.00,0:00:03.00,Bottom,,0,0,0,,{\\an8}Sign override",
            "Dialogue: 0,0:00:01.00,0:00:03.00,Bottom,,0,0,0,,{\\pos(500,500)}Placed",
            "Dialogue: 0,0:00:01.00,0:00:03.00,Bottom,,0,0,0,,{\\t(0,100,\\fscx130)}Animated",
        ).joinToString("\n", postfix = "\n")

        val native = router.routeFullFile(source)
        assertFalse(native.contains(",,Plain\\N对白"))
        assertTrue(native.contains(",,Top sign"))
        assertTrue(native.contains(",,{\\an8}Sign override"))
        assertTrue(native.contains(",,{\\pos(500,500)}Placed"))
        assertTrue(native.contains(",,{\\t(0,100,\\fscx130)}Animated"))
        assertTrue(router.cuesAt(999).isEmpty())
        assertEquals(listOf("Plain\n对白"), router.cuesAt(1_000).map { it.text.toString() })
        assertTrue(router.cuesAt(3_000).isEmpty())
        assertEquals(listOf("Plain\n对白"), router.cuesAt(2_000).map { it.text.toString() })
    }

    @Test fun retainsBasicAuthorColorWeightItalicAndUnderlineForRoutedDialogue() {
        val router = AssDialogueRouter(HEADER)
        router.routeFullFile(HEADER + "Dialogue: 0,0:00:00.00,0:00:02.00,Bottom,,0,0,0,,{\\i0}plain {\\i1\\u1\\s1\\1c&H00FF00&}emphasis")
        val text = router.cuesAt(500).single().text as android.text.Spanned
        val italic = text.getSpans(0, text.length, StyleSpan::class.java)
        assertTrue(italic.any { it.style == android.graphics.Typeface.ITALIC && text.getSpanStart(it) < text.length })
        assertNotNull(text.getSpans(0, text.length, UnderlineSpan::class.java).firstOrNull())
        assertNotNull(text.getSpans(0, text.length, StrikethroughSpan::class.java).firstOrNull())
        val green = text.getSpans(0, text.length, ForegroundColorSpan::class.java).last()
        assertEquals(android.graphics.Color.GREEN, green.foregroundColor)
        assertEquals("plain emphasis", text.toString())
    }

    @Test fun matroskaChunksAreIndexedOnceAndTimeLookupHandlesEndsAndSeeks() {
        val router = AssDialogueRouter(HEADER)
        assertTrue(router.routeChunk(2_000, 2_000, "2,0,Bottom,,0,0,0,,second"))
        assertTrue(router.routeChunk(0, 1_000, "1,0,Bottom,,0,0,0,,first"))
        assertTrue(router.routeChunk(1_000, 3_000, "3,0,Bottom,,0,0,0,,overlap"))
        assertFalse(router.routeChunk(8_000, 0, "4,0,Bottom,,0,0,0,,invalid"))
        assertEquals(listOf("first"), router.cuesAt(999).map { it.text.toString() })
        assertEquals(listOf("overlap"), router.cuesAt(1_000).map { it.text.toString() })
        assertEquals(listOf("second", "overlap"), router.cuesAt(2_000).map { it.text.toString() })
        assertEquals(listOf("second", "overlap"), router.cuesAt(3_500).map { it.text.toString() })
        assertTrue(router.cuesAt(4_000).isEmpty())
        assertEquals(listOf("first"), router.cuesAt(500).map { it.text.toString() })
        router.clear()
        assertTrue(router.cuesAt(500).isEmpty())
    }

    @Test fun nonDefaultOrUnknownFormatsFailClosedAndKeepAllEventsNative() {
        val unknownStyle = HEADER.replace("Style: Bottom", "Style: Bottom")
        val router = AssDialogueRouter(unknownStyle)
        val source = HEADER + "Dialogue: 0,0:00:00.00,0:00:01.00,Missing,,0,0,0,,safe fallback\n"
        assertTrue(router.routeFullFile(source).contains(",,safe fallback"))
        assertTrue(router.cuesAt(500).isEmpty())
    }

    @Test fun sourceFormattingSpansRemainAttachedToExtractedCueText() {
        val router = AssDialogueRouter(HEADER)
        router.routeFullFile(HEADER + "Dialogue: 0,0:00:00.00,0:00:01.00,Bottom,,0,0,0,,{\\b1}bold")
        val cue = router.cuesAt(100).single()
        assertEquals(Cue.DIMEN_UNSET, cue.line, 0f)
        assertEquals(android.text.Layout.Alignment.ALIGN_CENTER, cue.textAlignment)
        assertNotNull((cue.text as android.text.Spanned).getSpans(0, cue.text!!.length, StyleSpan::class.java).firstOrNull())
        assertNull(router.cuesAt(1_000).firstOrNull())
    }

    @Test fun nonzeroOrUnparseableStyleAnglesStayNativeInFilesAndChunks() {
        for (angle in listOf("45", "-15", "0.0001", "invalid", "NaN", "Infinity", "")) {
            val header = headerWithBottomAngle(angle)
            assertStaysNativeInFilesAndChunks(header, "0,0,0", "angled dialogue", "angle '$angle'")
        }
    }

    @Test fun nonzeroOrUnparseableEventMarginsStayNativeInFilesAndChunks() {
        for (marginIndex in 0..2) {
            for (margin in listOf("1", "-1", "invalid", "", "0.0", "2147483648")) {
                val margins = MutableList(3) { "0" }.apply { this[marginIndex] = margin }.joinToString(",")
                assertStaysNativeInFilesAndChunks(HEADER, margins, "positioned dialogue",
                    "margin $marginIndex = '$margin'")
            }
        }
    }

    @Test fun resetToRotatedOrUnparseableStyleStaysNativeInFilesAndChunks() {
        for (angle in listOf("30", "invalid")) {
            val resetStyle = headerWithBottomAngle(angle).lineSequence()
                .first { it.startsWith("Style: Bottom,") }.replace("Style: Bottom,", "Style: Reset,")
            val header = HEADER.replace("[Events]", "$resetStyle\n[Events]")
            assertStaysNativeInFilesAndChunks(header, "0,0,0", "{\\rReset}reset dialogue", "reset angle '$angle'")
        }
    }

    @Test fun zeroStyleAngleAndZeroPaddedEventMarginsRemainRoutable() {
        val header = headerWithBottomAngle("0.0")
        val fileRouter = AssDialogueRouter(header)
        val event = "Dialogue: 0,0:00:00.00,0:00:01.00,Bottom,,0000, 0 ,-0,,plain dialogue"
        assertFalse(fileRouter.routeFullFile(header + event).contains(event))
        assertEquals(listOf("plain dialogue"), fileRouter.cuesAt(500).map { it.text.toString() })

        val chunkRouter = AssDialogueRouter(header)
        assertTrue(chunkRouter.routeChunk(0, 1_000, "1,0,Bottom,,0000, 0 ,-0,,plain dialogue"))
        assertEquals(listOf("plain dialogue"), chunkRouter.cuesAt(500).map { it.text.toString() })
    }

    private fun assertStaysNativeInFilesAndChunks(header: String, margins: String, text: String, message: String) {
        val event = "Dialogue: 0,0:00:00.00,0:00:01.00,Bottom,,$margins,,$text"
        val fileRouter = AssDialogueRouter(header)
        assertTrue(message, fileRouter.routeFullFile(header + event).contains(event))
        assertTrue(message, fileRouter.cuesAt(500).isEmpty())

        val chunkRouter = AssDialogueRouter(header)
        assertFalse(message, chunkRouter.routeChunk(0, 1_000, "1,0,Bottom,,$margins,,$text"))
        assertTrue(message, chunkRouter.cuesAt(500).isEmpty())
    }

    private fun headerWithBottomAngle(angle: String): String = HEADER.lineSequence().joinToString("\n", postfix = "\n") { line ->
        if (line.startsWith("Style: Bottom,")) {
            line.substringAfter("Style: ").split(',').toMutableList().apply { this[14] = angle }
                .joinToString(",", prefix = "Style: ")
        } else line
    }

    private companion object {
        val HEADER = """[Script Info]
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720
[V4+ Styles]
Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,Alignment,MarginL,MarginR,MarginV,Encoding
Style: Bottom,Arial,42,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,2,2,20,20,30,1
Style: Top,Arial,42,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,2,8,20,20,30,1
[Events]
Format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text
"""
    }
}
