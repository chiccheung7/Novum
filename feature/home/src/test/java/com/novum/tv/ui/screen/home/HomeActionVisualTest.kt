package com.novum.tv.ui.screen.home

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.model.HomeEntry
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumFocusTokens
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Offline pixel preview of the real Hero, with fictional metadata and no network assets. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeActionVisualTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun heroPlaybackIconAndContentSizedButtonRenderWithoutClipping() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp).background(NovumPalette.Ink).padding(top = 120.dp)) {
                        val page = remember { mutableIntStateOf(0) }
                        HeroSection(
                            entry = HomeEntry(
                                id = "offline-hero",
                                title = "星海来信",
                                type = "Movie",
                                year = 2026,
                                rating = 8.7f,
                                runtimeMinutes = 118,
                                genres = listOf("剧情", "科幻"),
                                resolution = "4K",
                                isFavorite = true,
                                overview = "一封来自远方的信，让年轻人重新踏上旅程，在相遇与告别中寻找答案。",
                            ),
                            onPlay = {},
                            onDetail = {},
                            firstFocus = remember { FocusRequester() },
                            pageCount = 3,
                            pageIndex = page.intValue,
                            onPageChange = { page.intValue = it },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
        val play = composeRule.onNodeWithText("立即播放").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val detail = composeRule.onNodeWithText("详情").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val favorite = composeRule.onNodeWithContentDescription("取消收藏")
            .assertIsDisplayed().assertIsSelected().fetchSemanticsNode().boundsInRoot
        val indicator = composeRule.onNodeWithContentDescription("推荐第 1 页，共 3 页")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val textLayouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("立即播放", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(textLayouts) }
        assertTrue("Playback CTA should fit its icon and four characters", play.width in 130f..190f)
        assertEquals("Buttons keep the same layout height during focus animation", detail.height, play.height, 1f)
        assertTrue("Focused playback action should retain a gap to details", play.right < detail.left)
        assertTrue(textLayouts.isNotEmpty())
        assertFalse("Hero playback text should remain complete", textLayouts.any { it.hasVisualOverflow })
        println("ACTION_BOUNDS hero-play=${play.width}x${play.height}; hero-detail=${detail.width}x${detail.height}")

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(32L, TimeUnit.MILLISECONDS)
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertEquals(960, view.width)
            assertEquals(540, view.height)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.invalidate()
            view.draw(Canvas(bitmap))
            // Sample the empty padding above the dots, where a pill would be visible.
            assertEquals(
                "The idle indicator leaves the backdrop untouched",
                NovumPalette.Ink.toArgb(),
                bitmap.getPixel(indicator.center.x.toInt(), (indicator.top + 5f).toInt()),
            )
            assertEquals(
                "The saved favorite keeps its selected surface while Play is focused",
                NovumPalette.RowSelected.compositeOver(NovumPalette.Ink).toArgb(),
                bitmap.getPixel(favorite.center.x.toInt(), (favorite.top + 5f).toInt()),
            )
            // Semantics bounds measure layout. The focus ring and scale are drawn outside it.
            val centerY = play.center.y.toInt()
            val edge = (1..15).map { android.graphics.Color.red(bitmap.getPixel(play.left.toInt() - it, centerY)) }
            val expansion = kotlin.math.floor(play.width * (NovumFocusTokens.ButtonScale - 1f) / 2f).toInt()
            assertTrue("Focused primary should expand with a separated thin ring $edge",
                edge.take(expansion).all { it > 190 } &&
                    edge.drop(expansion + 1).count { it >= 100 } in 1..2 &&
                    edge.drop(expansion).any { it < 80 })
            val output = RepoPaths.root.resolve("build/reports/ui-preview/hero-play-actions.png")
            val directory = requireNotNull(output.parentFile)
            assertTrue(directory.isDirectory || directory.mkdirs())
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertTrue(output.length() > 0L)
            println("UI_PREVIEW ${output.absolutePath}")
        }
        for (action in listOf(composeRule.onNodeWithText("立即播放"), composeRule.onNodeWithText("详情"),
            composeRule.onNodeWithContentDescription("取消收藏"))) {
            action.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.mainClock.advanceTimeBy(80L)
        }
        fun assertFocusedDot(index: Int, filename: String) {
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(400L)
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("推荐第 $index 页，共 3 页").assertIsFocused()
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            val x = indicator.center.x.toInt()
            val y = indicator.center.y.toInt()
            for (dy in listOf(-20, -15, 15, 19)) {
                assertEquals("Focus must not add an outline or tint behind the dots",
                    NovumPalette.Ink.toArgb(), bitmap.getPixel(x, y + dy))
            }
            RepoPaths.root.resolve("build/reports/ui-preview/$filename.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            for (dot in 1..3) {
                val center = x + (dot - 2) * 15
                val peak = (4..7).maxOf { dy -> android.graphics.Color.red(bitmap.getPixel(center, y - dy)) }
                assertEquals("Only dot $index has a focus ring (dot $dot, peak $peak)", dot == index, peak > 150)
            }
        }
        assertFocusedDot(1, "hero-indicator-focused")
        composeRule.onNodeWithContentDescription("推荐第 1 页，共 3 页").performKeyInput { pressKey(Key.DirectionRight) }
        assertFocusedDot(2, "hero-indicator-next")
    }
}
