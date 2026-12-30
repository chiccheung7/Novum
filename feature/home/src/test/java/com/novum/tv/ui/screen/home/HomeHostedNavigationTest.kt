package com.novum.tv.ui.screen.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.runBlocking
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
    fun initialFocusCanMoveBetweenHeaderHeroAndContent() = verifyHomeNavigation("首页推荐作品")

    @Test
    fun firstDownRevealsBothResumeCaptionsBeforeHorizontalNavigation() {
        val listState = LazyListState()
        val entries = List(4) { index ->
            HomeEntry("episode-$index", "续播 $index", seriesId = "series-$index",
                subtitle = "S01E0${index + 1} · 分集标题", progress = .5f, remainingMinutes = 20)
        }
        val feed = fixture("首页推荐作品").copy(resume = HomeRow(HOME_ROW_RESUME, entries))
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture {
                    HomeContent(feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, listState = listState)
                }
            }
        }
        val play = composeRule.onNodeWithText("立即播放")
        play.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        val first = composeRule.onNodeWithContentDescription(entries.first().title)
        first.assertIsFocused().assertIsDisplayed()
        val viewport = composeRule.onRoot().getUnclippedBoundsInRoot()
        for (text in listOf(entries.first().title, requireNotNull(entries.first().subtitle))) {
            val caption = composeRule.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Caption $text at $caption must fit inside $viewport after one Down",
                caption.top >= viewport.top && caption.bottom <= viewport.bottom)
        }
        fun rowOffset() = listState.layoutInfo.visibleItemsInfo.single { it.key == HOME_ROW_RESUME }.offset
        val afterDown = composeRule.runOnIdle {
            assertEquals("A clipped library header should not bring its poster row into the viewport",
                HOME_ROW_RESUME, listState.layoutInfo.visibleItemsInfo.last().key)
            rowOffset()
        }
        first.performKeyInput { pressKey(Key.DirectionRight) }
        val second = composeRule.onNodeWithContentDescription(entries[1].title)
        second.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals("Right must keep the row at its settled height", afterDown, rowOffset()) }
        second.performKeyInput { pressKey(Key.DirectionUp) }
        play.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun movingUpFromEarlyResumeRevealsTheWholeLateHero() {
        val full = fixture("迟到的推荐")
        val feed = mutableStateOf(full.copy(hero = emptyList(), latest = emptyList()))
        val listState = LazyListState()
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture {
                    HomeContent(
                        feed = feed.value, onOpenDetail = {}, onPlay = {},
                        onOpenLibrary = { _, _ -> }, listState = listState,
                    )
                }
            }
        }
        val resume = composeRule.onNodeWithContentDescription("继续观看作品")
        resume.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { feed.value = full }
        resume.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }
        composeRule.onNodeWithText("迟到的推荐").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("首页").assertIsDisplayed()
    }

    @Test
    fun resumeWindowKeepsTheFocusedCardThroughRefreshAndReversal() {
        val entries = List(24) { HomeEntry("entry-$it", "续播 $it", seriesId = "series-$it") }
        val feed = mutableStateOf(HomeFeed(hero = emptyList(),
            resume = HomeRow(HOME_ROW_RESUME, entries), nextUp = null, latest = emptyList()))
        var opened: String? = null
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                    onOpenSeriesResume = { opened = it })
            }
        }
        fun card(index: Int) = composeRule.onNodeWithContentDescription("续播 $index")
        card(0).assertIsFocused()
        repeat(8) { index ->
            card(index).performKeyInput { pressKey(Key.DirectionRight) }
            card(index + 1).assertIsFocused().assertIsDisplayed()
        }
        composeRule.runOnIdle {
            feed.value = feed.value.copy(resume = HomeRow(HOME_ROW_RESUME,
                entries.map { it.copy(progress = 0.4f, remainingMinutes = 40) }))
        }
        card(8).assertIsFocused()
        repeat(8) { step ->
            card(8 - step).performKeyInput { pressKey(Key.DirectionLeft) }
            card(7 - step).assertIsFocused().assertIsDisplayed()
        }
        card(0).performKeyInput { pressKey(Key.DirectionLeft) }
        card(0).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("series-0", opened) }
    }

    @Test
    fun twoLineTitleLeavesTheHeaderAccessible() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称")

    @Test
    fun twoLineTitleAtLargerInterfaceSizeKeepsTheHeaderAccessible() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称", uiScale = 1.2f)

    @Test
    fun maximumInterfaceSizeWaitsForDownBeforeEnteringTheHero() =
        verifyHomeNavigation(
            "一部具有很长标题的推荐作品与一段足够换行的电影名称",
            uiScale = 1.6f,
            initialTabFocus = true,
        )

    @Test
    @OptIn(DelicateCoilApi::class)
    fun cinematicHomeRestoresFourResumeCardsAndUpReachesTheHeader() {
        val listState = LazyListState()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = SingletonImageLoader.get(context)
        val titles = listOf("末班列车", "风的边界", "山林之声", "远星计划")
        val art = (0..4).associate { index ->
            "fixture://art$index" to requireNotNull(javaClass.getResourceAsStream("/art/art$index.jpg")).use {
                BitmapFactory.decodeStream(it).asImage()
            }
        }
        val logos = titles.mapIndexed { index, title ->
            val image = Bitmap.createBitmap(320, 100, Bitmap.Config.ARGB_8888)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = 68f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textSkewX = -.12f
            }
            android.graphics.Canvas(image).drawText(title, 6f, 74f, paint)
            "fixture://clearlogo$index" to image.asImage()
        }.toMap()
        val loaded = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val loader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val key = chain.request.data.toString()
                    val image = logos[key] ?: art.getValue(key)
                    loaded.add(key)
                    return SuccessResult(image, chain.request, DataSource.MEMORY)
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            val resume = titles.mapIndexed { i, title ->
                HomeEntry("movie$i", title, type = "Movie", imageUrl = "fixture://art${i + 1}",
                    logoUrl = "fixture://clearlogo$i", progress = listOf(0.33f, 0.74f, 0.15f, 0.35f)[i], remainingMinutes = listOf(70, 34, 76, 92)[i])
            }
            val feed = fixture("雾海来信").let { home ->
                home.copy(hero = listOf(home.hero.first().copy(
                    backdropUrl = "fixture://art0", genres = listOf("剧情", "悬疑"), resolution = "4K",
                    videoFormats = listOf("HDR"), runtimeMinutes = 117,
                    overview = "停航七年后，灯塔又亮了。回岛的邮差带着最后一封信，去寻找一个早已消失的村庄。",
                ), HomeEntry("next-hero", "风的边界", type = "Movie", year = 2026,
                    backdropUrl = "fixture://art2", genres = listOf("剧情", "冒险"), runtimeMinutes = 112,
                    resolution = "4K", videoFormats = listOf("HDR"),
                    overview = "冬天来临前，两名向导再次翻越雪山，寻找多年前在山口失踪的同伴。")),
                    resume = HomeRow(HOME_ROW_RESUME, resume))
            }
            var favoriteId: String? = null
            composeRule.setContent {
                NovumTheme {
                    HomeNavigationFixture {
                        HomeContent(feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                            heroRotateIdleMs = 600_000L, listState = listState,
                            onFavorite = { entry, _ -> favoriteId = entry.id })
                    }
                }
            }
            val play = composeRule.onNodeWithText("立即播放")
            play.assertIsFocused()
            composeRule.waitUntil(5_000) { loaded.containsAll(listOf(
                "fixture://art0", "fixture://art1", "fixture://art2",
                "fixture://clearlogo0", "fixture://clearlogo1",
            )) }
            composeRule.mainClock.advanceTimeBy(800L)
            titles.forEach { composeRule.onNodeWithContentDescription(it).assertIsDisplayed() }
            val last = composeRule.onNodeWithText("剩余 70 分钟", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val image = composeRule.onNodeWithContentDescription(titles.first()).getUnclippedBoundsInRoot()
            assertTrue("Time must sit inside the image above the progress bar", last.left >= image.left &&
                last.top >= image.top && last.right <= image.right && last.bottom <= image.bottom - 9.dp)
            assertEquals("Resume cards restore the v0.3.0 size", 199f,
                (image.right - image.left).value, .5f)
            val fourth = composeRule.onNodeWithContentDescription(titles.last()).getUnclippedBoundsInRoot()
            assertEquals("All four cards share one row", image.top.value, fourth.top.value, .5f)
            assertEquals("The fourth card ends at the safe area", 902f, fourth.right.value, .5f)
            savePreview("home-feature.png")
            play.performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsDisplayed()
            composeRule.onNodeWithContentDescription("推荐第 1 页，共 2 页").assertIsDisplayed()
            savePreview("home-navigation.png")
            composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
            play.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithText("详情").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithContentDescription("加入收藏").assertIsFocused()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.runOnIdle { assertEquals("hero", favoriteId) }
            composeRule.onNodeWithContentDescription("加入收藏").performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithContentDescription("推荐第 1 页，共 2 页").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithText("冬天来临前", substring = true).assertIsDisplayed()
            composeRule.mainClock.advanceTimeBy(800L)
            savePreview("home-indicator.png")
            composeRule.onNodeWithContentDescription("推荐第 2 页，共 2 页").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionCenter) }
            play.assertIsFocused()
            composeRule.runOnIdle { runBlocking { listState.scrollToItem(0, 100) } }
            composeRule.waitForIdle()
            savePreview("home-scroll-transition.png")
            composeRule.onNodeWithContentDescription(titles.first())
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
            val focusedCard = composeRule.onNodeWithContentDescription(titles.first())
                .assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Focused resume card and caption must be fully inside the viewport", focusedCard.top >= 0.dp && focusedCard.bottom <= 540.dp)
            composeRule.onNodeWithText(titles.first()).assertIsDisplayed()
            savePreview("home-resume-focused.png")
            composeRule.runOnIdle { runBlocking { listState.scrollToItem(0) } }
            play.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
            savePreview("home-returned-to-feature.png")
        } finally {
            SingletonImageLoader.setUnsafe(original)
            loader.shutdown()
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun enlargedCaptionsAndFocusFitBelowALongLibraryTitle() {
        val libraryName = "收藏与推荐".repeat(30)
        val title = "电影长标题".repeat(12)
        val feed = fixture("推荐").copy(hero = emptyList(), resume = null,
            latest = List(4) { index ->
                HomeLatestRow("library-$index", if (index == 1) libraryName else "分类 $index", listOf(
                    HomeEntry("movie-$index", if (index == 1) title else "作品 $index", year = 2020 + index),
                ))
            })
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                NovumTheme {
                    HomeNavigationFixture {
                        HomeContent(feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("作品 0").assertIsFocused()
        composeRule.onNodeWithContentDescription(title).performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithText(libraryName).assertIsDisplayed()
        val metadata = composeRule.onNodeWithText("2021").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("The scaled caption must remain fully visible", metadata.bottom <= 720.dp)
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
        // Sample successive scroll frames with the shared header mounted.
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
                    HomeNavigationFixture(initialTabFocus = initialTabFocus) {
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
        if (initialTabFocus) {
            composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("继续观看作品").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("继续观看作品").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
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
