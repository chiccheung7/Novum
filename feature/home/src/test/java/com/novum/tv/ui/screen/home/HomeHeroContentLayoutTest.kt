package com.novum.tv.ui.screen.home

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Text
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.NovumBackdropImage
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(DelicateCoilApi::class)
class HomeHeroContentLayoutTest {
    @get:Rule val composeRule = createComposeRule()
    private lateinit var previousLoader: ImageLoader
    private lateinit var fixtureLoader: ImageLoader
    private lateinit var pendingLogoStarted: CompletableDeferred<Unit>
    private lateinit var pendingLogoGate: CompletableDeferred<Unit>
    private val imageRequests = CopyOnWriteArrayList<String>()
    private val posterCancelled = CompletableDeferred<Unit>()

    @Before
    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
    fun installLogoFixture() {
        // Robolectric resets uptime between cases, but the navigation gate can outlive it.
        NovumFastNav.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        previousLoader = SingletonImageLoader.get(context)
        pendingLogoStarted = CompletableDeferred()
        pendingLogoGate = CompletableDeferred()
        fixtureLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    imageRequests += chain.request.data.toString()
                    if (chain.request.data == "fixture://0/10") {
                        try {
                            awaitCancellation()
                        } finally {
                            posterCancelled.complete(Unit)
                        }
                    }
                    if (chain.request.data == "fixture://pending-logo") {
                        pendingLogoStarted.complete(Unit)
                        pendingLogoGate.await()
                    }
                    if (chain.request.data == "fixture://failed-logo") {
                        return ErrorResult(null, chain.request, IllegalStateException("fixture logo failed"))
                    }
                    return SuccessResult(
                        image = ColorImage(if (chain.request.data == "fixture://pending-logo") Color.BLUE else Color.WHITE,
                            width = 320, height = 100),
                        request = chain.request,
                        dataSource = DataSource.MEMORY,
                    )
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(fixtureLoader)
    }

    @After
    fun restoreLoader() {
        SingletonImageLoader.setUnsafe(previousLoader)
        fixtureLoader.shutdown()
    }

    @Test
    fun measuredLibraryWaitsForCardsToEnterTheScreenAndUsesTheCurrentArtwork() {
        val visibleHeight = mutableStateOf(0)
        val movie = HomeEntry("movie", "电影", posterUrl = "fixture://old", imageUrl = "fixture://thumb",
            year = 2026, genres = listOf("剧情"), rating = 8.2f)
        val series = HomeEntry("series", "剧集", imageUrl = "fixture://fallback", subtitle = "已完结")
        val row = mutableStateOf(HomeLatestRow("library", "最新入库", listOf(movie, series)))
        composeRule.setContent {
            NovumTheme {
                // Robolectric disables lazy prefetch. Measure the real row before placing it.
                Layout(content = {
                    HomeLatestSection(row.value, {}, {}, { _, _ -> }, firstFocus = null)
                }) { children, constraints ->
                    val child = children.single().measure(constraints.copy(minHeight = 0))
                    layout(child.width, constraints.maxHeight) {
                        val height = visibleHeight.value
                        if (height > 0) child.place(0, (constraints.maxHeight - height).coerceAtLeast(0))
                    }
                }
            }
        }
        composeRule.runOnIdle {
            assertTrue("Unplaced row loaded artwork: $imageRequests", imageRequests.isEmpty())
            visibleHeight.value = 12
            row.value = row.value.copy(items = listOf(movie.copy(posterUrl = "fixture://new"), series))
        }
        composeRule.runOnIdle {
            assertTrue("Only the header entered the screen: $imageRequests", imageRequests.isEmpty())
            visibleHeight.value = Int.MAX_VALUE
        }
        composeRule.onNodeWithText("2026 · 剧情").assertIsDisplayed()
        composeRule.onNodeWithText("8.2").assertIsDisplayed()
        composeRule.onNodeWithText("已完结").assertIsDisplayed()
        composeRule.waitUntil(5_000) { imageRequests.size >= 2 }
        assertEquals(listOf("fixture://fallback", "fixture://new"), imageRequests.sorted())

        composeRule.runOnIdle { visibleHeight.value = 12 }
        composeRule.onNodeWithText("2026 · 剧情").assertIsNotDisplayed()
        composeRule.runOnIdle {
            row.value = row.value.copy(items = listOf(movie.copy(posterUrl = "fixture://updated"), series))
        }
        composeRule.runOnIdle {
            assertEquals(2, imageRequests.size)
            visibleHeight.value = Int.MAX_VALUE
        }
        composeRule.onNodeWithText("2026 · 剧情").assertIsDisplayed()
        composeRule.waitUntil(5_000) { imageRequests.size >= 3 }
        assertEquals(listOf("fixture://fallback", "fixture://new", "fixture://updated"), imageRequests.sorted())
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun onlyTheFocusedLibraryFetchesOffscreenPosters() {
        val rows = listOf("电影", "剧集").mapIndexed { i, name ->
            HomeLatestRow("library-$i", name, List(24) { index ->
                HomeEntry("$i-$index", "$name $index", posterUrl = "fixture://$i/$index")
            })
        }
        composeRule.setContent {
            NovumTheme {
                HomeContent(HomeFeed(emptyList(), null, nextUp = null, latest = rows),
                    onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithContentDescription("电影 0").assertIsFocused()
        val second = composeRule.onNodeWithContentDescription("剧集 0").assertIsDisplayed()
        composeRule.waitUntil(5_000) { "fixture://0/12" in imageRequests && "fixture://1/0" in imageRequests }
        composeRule.waitForIdle()
        assertTrue("Unfocused library requested $imageRequests", (7..12).none { "fixture://1/$it" in imageRequests })
        second.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.waitUntil(5_000) { posterCancelled.isCompleted && "fixture://1/10" in imageRequests }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun returningToAMovedCardSkipsTheObsoletePosterWindow() {
        val cards = List(30) { HomeEntry("id-$it", "电影 $it", posterUrl = "fixture://poster/$it") }
        val row = HomeLatestRow("movies", "电影", cards)
        val reordered = cards.toMutableList().apply { add(20, removeAt(2)) }
        returnToCard(cards[2], listOf(row), listOf(row.copy(items = reordered)))
        assertTrue("Obsolete posters requested $imageRequests", cards.take(8).none {
            it != cards[2] && it.posterUrl in imageRequests
        })
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun returningToAMovedLibrarySkipsTheObsoleteRows() {
        val rows = List(10) { i ->
            HomeLatestRow("lib-$i", "分库 $i", listOf(HomeEntry("id-$i", "海报 $i", posterUrl = "fixture://row/$i")))
        }
        returnToCard(rows.first().items.first(), rows, rows.reversed())
        assertTrue("Obsolete rows requested $imageRequests", "fixture://row/9" !in imageRequests && "fixture://row/8" !in imageRequests)
    }

    private fun returnToCard(target: HomeEntry, before: List<HomeLatestRow>, after: List<HomeLatestRow>) {
        val home = mutableStateOf(true)
        val feed = mutableStateOf(HomeFeed(emptyList(), null, nextUp = null, latest = before))
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            NovumTheme {
                if (home.value) saved.SaveableStateProvider("home") {
                    // Isolate visible artwork from the independent speculative requests.
                    HomeContent(feed.value, onOpenDetail = { home.value = false }, onPlay = {},
                        onOpenLibrary = { _, _ -> }, isPageVisible = false)
                }
            }
        }
        val card = composeRule.onNodeWithContentDescription(target.title)
        card.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        card.assertDoesNotExist()
        composeRule.runOnIdle {
            imageRequests.clear()
            feed.value = feed.value.copy(latest = after)
            home.value = true
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) { target.posterUrl in imageRequests }
        card.assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun continuationLoadsOnlyMissingLogosAndRendersThemOnTheCorrectCard() {
        val calls = mutableListOf<String>()
        val row = HomeRow(HOME_ROW_RESUME, listOf(
            HomeEntry(id = "a", title = "已有标志", logoUrl = "fixture://logo"),
            HomeEntry(id = "b", title = "等待标志", logoUrl = " "),
        ))
        composeRule.setContent {
            NovumTheme {
                HomeSectionRow(row, firstFocus = null,
                    resolveResumeLogo = { calls += it.id; "fixture://pending-logo" }, onEntryClick = {})
            }
        }
        composeRule.waitUntil(5_000) { pendingLogoStarted.isCompleted }
        pendingLogoGate.complete(Unit)
        fun logoPixel(title: String) = composeRule.onNodeWithContentDescription(title)
            .captureToImage().asAndroidBitmap().getPixel(20, 18)
        composeRule.waitUntil(5_000) { logoPixel("等待标志") == Color.BLUE }
        assertEquals(Color.WHITE, logoPixel("已有标志"))
        assertEquals(listOf("b"), calls)
    }

    @Test
    fun oldBackdropStaysOpaqueUntilTheNewFrameIsReadyThenFailureClearsIt() {
        val url = mutableStateOf("fixture://logo")
        val settled = mutableStateOf<String?>(null)
        composeRule.setContent {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                NovumBackdropImage(url.value, onSettled = { settled.value = it })
            }
        }
        fun centerPixel(): Int {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        }
        composeRule.waitUntil(5_000) { settled.value == url.value }
        assertEquals(Color.WHITE, centerPixel())
        composeRule.runOnIdle { url.value = "fixture://pending-logo" }
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) { pendingLogoStarted.isCompleted }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals("Slow requests must not fade the existing art to black", Color.WHITE, centerPixel())
        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) { settled.value == url.value }
        assertEquals(Color.BLUE, centerPixel())
        composeRule.runOnIdle { url.value = "fixture://failed-logo" }
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) { settled.value == url.value }
        assertEquals("Failed art must not show an unrelated title forever", Color.BLACK, centerPixel())
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun focusedRowsReleaseTheHeroBackdropAndUpRestoresIt() = checkRowBackdrops(withResume = true)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun firstLibraryReleasesTheHeroBackdropWithoutAResumeRow() = checkRowBackdrops(withResume = false)

    private fun checkRowBackdrops(withResume: Boolean) {
        val heroUrl = "fixture://hero"
        val feed = HomeFeed(
            hero = listOf(HomeEntry("hero", "推荐", type = "Movie", backdropUrl = heroUrl)),
            resume = if (withResume) HomeRow(HOME_ROW_RESUME, listOf(
                HomeEntry("resume", "续播作品", backdropUrl = "fixture://resume"),
            )) else null,
            nextUp = null,
            latest = listOf(HomeLatestRow("all", "全库追新", listOf(
                HomeEntry("latest", "新片", backdropUrl = "fixture://latest"),
            ))),
        )
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture {
                    HomeContent(feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
                }
            }
        }
        // Each row has just one card. This point stays clear of the title, buttons and header.
        fun brightness(): Int {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            return Color.red(bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 3))
        }
        val play = composeRule.onNodeWithText("立即播放")
        val resume = composeRule.onNodeWithContentDescription("续播作品")
        val latest = composeRule.onNodeWithContentDescription("新片")
        val viewAll = composeRule.onNodeWithText("查看全部")
        play.assertIsFocused()
        composeRule.waitUntil(5_000) { brightness() > 160 }
        val full = brightness()
        val initialRequests = imageRequests.toList()
        assertEquals(setOf(heroUrl), initialRequests.toSet())
        play.performKeyInput { pressKey(Key.DirectionDown) }
        val dimmed = if (withResume) {
            resume.assertIsFocused()
            brightness().also { resume.performKeyInput { pressKey(Key.DirectionDown) } }
        } else null
        latest.assertIsFocused()
        assertEquals("全库追新卡片获焦后应只显示底色", 0, brightness())
        latest.performKeyInput { pressKey(Key.DirectionUp) }
        viewAll.assertIsFocused()
        assertEquals("查看全部仍属于全库追新", 0, brightness())
        if (dimmed != null) {
            assertTrue("续播背景应该变暗，实际亮度 $dimmed / $full", dimmed in 1..(full * 2 / 3))
            viewAll.performKeyInput { pressKey(Key.DirectionUp) }
            resume.assertIsFocused()
            assertTrue("返回续播时恢复暗背景", brightness() in 1..(full * 2 / 3))
            resume.performKeyInput { pressKey(Key.DirectionUp) }
            play.assertIsFocused()
            assertEquals("回到推荐时应恢复原图", full, brightness())
        }
        assertEquals("下移不请求卡片大图，回到顶部复用已显示的推荐图", initialRequests, imageRequests.toList())
    }

    @Test
    fun titlePrecedesMetadataAndKeepsBothActionsFullHeight() = checkContent(logo = false, fontScale = 1f)

    @Test
    fun loadedLogoPrecedesMetadataAndKeepsBothActionsFullHeight() = checkContent(logo = true, fontScale = 1f)

    @Test
    fun configuredLogoSuppressesTextTitleWhileImageIsStillLoading() {
        composeRule.setContent {
            NovumTheme {
                HeroSection(
                    entry = HomeEntry(
                        id = "movie",
                        title = "测试作品",
                        type = "Movie",
                        logoUrl = "fixture://pending-logo",
                    ),
                    onPlay = {},
                    onDetail = {},
                    firstFocus = null,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { pendingLogoStarted.isCompleted }
        composeRule.onAllNodesWithText("测试作品").assertCountEquals(0)
        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
    }

    @Test
    fun failedConfiguredLogoFallsBackToTheTextTitle() {
        composeRule.setContent {
            NovumTheme {
                HeroSection(
                    entry = HomeEntry(
                        id = "movie",
                        title = "测试作品",
                        type = "Movie",
                        logoUrl = "fixture://failed-logo",
                    ),
                    onPlay = {},
                    onDetail = {},
                    firstFocus = null,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("测试作品").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("测试作品").assertIsDisplayed()
    }

    @Test
    fun largeTextCanGrowAndScrollWithoutCrushingTheActions() = checkContent(logo = true, fontScale = 2f)

    @Test
    fun largeTextKeepsTheDetailActionFocusableAndClickable() =
        checkContent(logo = false, fontScale = 2f, checkDetailFocus = true)

    private fun checkContent(logo: Boolean, fontScale: Float, checkDetailFocus: Boolean = false) {
        val overview = "一段具有足够长度的剧情简介，保证元信息齐全时仍然保留完整的操作按钮。".repeat(20)
        composeRule.setContent {
            val density = LocalDensity.current
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                NovumTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        HeroSection(
                            entry = HomeEntry(
                                id = "movie",
                                title = "测试作品",
                                type = "Movie",
                                year = 2026,
                                runtimeMinutes = 125,
                                rating = 8.5f,
                                genres = listOf("剧情", "科幻"),
                                videoFormats = listOf("HDR10", "Dolby Vision"),
                                overview = overview,
                                logoUrl = if (logo) "fixture://logo" else null,
                            ),
                            onPlay = {},
                            onDetail = {},
                            firstFocus = null,
                        )
                        Text("下一内容区")
                    }
                }
            }
        }
        if (logo) {
            // A configured logo suppresses the text title from the first composition.
            // Assert the image's geometry rather than accidentally testing fallback text.
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText("测试作品").fetchSemanticsNodes().isEmpty()
            }
        }
        val heading = if (logo) {
            composeRule.onNodeWithContentDescription("测试作品")
        } else {
            composeRule.onNodeWithText("测试作品")
        }
        val headingBounds = heading.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val metadataBounds = composeRule.onNodeWithText("2026", substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val initialSynopsis = composeRule.onNodeWithText(overview).fetchSemanticsNode().boundsInRoot
        assertTrue("标题或 Logo 应排列在数据栏上方", headingBounds.bottom <= metadataBounds.top)
        assertTrue("数据栏应排列在简介上方", metadataBounds.bottom <= initialSynopsis.top)
        val play = composeRule.onNodeWithText("立即播放")
        play.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        composeRule.onNodeWithText("详情").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        val action = play.fetchSemanticsNode().boundsInRoot
        val synopsis = composeRule.onNodeWithText(overview).fetchSemanticsNode().boundsInRoot
        val next = composeRule.onNodeWithText("下一内容区").fetchSemanticsNode().boundsInRoot
        assertTrue("操作区应排列在简介下方", action.top >= synopsis.bottom)
        assertTrue("后续内容不能覆盖操作区", next.top >= action.bottom)
        composeRule.onAllNodesWithText("换一批").assertCountEquals(0)
        if (checkDetailFocus) {
            val detail = composeRule.onNodeWithText("详情")
            detail.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(40.dp)
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
                .performSemanticsAction(SemanticsActions.OnClick).assertIsFocused()
            val detailBounds = detail.fetchSemanticsNode().boundsInRoot
            val followingBounds = composeRule.onNodeWithText("下一内容区").fetchSemanticsNode().boundsInRoot
            assertTrue("大字体详情动作不能被后续内容覆盖", followingBounds.top >= detailBounds.bottom)
        }
    }
}
