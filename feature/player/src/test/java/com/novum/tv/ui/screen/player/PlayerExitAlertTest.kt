package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.asImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(DelicateCoilApi::class)
class PlayerExitAlertTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var previousLoader: ImageLoader
    private lateinit var fixtureLoader: ImageLoader
    private val imageRequests = CopyOnWriteArrayList<String>()

    @Before
    fun installImageFixtures() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        previousLoader = SingletonImageLoader.get(context)
        fixtureLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val url = chain.request.data.toString()
                    imageRequests += url
                    return if (url.startsWith("fixture://failed-")) {
                        ErrorResult(null, chain.request, IllegalStateException("fixture image failed"))
                    } else {
                        SuccessResult(
                            image = if (url == "fixture://poster") {
                                BitmapFactory.decodeFile(
                                    RepoPaths.root.resolve("feature/home/src/test/resources/art/art0.jpg").absolutePath,
                                ).asImage()
                            } else ColorImage(android.graphics.Color.WHITE, width = 196, height = 110),
                            request = chain.request,
                            dataSource = DataSource.MEMORY,
                        )
                    }
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(fixtureLoader)
    }

    @After
    fun restoreImageLoader() {
        SingletonImageLoader.setUnsafe(previousLoader)
        fixtureLoader.shutdown()
    }

    @Test fun bottomOverlayStartsOnCancelAndLeftSelectsExit() {
        var exits = 0
        compose.setContent {
            NovumTheme { PlayerExitAlert(null, null, onExit = { exits++ }, onCancel = {}, title = "深海纪事", episodeTitle = "S02E03 · 回声") }
        }
        compose.mainClock.advanceTimeBy(500)
        val alert = compose.onNodeWithTag("player-exit-alert").fetchSemanticsNode().boundsInRoot
        val panel = compose.onNodeWithTag("player-exit-panel").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("退出播放？").fetchSemanticsNode().boundsInRoot
        val message = compose.onNodeWithText("当前进度已保存，下次可以从这里继续看").fetchSemanticsNode().boundsInRoot
        val exit = compose.onNodeWithText("退出")
        val cancel = compose.onNodeWithText("取消")
        val exitBounds = exit.fetchSemanticsNode().boundsInRoot
        val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        assertEquals(960f, alert.width, 1f)
        assertEquals(540f, alert.height, 1f)
        assertEquals("The overlay spans the screen width", 960f, panel.width, 1f)
        assertEquals("The overlay is attached to the screen bottom", alert.bottom, panel.bottom, 1f)
        assertTrue("The panel occupies the lower portion of the screen", panel.top > alert.top + 240f)
        assertTrue(title.top >= panel.top && message.bottom <= panel.bottom)
        assertTrue("Exit is the left-hand action", exitBounds.left < cancelBounds.left)
        assertTrue("Actions remain separated", cancelBounds.left - exitBounds.right >= 16f)
        assertTrue("Action controls stay inside the overlay", exitBounds.left >= panel.left && cancelBounds.right <= panel.right)
        assertTrue(exitBounds.width > 170f)
        assertEquals(52f, exitBounds.height, 1f)
        cancel.assertIsFocused()
        val initialPreview = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/player-current-exit-cancel.png")
        initialPreview.parentFile!!.mkdirs()
        initialPreview.outputStream().use {
            compose.onNodeWithTag("player-exit-alert").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        saveHotspots(initialPreview)
        cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        exit.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        exit.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, exits) }
        val preview = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/player-exit-alert.png")
        preview.parentFile!!.mkdirs()
        preview.outputStream().use {
            compose.onNodeWithTag("player-exit-alert").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        saveHotspots(preview)
    }

    private fun saveHotspots(preview: java.io.File) {
        val bitmap = compose.onNodeWithTag("player-exit-alert").captureToImage().asAndroidBitmap()
        val root = compose.onNodeWithTag("player-exit-alert").fetchSemanticsNode().boundsInRoot
        val scaleX = bitmap.width / root.width
        val scaleY = bitmap.height / root.height
        val hotspots = JSONArray()
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
            val label = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
            val bounds = node.boundsInRoot
            val left = bounds.left.coerceAtLeast(root.left)
            val top = bounds.top.coerceAtLeast(root.top)
            val right = bounds.right.coerceAtMost(root.right)
            val bottom = bounds.bottom.coerceAtMost(root.bottom)
            if (label.isNotBlank() && right > left && bottom > top) hotspots.put(JSONObject()
                .put("label", label).put("x", (left - root.left) * scaleX)
                .put("y", (top - root.top) * scaleY).put("width", (right - left) * scaleX)
                .put("height", (bottom - top) * scaleY))
        }
        preview.resolveSibling(preview.nameWithoutExtension + ".hotspots.json").writeText(
            JSONObject().put("width", bitmap.width).put("height", bitmap.height).put("hotspots", hotspots).toString())
    }

    @Test fun backDismissesTheAlertWithoutExitingPlayback() {
        var exits = 0
        compose.setContent {
            val visible = remember { mutableStateOf(true) }
            NovumTheme {
                if (visible.value) PlayerExitAlert(null, null, onExit = { exits++ }, onCancel = { visible.value = false })
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("取消").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("退出").assertIsFocused().performKeyInput { pressKey(Key.Back) }
        compose.onNodeWithTag("player-exit-alert").assertDoesNotExist()
        assertEquals(0, exits)
    }

    @Test fun artworkAndEpisodeTitleStayBetweenThePanelEdgesAndTheActions() {
        compose.setContent {
            NovumTheme {
                PlayerExitAlert("fixture://poster", "fixture://logo", {}, {},
                    title = "深海纪事", episodeTitle = "S02E03 · 回声")
            }
        }
        compose.waitUntil(5_000) { "fixture://poster" in imageRequests }
        val poster = compose.onNodeWithTag("player-exit-artwork").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("深海纪事 · S02E03").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val exit = compose.onNodeWithText("退出").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("海报、片名和操作应有独立空间", poster.right < title.left && title.right < exit.left)
        compose.mainClock.advanceTimeBy(500L)
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/player-exit-with-title.png")
        output.parentFile!!.mkdirs()
        output.outputStream().use {
            compose.onNodeWithTag("player-exit-alert").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        saveHotspots(output)
        compose.onNodeWithText("取消").assertIsFocused()
    }

    @Test fun movieRemainsIdentifiableWithoutArtworkAndBlankMetadataLeavesNoEmptyLine() {
        val title = mutableStateOf("  飞向远方  ")
        compose.setContent {
            NovumTheme { PlayerExitAlert(null, null, {}, {}, title = title.value) }
        }
        compose.onNodeWithText("飞向远方").assertIsDisplayed()
        compose.onNodeWithTag("player-exit-artwork").assertDoesNotExist()
        compose.runOnIdle { title.value = "   " }
        compose.onNodeWithTag("player-exit-media-title").assertDoesNotExist()
        compose.onNodeWithText("退出播放？").assertIsDisplayed()
        compose.onNodeWithText("取消").assertIsFocused()
    }

    @Test fun seriesMetadataCanArriveAfterTheEpisodeWithoutRepeatingItsNameOrNumber() {
        assertEquals("S01E101 · 回声", exitMediaTitle("回声", "S01E101 · 回声"))
        assertEquals("S01E101 · 回声", exitMediaTitle("第101集 回声", "S01E101 · 回声"))
        assertEquals("S01E101 · 回声", exitMediaTitle("", "S01E101 · 回声"))
        assertEquals("深海纪事 · S01E101", exitMediaTitle("深海纪事 · S01E101", "S01E101 · 回声"))
        assertEquals("深海纪事 · S01E101", exitMediaTitle("深海纪事", "S01E101 · 回声"))
        assertEquals("深海纪事", exitMediaTitle("深海纪事", "  "))
    }

    @Test fun blankArtworkUsesTheTrimmedLogoUrl() {
        compose.setContent {
            NovumTheme { PlayerExitAlert(" \t ", "  fixture://logo  ", {}, {}) }
        }

        compose.waitUntil(timeoutMillis = 5_000) { "fixture://logo" in imageRequests }
        compose.onNodeWithTag("player-exit-logo").assertIsDisplayed()
        compose.onNodeWithTag("player-exit-artwork").assertDoesNotExist()
        compose.onNodeWithText("取消").assertIsFocused()
    }

    @Test fun failedArtworkFallsBackToTheLogo() {
        compose.setContent {
            NovumTheme { PlayerExitAlert("fixture://failed-artwork", "fixture://logo", {}, {}) }
        }

        compose.waitUntil(timeoutMillis = 5_000) { "fixture://logo" in imageRequests }
        assertTrue("The artwork is tried before the logo", imageRequests.indexOf("fixture://failed-artwork") <
            imageRequests.indexOf("fixture://logo"))
        compose.onNodeWithTag("player-exit-logo").assertIsDisplayed()
        compose.onNodeWithTag("player-exit-artwork").assertDoesNotExist()
        compose.onNodeWithText("取消").assertIsFocused()
    }

    @Test fun failedImagesRemoveTheirSpaceAndNewSourcesCanLoad() {
        val urls = mutableStateOf<Pair<String?, String?>>(null to null)
        compose.setContent {
            NovumTheme { PlayerExitAlert(urls.value.first, urls.value.second, {}, {}) }
        }
        val noArtworkPanel = compose.onNodeWithTag("player-exit-panel").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { urls.value = "fixture://failed-artwork" to "fixture://failed-logo" }
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) { "fixture://failed-logo" in imageRequests }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("player-exit-logo").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("player-exit-artwork").assertDoesNotExist()
        val failedArtworkPanel = compose.onNodeWithTag("player-exit-panel").fetchSemanticsNode().boundsInRoot
        assertEquals("Failed images leave no extra image or spacer", noArtworkPanel.height, failedArtworkPanel.height, 1f)

        compose.runOnIdle { urls.value = "fixture://artwork" to "fixture://failed-logo" }
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) { "fixture://artwork" in imageRequests }
        compose.onNodeWithTag("player-exit-artwork").assertIsDisplayed()
        compose.onNodeWithTag("player-exit-logo").assertDoesNotExist()
        compose.onNodeWithText("取消").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w600dp-h338dp-land-mdpi")
    fun maximumUiAndFontSizesKeepTheMessageAndBothActionsReadable() {
        val mediaTitle = "穿过漫长冬夜的列车".repeat(10)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme { PlayerExitAlert("fixture://artwork", null, {}, {}, title = mediaTitle) }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        val alert = compose.onNodeWithTag("player-exit-alert").fetchSemanticsNode().boundsInRoot
        val panel = compose.onNodeWithTag("player-exit-panel").fetchSemanticsNode().boundsInRoot
        assertEquals(alert.bottom, panel.bottom, 1f)
        assertTrue("The compact layout keeps its content above the panel edge", panel.top < panel.bottom)
        compose.onNodeWithTag("player-exit-artwork").assertIsDisplayed()
        val title = compose.onNodeWithText(mediaTitle).assertIsDisplayed()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertTrue("长片名仅在末尾省略，不能挤走退出操作", titleLayouts.single().isLineEllipsized(0))
        listOf("退出播放？", "当前进度已保存，下次可以从这里继续看", "退出", "取消").forEach { label ->
            val node = compose.onNodeWithText(label).assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$label stays inside the alert", bounds.top >= alert.top && bounds.bottom <= alert.bottom &&
                bounds.left >= alert.left && bounds.right <= alert.right)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("$label remains readable", layouts.single().hasVisualOverflow)
        }
        compose.onNodeWithText("取消").assertIsFocused()
    }
}
