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
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.ui.theme.NovumPalette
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
    @Test fun allSizesKeepSingleAndBilingualDialogueEntirelyOnOneSideOfTheLetterboxEdge() {
        val view = subtitleView()
        for (aspect in listOf(16f / 9f, 1.85f, 2.39f, 2.76f)) {
            val bar = bottomLetterboxHeight(960f, 540f, aspect, VideoScaleMode.Fit)
            for (size in NovumType.SubtitleSizes) {
                for (text in listOf("Dialogue", "中文字幕\nEnglish dialogue")) {
                    val cue = Cue.Builder().setText(text).build()
                    val bitmap = renderPlaced(view, listOf(cue), fontPx = size.value, letterboxPx = bar)
                    val bounds = pixels(bitmap)
                    bitmap.recycle()
                    assertEntireGroupAvoidsBoundary(bounds, bar, "$aspect / $size / $text")
                    assertTrue("$aspect / $size / $text", bounds.minY > bar)
                }
            }
        }
    }

    @Test fun defaultSizePlacesSingleAndBilingualGlyphsNearTheTopOfASufficientBlackBar() {
        for ((text, aspect) in listOf("Dialogue" to 2.39f, "中文字幕\nEnglish dialogue" to 2.76f)) {
            val bar = bottomLetterboxHeight(960f, 540f, aspect, VideoScaleMode.Fit)
            val boundary = 540f - bar
            val original = Cue.Builder().setText(text).build()
            val image = renderPlaced(subtitleView(), listOf(original), fontPx = 26f, letterboxPx = bar)
            val bounds = pixels(image)
            image.recycle()
            assertTrue("Default glyphs need a small gap below the picture edge", bounds.minY >= boundary + 6f)
            assertTrue("Default glyphs must stay close to the black bar top", bounds.minY <= boundary + 20f)
            assertTrue("The whole dialogue must fit before the screen safe edge", bounds.maxY <= 534)
            assertEquals(Cue.DIMEN_UNSET, original.line, 0f)
        }
    }

    @Test fun dialoguePlacementMeasuresWrappingAndLeavesAuthoredCoordinatesAndBitmapsAlone() {
        val typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val text = "Long dialogue is measured after it wraps in the available horizontal space"
        val wide = withUserSubtitleStyle(Cue.Builder().setText(text).build())
        val narrow = wide.buildUpon().setSize(.3f).build()
        val wideHeight = measureSubtitleCueHeight(wide, 26f, typeface, 960)
        val narrowHeight = measureSubtitleCueHeight(narrow, 26f, typeface, 960)
        assertTrue("Actual wrapping must increase the reserved group height", narrowHeight > wideHeight * 1.5f)
        val sign = Cue.Builder().setText("Top sign").setPosition(.5f)
            .setLine(.15f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build()
        val graphic = Cue.Builder().setBitmap(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)).build()
        val vertical = Cue.Builder().setText("竖排").setVerticalType(Cue.VERTICAL_TYPE_RL).build()
        val positioned = positionDefaultSubtitleCues(listOf(wide, sign, graphic, vertical), viewportWidthPx = 960, screenHeightPx = 540,
            fontPx = 26f, typeface = typeface, letterboxPx = 70f, offsetLevel = 1, controlsShown = true)
        assertTrue("Ordinary dialogue receives an explicit measured top anchor", positioned.first().line != Cue.DIMEN_UNSET)
        assertEquals(Cue.ANCHOR_TYPE_START, positioned.first().lineAnchor)
        assertSame(sign, positioned[1])
        assertSame(graphic, positioned[2])
        assertSame(vertical, positioned[3])
    }

    @Test fun largerWrappedDialogueFallsBackAsAWholeInsteadOfStraddlingTheBlackBar() {
        val bar = bottomLetterboxHeight(960f, 540f, 2.39f, VideoScaleMode.Fit)
        val cue = Cue.Builder().setText("中文字幕第一行\n中文字幕第二行\nEnglish first line\nEnglish second line").build()
        val image = renderPlaced(subtitleView(), listOf(cue), fontPx = 40f, letterboxPx = bar)
        val bounds = pixels(image)
        image.recycle()
        assertTrue("A group that cannot fit the black bar belongs entirely above it", bounds.maxY < 540f - bar - 6f)
        assertTrue("All dialogue rows must remain visible", bounds.minY > bar)
    }

    @Test fun manualStepsAndPlaybackControlsKeepActualGlyphsOffThePictureBlackBarBoundary() {
        val bar = bottomLetterboxHeight(960f, 540f, 2.39f, VideoScaleMode.Fit)
        for (text in listOf("Dialogue", "中文字幕\nEnglish dialogue")) {
            val cue = Cue.Builder().setText(text).build()
            for (level in 0..4) for (controls in listOf(false, true)) {
                val image = renderPlaced(subtitleView(), listOf(cue), fontPx = 26f, letterboxPx = bar,
                    offsetLevel = level, controlsShown = controls)
                val bounds = pixels(image)
                image.recycle()
                assertEntireGroupAvoidsBoundary(bounds, bar, "$text / $level / $controls")
                if (controls) assertTrue("Visible controls must remain below the entire dialogue", bounds.maxY <= 344)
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
        val cue = Cue.Builder().setText("Long dialogue near the right edge of the picture")
            .setPosition(0.65f).setPositionAnchor(Cue.ANCHOR_TYPE_START).build()
        for (size in NovumType.SubtitleSizes) {
            val bitmap = renderPlaced(view, listOf(cue), fontPx = size.value, letterboxPx = bar)
            val bounds = pixels(bitmap)
            bitmap.recycle()
            assertTrue("$size left", bounds.minX >= 620)
            assertEntireGroupAvoidsBoundary(bounds, bar, "$size / right-aligned")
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
        val secondary = pixels(image, NovumPalette.PaperFaint.toArgb())
        assertTrue(main.maxY < secondary.minY)
        assertTrue("Secondary text must be visibly smaller", secondary.height < main.height)
        assertSecondaryOpacity(image, secondary)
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

    @Test fun secondaryLanguageOverridesEmbeddedColourWithoutChangingPrimaryOrSource() {
        val source = SpannableString("English\n中文字幕").apply {
            setSpan(ForegroundColorSpan(Color.GREEN), 0, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Color.RED), 8, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val result = withUserSubtitleStyle(Cue.Builder().setText(source).build(), "chi").text as Spanned
        assertEquals("中文字幕\nEnglish", result.toString())
        assertSecondaryScale(result, "English")
        val primaryColour = result.getSpans(0, 4, ForegroundColorSpan::class.java).last().foregroundColor
        assertEquals(Color.RED, primaryColour)
        val sourceColours = source.getSpans(0, source.length, ForegroundColorSpan::class.java).map { it.foregroundColor }
        assertEquals(listOf(Color.GREEN, Color.RED), sourceColours)

        val englishPrimary = withUserSubtitleStyle(Cue.Builder().setText(source).build(), "en").text as Spanned
        assertEquals("English\n中文字幕", englishPrimary.toString())
        assertSecondaryScale(englishPrimary, "中文字幕")
        assertEquals(Color.GREEN, englishPrimary.getSpans(0, 7, ForegroundColorSpan::class.java).last().foregroundColor)
    }

    @Test fun twoSpeakersInOneLanguageKeepTheirAuthoredColoursAndUnderline() {
        val source = SpannableString("First speaker\nSecond speaker").apply {
            setSpan(ForegroundColorSpan(Color.RED), 0, 13, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Color.GREEN), 14, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(UnderlineSpan(), 14, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val result = withUserSubtitleStyle(Cue.Builder().setText(source).build(), "en").text as Spanned
        assertEquals(source.toString(), result.toString())
        assertTrue(result.getSpans(0, result.length, RelativeSizeSpan::class.java).isEmpty())
        assertEquals(listOf(Color.RED, Color.GREEN),
            result.getSpans(0, result.length, ForegroundColorSpan::class.java).map { it.foregroundColor })
        assertEquals(1, result.getSpans(14, result.length, UnderlineSpan::class.java).size)
    }

    @Test fun metadataColourOnSecondaryRowsRetainsTheirItalicAndUnderline() {
        val source = SpannableString("中文字幕\nEnglish dialogue").apply {
            setSpan(TextAppearanceSpan("serif", Typeface.BOLD_ITALIC, 90,
                ColorStateList.valueOf(Color.GREEN), null), 5, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(UnderlineSpan(), 5, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val result = withUserSubtitleStyle(Cue.Builder().setText(source).build(), "chi").text as Spanned
        assertSecondaryScale(result, "English dialogue")
        assertEquals(Typeface.ITALIC, result.getSpans(5, result.length, StyleSpan::class.java).single().style)
        assertEquals(1, result.getSpans(5, result.length, UnderlineSpan::class.java).size)
        assertTrue(result.getSpans(5, result.length, TextAppearanceSpan::class.java).isEmpty())
        assertEquals(1, source.getSpans(5, source.length, TextAppearanceSpan::class.java).size)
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
        val colours = text.getSpans(text.getSpanStart(span), text.getSpanEnd(span), ForegroundColorSpan::class.java)
        assertTrue("Secondary rows must have the same colour and opacity as detail genre labels", colours.isNotEmpty())
        assertEquals(NovumPalette.PaperFaint.toArgb(), colours.last().foregroundColor)
    }

    private fun assertSecondaryOpacity(image: Bitmap, bounds: PixelBounds) {
        var maximumAlpha = 0
        for (y in bounds.minY..bounds.maxY) for (x in bounds.minX..bounds.maxX) {
            val pixel = image.getPixel(x, y)
            if (Color.red(pixel) > 240 && Color.green(pixel) > 240 && Color.blue(pixel) > 240) {
                maximumAlpha = maxOf(maximumAlpha, Color.alpha(pixel))
            }
        }
        assertEquals("Actual secondary glyphs must retain metadata opacity",
            Color.alpha(NovumPalette.PaperFaint.toArgb()), maximumAlpha)
    }

    private fun colored(text: String, color: Int) = SpannableString(text).apply {
        setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun subtitleView() = SubtitleView(ApplicationProvider.getApplicationContext<Context>())

    private fun renderPlaced(view: SubtitleView, cues: List<Cue>, fontPx: Float, letterboxPx: Float,
        offsetLevel: Int = 0, controlsShown: Boolean = false): Bitmap {
        val typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val positioned = positionDefaultSubtitleCues(cues, viewportWidthPx = 960, screenHeightPx = 540,
            fontPx = fontPx, typeface = typeface, letterboxPx = letterboxPx,
            offsetLevel = offsetLevel, controlsShown = controlsShown, primaryLanguage = "chi")
        return render(view, positioned, fontPx = fontPx, bottomFraction = 0f, typeface = typeface, primaryLanguage = "chi")
    }

    private fun assertEntireGroupAvoidsBoundary(bounds: PixelBounds, letterbox: Float, label: String) {
        assertTrue("$label must remain inside the screen", bounds.minY >= 0 && bounds.maxY <= 534)
        if (letterbox > 0f) assertTrue("$label must leave a gap on one side of the picture edge",
            bounds.maxY <= 540f - letterbox - 6f || bounds.minY >= 540f - letterbox + 6f)
    }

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
