package com.novum.tv.ui.screen.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TextAppearanceSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import androidx.compose.ui.unit.dp
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.ui.theme.NovumType
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubtitleRenderingControlsTest {
    @Test fun allSizesKeepSingleAndBilingualDialogueAboveTheLetterbox() {
        val view = subtitleView()
        for (aspect in listOf(16f / 9f, 1.85f, 2.39f, 2.76f)) {
            val bar = bottomLetterboxHeight(960f, 540f, aspect, VideoScaleMode.Fit)
            val fraction = subtitleIdleBottom(540.dp, bar.dp) / 540.dp
            for (size in NovumType.SubtitleSizes) {
                for (text in listOf("Dialogue", "中文字幕\nEnglish dialogue")) {
                    val cue = Cue.Builder().setText(text).build()
                    val bitmap = render(view, listOf(cue), fontPx = size.value, bottomFraction = fraction)
                    val bounds = pixels(bitmap)
                    bitmap.recycle()
                    assertTrue("$aspect / $size / $text", bounds.maxY < 540f - bar - 10f)
                    assertTrue("$aspect / $size / $text", bounds.minY > bar)
                }
            }
        }
    }

    @Test fun horizontalPositionAloneStillUsesTheSafeBottom() {
        val cue = Cue.Builder().setText("Left").setPosition(0.25f).build()
        assertTrue(usesDefaultSubtitlePosition(cue))
        assertFalse(usesDefaultSubtitlePosition(cue.buildUpon().setLine(0.8f, Cue.LINE_TYPE_FRACTION).build()))
        assertFalse(usesDefaultSubtitlePosition(cue.buildUpon().setVerticalType(Cue.VERTICAL_TYPE_RL).build()))
    }

    @Test fun rightSideDialogueWrapsUpwardWithoutChangingItsHorizontalAnchor() {
        val view = subtitleView()
        val bar = bottomLetterboxHeight(960f, 540f, 2.39f, VideoScaleMode.Fit)
        val fraction = subtitleIdleBottom(540.dp, bar.dp) / 540.dp
        val cue = Cue.Builder().setText("Long dialogue near the right edge of the picture")
            .setPosition(0.65f).setPositionAnchor(Cue.ANCHOR_TYPE_START).build()
        for (size in NovumType.SubtitleSizes) {
            val bitmap = render(view, listOf(cue), fontPx = size.value, bottomFraction = fraction)
            val bounds = pixels(bitmap)
            bitmap.recycle()
            assertTrue("$size left", bounds.minX >= 620)
            assertTrue("$size bottom", bounds.maxY < 540f - bar - 10f)
            assertTrue("$size top", bounds.minY > bar)
        }
        assertEquals(Cue.DIMEN_UNSET, cue.size, 0f)
    }

    @Test fun liveSizeControlOverridesBothCueAndSpanSizes() {
        val source = SpannableString("SUBTITLE SIZE").apply {
            setSpan(AbsoluteSizeSpan(90), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(2f), 9, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val cues = listOf(Cue.Builder().setText(source).setTextSize(0.15f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build())
        val view = subtitleView()
        val small = pixels(render(view, cues, fontPx = 24f))
        val large = pixels(render(view, cues, fontPx = 48f))
        assertTrue("Changing size must change the actual rendered glyph height", large.height > small.height * 1.5f)
        assertTrue("Changing size must change the actual rendered width", large.width > small.width * 1.5f)
        assertEquals(0.15f, cues.single().textSize, 0.001f)
        assertEquals(1, source.getSpans(0, source.length, AbsoluteSizeSpan::class.java).size)
    }

    @Test fun liveWeightControlOverridesSourceBoldInsteadOfStackingIt() {
        val bold = SpannableString("WEIGHT MMM WWW").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val view = subtitleView()
        val plain = pixels(render(view, listOf(Cue.Builder().setText(bold.toString()).build())))
        val normal = pixels(render(view, listOf(Cue.Builder().setText(bold).build())))
        val heavy = pixels(render(view, listOf(Cue.Builder().setText(bold).build()), typeface = Typeface.create("sans-serif", Typeface.BOLD)))
        assertEquals("Embedded bold must not defeat normal", plain.count, normal.count)
        assertTrue("Selecting bold must visibly increase glyph weight", heavy.count > normal.count * 1.08f)
        val normalAgain = pixels(render(view, listOf(Cue.Builder().setText(bold).build())))
        assertEquals(normal.count, normalAgain.count)
    }

    @Test fun userFontOverrideKeepsItalicColorAndUnderlineAndDoesNotMutateSource() {
        val source = SpannableString("styled").apply {
            setSpan(StyleSpan(Typeface.BOLD_ITALIC), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(TypefaceSpan("serif"), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Color.RED), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(UnderlineSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val result = withUserSubtitleStyle(Cue.Builder().setText(source).build()).text as Spanned
        assertEquals(Typeface.ITALIC, result.getSpans(0, result.length, StyleSpan::class.java).single().style)
        assertTrue(result.getSpans(0, result.length, TypefaceSpan::class.java).isEmpty())
        assertEquals(Color.RED, result.getSpans(0, result.length, ForegroundColorSpan::class.java).single().foregroundColor)
        assertEquals(1, result.getSpans(0, result.length, UnderlineSpan::class.java).size)
        assertEquals(Typeface.BOLD_ITALIC, source.getSpans(0, source.length, StyleSpan::class.java).single().style)
    }

    @Test fun textAppearanceDoesNotOverrideUserWeightAndRetainsItsColour() {
        val source = SpannableString("APPEARANCE").apply {
            setSpan(TextAppearanceSpan("serif", Typeface.NORMAL, 90,
                ColorStateList.valueOf(Color.RED), null), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val cue = Cue.Builder().setText(source).build()
        val result = withUserSubtitleStyle(cue).text as Spanned
        assertTrue(result.getSpans(0, result.length, TextAppearanceSpan::class.java).isEmpty())
        val normal = pixels(render(subtitleView(), listOf(cue)), Color.RED)
        val bold = pixels(render(subtitleView(), listOf(cue), typeface = Typeface.create("sans-serif", Typeface.BOLD)), Color.RED)
        assertTrue(bold.count > normal.count * 1.08f)
    }

    @Test fun mergedBilingualCuesPutPreferredChineseAboveSmallerSecondaryLanguage() {
        val cues = normalizeSubtitleCues(listOf(
            Cue.Builder().setText(colored("SECONDARY LANGUAGE", Color.GREEN)).setTextSize(70f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build(),
            Cue.Builder().setText(colored("千与千寻 中文字幕", Color.RED)).setTextSize(70f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build(),
        ))
        val styled = withUserSubtitleStyle(cues.single(), "chi").text as Spanned
        assertEquals("千与千寻 中文字幕\nSECONDARY LANGUAGE", styled.toString())
        assertSecondaryScale(styled, "SECONDARY LANGUAGE")
        val image = render(subtitleView(), cues, fontPx = 40f, primaryLanguage = "chi")
        val main = pixels(image, Color.RED)
        val secondary = pixels(image, Color.GREEN)
        assertTrue(main.maxY < secondary.minY)
        assertTrue("Secondary text must be visibly smaller", secondary.height < main.height)
        val preview = File("build/reports/ui-preview/subtitle-bilingual.png")
        preview.parentFile?.mkdirs()
        preview.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun singleCueMultilineBilingualTextGetsTheSameOrderingAndScale() {
        val cue = Cue.Builder().setText("English\n中文字幕").build()
        val result = withUserSubtitleStyle(cue, "chi").text as Spanned
        assertEquals("中文字幕\nEnglish", result.toString())
        assertSecondaryScale(result, "English")
    }

    @Test fun preferredEnglishIsPrimaryAndMonolingualRowsDoNotBecomeSecondary() {
        val english = withUserSubtitleStyle(Cue.Builder().setText("中文字幕\nEnglish").build(), "en").text as Spanned
        assertEquals("English\n中文字幕", english.toString())
        assertSecondaryScale(english, "中文字幕")
        val mono = withUserSubtitleStyle(Cue.Builder().setText("First speaker\nSecond speaker").build()).text as Spanned
        assertEquals("First speaker\nSecond speaker", mono.toString())
        assertTrue(mono.getSpans(0, mono.length, RelativeSizeSpan::class.java).isEmpty())
    }

    @Test fun wrappedBilingualRowsStayTogetherAndDoNotShrinkPrimaryRows() {
        val result = withUserSubtitleStyle(Cue.Builder().setText("English first\nEnglish second\n中文第一行\n中文第二行").build(), "chi").text as Spanned
        assertEquals("中文第一行\n中文第二行\nEnglish first\nEnglish second", result.toString())
        assertEquals(2, result.getSpans(0, result.length, RelativeSizeSpan::class.java).size)
        assertTrue(result.getSpans(0, result.toString().indexOf("English"), RelativeSizeSpan::class.java).isEmpty())
    }

    @Test fun japaneseOnlyLineBreakIsNotMistakenForBilingualText() {
        val original = "千尋\nここで待っていて"
        val result = withUserSubtitleStyle(Cue.Builder().setText(original).build(), "chi").text as Spanned
        assertEquals(original, result.toString())
        assertTrue(result.getSpans(0, result.length, RelativeSizeSpan::class.java).isEmpty())
    }

    @Test fun allKanjiRowStaysWithJapaneseInJapaneseEnglishSubtitles() {
        val result = withUserSubtitleStyle(Cue.Builder().setText("English\n危険\n今すぐ逃げて").build(), "jpn").text as Spanned
        assertEquals("危険\n今すぐ逃げて\nEnglish", result.toString())
        assertSecondaryScale(result, "English")
    }

    @Test fun assBottomDialogueRespondsToLiveHeightWithoutMovingSignsOrBitmap() {
        val dialogue = Cue.Builder().setText("ASS HEIGHT")
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(0.95f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()
        assertTrue(isBottomSubtitleDialogue(dialogue))
        val view = subtitleView()
        val low = pixels(render(view, listOf(dialogue)))
        val high = pixels(render(view, shiftPositionedSubtitleCues(listOf(dialogue), 0.2f)))
        assertTrue("Height must move actual ASS-like text upward", low.minY - high.minY >= 100)
        val sign = dialogue.buildUpon().setLine(0.15f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build()
        val offCentre = dialogue.buildUpon().setPosition(0.2f).build()
        val bitmap = Cue.Builder().setBitmap(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)).build()
        listOf(sign, offCentre, bitmap).forEach {
            assertFalse(isBottomSubtitleDialogue(it))
            assertSame(it, shiftPositionedSubtitleCues(listOf(it), 0.2f).single())
        }
        assertSame(bitmap, withUserSubtitleStyle(bitmap))
    }

    @Test fun shiftingDistinctAssDialogueRowsPreservesTheirSeparationEvenAtAnEdge() {
        fun row(text: String, line: Float) = Cue.Builder().setText(text)
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setLine(line, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()
        val original = listOf(row("中文", 0.85f), row("English", 0.95f))
        listOf(-0.3f, 0.2f, 1f).forEach { delta ->
            val shifted = shiftPositionedSubtitleCues(original, delta)
            assertEquals(0.1f, shifted[1].line - shifted[0].line, 0.001f)
            assertEquals(0.5f, shifted.first().position, 0.001f)
        }
        val coloured = listOf(
            original[0].buildUpon().setText(colored("中文", Color.RED)).build(),
            original[1].buildUpon().setText(colored("English", Color.GREEN)).build(),
        )
        val image = render(subtitleView(), shiftPositionedSubtitleCues(coloured, 1f, lineHeightFraction = 40f * 1.5f / 540f))
        assertTrue("Clamping a group must not collapse the actual glyph rows",
            pixels(image, Color.RED).maxY < pixels(image, Color.GREEN).minY)
    }

    private fun assertSecondaryScale(text: Spanned, secondary: String) {
        val span = text.getSpans(0, text.length, RelativeSizeSpan::class.java).single()
        assertEquals(SECONDARY_SUBTITLE_SCALE, span.sizeChange, 0.001f)
        assertEquals(text.toString().indexOf(secondary), text.getSpanStart(span))
        assertEquals(text.length, text.getSpanEnd(span))
    }

    private fun colored(text: String, color: Int) = SpannableString(text).apply {
        setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun subtitleView() = SubtitleView(ApplicationProvider.getApplicationContext<Context>())

    private fun render(view: SubtitleView, cues: List<Cue>, fontPx: Float = 40f, bottomFraction: Float = 0.08f,
        typeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL), primaryLanguage: String = ""): Bitmap {
        val style = CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, typeface)
        configureSubtitleView(view, cues, style, fontPx, bottomFraction, primaryLanguage)
        view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 540)
        return Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private data class PixelBounds(val minX: Int, val maxX: Int, val minY: Int, val maxY: Int, val count: Int) {
        val height get() = maxY - minY + 1
        val width get() = maxX - minX + 1
    }

    private fun pixels(bitmap: Bitmap, color: Int = Color.WHITE): PixelBounds {
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        var count = 0
        val data = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        data.forEachIndexed { index, pixel ->
            if (Color.alpha(pixel) > 100 && kotlin.math.abs(Color.red(pixel) - Color.red(color)) < 80 &&
                kotlin.math.abs(Color.green(pixel) - Color.green(color)) < 80 && kotlin.math.abs(Color.blue(pixel) - Color.blue(color)) < 80) {
                val x = index % bitmap.width
                val y = index / bitmap.width
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
                count++
            }
        }
        assertTrue("Subtitle must produce visible pixels", count > 0)
        return PixelBounds(minX, maxX, minY, maxY, count)
    }
}
