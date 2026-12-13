package com.novum.tv.ui.screen.home

import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.runBlocking
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import com.novum.tv.testing.RepoPaths
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.NovumNavigationRailWidth
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONArray
import org.json.JSONObject

/** The real home scroller and the same shared navigation overlay used by the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHostedNavigationTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun initialHeroFocusAndContentScrollingKeepTheCollapsedRailVisible() = verifyHomeNavigation("首页推荐作品")

    @Test
    fun aTwoLineHeroTitleKeepsTheRailVisibleBeforeAndAfterBrowsing() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称")

    @Test
    fun aTwoLineTitleAtLargerInterfaceSizeKeepsTheRailVisible() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称", uiScale = 1.2f)

    @Test
    fun theMaximumAllowedInterfaceSizeWaitsForRightBeforeEnteringTheHero() =
        verifyHomeNavigation(
            "一部具有很长标题的推荐作品与一段足够换行的电影名称",
            uiScale = 1.6f,
            initialTabFocus = true,
        )

    @Test
    fun playLeftOpensTheModalDrawerWithoutChangingTheDisplayedHero() {
        val feed = fixture("当前推荐").let { home ->
            home.copy(hero = home.hero + HomeEntry("next-hero", "下一部推荐", type = "Movie"))
        }
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture {
                    HomeContent(
                        feed = feed,
                        onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                        isPageVisible = false,
                    )
                }
            }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        savePreview("home-modal-collapsed.png")
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionLeft) }

        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("当前推荐").assertIsDisplayed()
        composeRule.onNodeWithText("下一部推荐").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("推荐第 1 页，共 2 页").assertIsDisplayed()
        savePreview("home-modal-expanded.png")

        composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.onNodeWithText("当前推荐").assertIsDisplayed()
    }

    @Test
    fun scrollingTheHeroDoesNotRecomposeTheWholeHomeOnEveryFrame() {
        val listState = LazyListState()
        var homeCompositions = 0
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture {
                    HomeContent(
                        feed = fixture("首页推荐作品"),
                        onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                        listState = listState, isPageVisible = false,
                        onHeroAvailabilityChanged = { homeCompositions++ },
                    )
                }
            }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        val before = composeRule.runOnIdle { homeCompositions }
        // Sample successive scroll frames with the real modal host mounted.
        repeat(12) { frame ->
            composeRule.runOnIdle { runBlocking { listState.scrollToItem(0, (frame + 1) * 8) } }
            composeRule.waitForIdle()
        }
        composeRule.runOnIdle {
            assertTrue("Content scrolling must not recompose the entire Home every frame",
                homeCompositions - before <= 2)
            assertTrue(listState.firstVisibleItemScrollOffset > 0)
        }
    }

    private fun verifyHomeNavigation(title: String, uiScale: Float = 1f, initialTabFocus: Boolean = false) {
        val listState = LazyListState()
        composeRule.setContent {
            val density = LocalDensity.current
            NovumTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density * uiScale, density.fontScale),
                ) {
                    HomeNavigationFixture(initialDrawerFocus = initialTabFocus) {
                        HomeContent(
                            feed = fixture(title),
                            onOpenDetail = {},
                            onPlay = {},
                            onOpenLibrary = { _, _ -> },
                            listState = listState,
                            isPageVisible = false,
                        )
                    }
                }
            }
        }

        if (title.length > 20) {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(title, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("The regression fixture must exercise a two-line heading", 2, layouts.single().lineCount)
        }
        if (initialTabFocus) {
            composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        } else {
            composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("首页").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("Initial hero focus must not scroll the home page", 0, listState.firstVisibleItemIndex)
            assertEquals("Initial hero focus must not scroll the page", 0, listState.firstVisibleItemScrollOffset)
        }
        assertEquals(0.dp, composeRule.onNodeWithTag("modal-navigation-rail").getUnclippedBoundsInRoot().top)

        if (initialTabFocus) {
            composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
            composeRule.runOnIdle {
                assertTrue(
                    "The enlarged Hero must scroll only after the user enters its action area",
                    listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
                )
            }
            assertTrue(
                "The persistent rail must remain fixed when the enlarged Hero scrolls",
                composeRule.onNodeWithTag("modal-navigation-rail").getUnclippedBoundsInRoot().top == 0.dp,
            )
        }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(
                "Browsing down to a content row should scroll the page",
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
            )
        }
        composeRule.onNodeWithContentDescription("继续观看作品").assertIsFocused()
        assertEquals(0.dp, composeRule.onNodeWithTag("modal-navigation-rail").getUnclippedBoundsInRoot().top)

        val beforeDrawer = composeRule.runOnIdle {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
        // LEFT at the page boundary opens the official overlay without moving content.
        composeRule.onNodeWithContentDescription("继续观看作品")
            .performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(beforeDrawer, listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
        }
        assertEquals(0.dp, composeRule.onNodeWithTag("modal-navigation-rail").getUnclippedBoundsInRoot().top)

        // RIGHT restores the card the user was browsing, at its original scroll position.
        composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("继续观看作品").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithTag("modal-navigation-rail").assertWidthIsEqualTo(NovumNavigationRailWidth)
        composeRule.runOnIdle {
            assertEquals(beforeDrawer, listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
        }
    }

    private fun savePreview(name: String) {
        val destination = RepoPaths.root.resolve("feature/home/build/reports/ui-preview/$name")
        destination.parentFile!!.mkdirs()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        destination.outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val scaleX = bitmap.width / root.width
        val scaleY = bitmap.height / root.height
        val hotspots = JSONArray()
        composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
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
        destination.resolveSibling(destination.nameWithoutExtension + ".hotspots.json").writeText(
            JSONObject().put("width", bitmap.width).put("height", bitmap.height).put("hotspots", hotspots).toString())
    }

    private fun fixture(title: String) = HomeFeed(
        hero = listOf(
            HomeEntry(
                id = "hero", title = title, type = "Movie", year = 2026,
                genres = listOf("剧情", "科幻"), runtimeMinutes = 125,
                overview = "完整的作品简介，包含两行内容并保留播放与详情操作的位置。".repeat(6),
            ),
        ),
        resume = HomeRow(
            id = HOME_ROW_RESUME,
            items = listOf(HomeEntry("resume", "继续观看作品", type = "Movie", subtitle = "2026")),
        ),
        nextUp = null,
        latest = listOf(
            HomeLatestRow("library", "电影", listOf(HomeEntry("movie", "媒体库作品", type = "Movie"))),
        ),
    )
}
