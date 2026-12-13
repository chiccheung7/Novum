package com.novum.tv.ui.screen.detail

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.Episode
import com.novum.tv.model.CastMember
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.Season
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class DetailScreenFocusTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var originalImageLoader: ImageLoader
    private lateinit var fixtureImageLoader: ImageLoader
    private lateinit var pendingLogoStarted: CompletableDeferred<Unit>
    private lateinit var pendingLogoGate: CompletableDeferred<Unit>

    @OptIn(DelicateCoilApi::class)
    @Before
    fun installBackdropFixtures() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        originalImageLoader = SingletonImageLoader.get(context)
        pendingLogoStarted = CompletableDeferred()
        pendingLogoGate = CompletableDeferred()
        fixtureImageLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val requestData = chain.request.data.toString()
                    if (requestData == "fixture://pending-series-logo") {
                        pendingLogoStarted.complete(Unit)
                        pendingLogoGate.await()
                    }
                    return if (requestData.startsWith("fixture://")) {
                        SuccessResult(
                            image = ColorImage(android.graphics.Color.DKGRAY, 960, 540),
                            request = chain.request,
                            dataSource = DataSource.MEMORY,
                        )
                    } else chain.proceed()
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(fixtureImageLoader)
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun restoreImageLoader() {
        SingletonImageLoader.setUnsafe(originalImageLoader)
        fixtureImageLoader.shutdown()
    }

    @Test
    fun overflowingOverviewOpensScrollableFullTextAndReturnsToItsEntry() {
        val overview = "这是作品完整的剧情简介。\n".repeat(100)
        mountMovieOverview(overview)
        val play = composeRule.onNodeWithText("立即播放").assertIsFocused()
        val overviewAction = composeRule.onNodeWithContentDescription("展开简介").assertIsDisplayed()
        val playBounds = play.fetchSemanticsNode().boundsInRoot
        val overviewBounds = overviewAction.fetchSemanticsNode().boundsInRoot
        assertTrue("简介图标与播放按钮应在同一操作行", kotlin.math.abs(overviewBounds.center.y - playBounds.center.y) < 2f)
        assertTrue("简介图标应位于播放按钮右侧", overviewBounds.left > playBounds.right)
        overviewAction.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("剧情简介").assertIsDisplayed()
        composeRule.onNodeWithText("关闭").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        overviewAction.assertIsFocused()
    }

    @Test
    fun shortOverviewDoesNotCreateAnActionInTheButtonGroup() {
        mountMovieOverview("简短剧情介绍。")
        composeRule.onNodeWithText("立即播放").assertIsDisplayed()
        composeRule.onNodeWithText("展开简介").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun contentDetailsHeroKeepsTitleMetadataSynopsisAndQuickActionsInOrder() {
        mountMovieOverview("简短剧情介绍。")
        val hero = composeRule.onNodeWithTag("detail-content-hero").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithTag("detail-content-title").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val metadata = composeRule.onNodeWithTag("detail-preview-title").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val overview = composeRule.onNodeWithTag("detail-preview-overview").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val play = composeRule.onNodeWithText("立即播放").assertIsFocused().fetchSemanticsNode().boundsInRoot
        assertTrue("Title precedes metadata", title.bottom <= metadata.top)
        assertTrue("Metadata precedes the short description", metadata.bottom <= overview.top)
        assertTrue("Quick actions follow the short description", overview.bottom <= play.top)
        assertTrue("The left content column keeps the right-side artwork open", title.right < hero.left + hero.width * .7f)
        assertTrue("The complete primary action stays within the hero", play.bottom <= hero.bottom)
        val preview = RepoPaths.root.resolve("feature/detail/build/reports/ui-preview/detail-content-template.png")
        preview.parentFile!!.mkdirs()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        preview.outputStream().use {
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
        preview.resolveSibling(preview.nameWithoutExtension + ".hotspots.json").writeText(
            JSONObject().put("width", bitmap.width).put("height", bitmap.height).put("hotspots", hotspots).toString())
    }

    @Test
    fun seriesLogoSuppressesTheTextTitleWhileLoading() {
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(
                series().copy(logoUrl = "fixture://pending-series-logo"),
            )
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            NovumTheme {
                DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { pendingLogoStarted.isCompleted }
        composeRule.onNodeWithText("测试剧集").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("测试剧集").assertExists()

        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("测试剧集").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("测试剧集").assertIsDisplayed()
    }

    @Test
    fun resumeRefreshesMovieWithoutRecompositionRequestsOrStealingFavoriteFocus() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        var detailCalls = 0
        var positionMs = 0L
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                detailCalls++
                return NovumResult.Success(series().copy(type = "Movie", resumePositionMs = positionMs))
            }
            override suspend fun setFavorite(itemId: String, favorite: Boolean) = NovumResult.Success(favorite)
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                NovumTheme {
                    DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
                }
            }
        }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("收藏")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("已收藏").assertIsFocused()
        composeRule.runOnIdle { assertEquals("首次进入和普通重组均不重复请求", 1, detailCalls) }

        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        composeRule.runOnIdle {
            positionMs = 90_000L
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("继续播放").assertExists()
        composeRule.onNodeWithContentDescription("已收藏").assertIsFocused()
        composeRule.runOnIdle { assertEquals(2, detailCalls) }
    }

    @Test
    fun slowSeriesEpisodesReceiveTheInitialPlayFocusAfterLoading() {
        val episodes = CompletableDeferred<NovumResult<List<Episode>>>()
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series())
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, 1, 1)),
            )
            override suspend fun episodes(seriesId: String, seasonId: String?) = episodes.await()
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            NovumTheme {
                DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
        // TV按钮禁用时仍可获焦；等待分集期间焦点已停在将要启用的主操作上。
        composeRule.onNodeWithText("…").assertIsNotEnabled().assertIsFocused()
        // 分集晚于原始约500ms首焦重试窗口到达。
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.runOnIdle {
            episodes.complete(
                NovumResult.Success(
                    listOf(Episode("episode", "第一集", 1, 1, false, 0L, 45, null, overview = null)),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
    }

    @Test
    fun confirmingAnEpisodeCardImmediatelyStartsThatEpisode() {
        val episode = Episode("episode", "第一集", 1, 1, false, 0L, 45, null, overview = "简介")
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series())
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, 1)),
            )
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(listOf(episode))
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        var playedId: String? = null
        composeRule.setContent {
            NovumTheme {
                DetailScreen(
                    onBack = {},
                    onPlay = { id, _, _ -> playedId = id },
                    onOpenPerson = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("episode", playedId) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun episodeFocusKeepsTheHeadingAndBothTitleLinesInsideTheTvViewport() = assertCompleteEpisodeViewport(1f)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun enlarged115PercentUiKeepsTheHeadingAndBothTitleLinesInsideTheTvViewport() = assertCompleteEpisodeViewport(1.15f)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun enlarged130PercentUiKeepsTheHeadingAndBothTitleLinesInsideTheTvViewport() = assertCompleteEpisodeViewport(1.3f)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun enlarged150PercentUiKeepsTheHeadingAndBothTitleLinesInsideTheTvViewport() = assertCompleteEpisodeViewport(1.5f)

    private fun assertCompleteEpisodeViewport(uiScale: Float) {
        val longTitle = "表面心连心背后玩脑筋的全新旅程"
        val label = "S01E02 · $longTitle"
        val episodes = listOf(
            Episode("first", "第一集", 1, 1, false, 0L, 45, "fixture://first", overview = "第一集简介"),
            Episode("second", longTitle, 1, 2, false, 0L, 42, "fixture://second", overview = "第二集简介。".repeat(20)),
        )
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(
                series().copy(logoUrl = "fixture://series-logo", backdropUrl = "fixture://series", overview = "剧集简介"),
            )
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, 2), Season("season-2", "第二季", 2, 2)),
            )
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(episodes)
        }
        val viewModel = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize((960f / uiScale).dp, (540f / uiScale).dp).testTag("detail-test-host")) {
                        DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
                    }
                }
            }
        }
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription(label).assertIsFocused()
        composeRule.mainClock.advanceTimeBy(600)

        val host = composeRule.onNodeWithTag("detail-test-host").getUnclippedBoundsInRoot()
        val heading = composeRule.onNodeWithTag("episode-strip-heading").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("选集标题必须完整留在电视画布内", heading.top >= host.top && heading.bottom <= host.bottom)

        val titleNode = composeRule.onNode(
            hasText(label) and hasAnyAncestor(hasTestTag("episode-strip")), useUnmergedTree = true,
        ).assertIsDisplayed()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        titleNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertEquals("长集标题应使用两行", 2, titleLayouts.single().lineCount)
        assertFalse("两行集标题不能省略", titleLayouts.single().hasVisualOverflow)
        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        assertTrue("聚焦后两行卡文及缩放底边都必须完整可见", titleBounds.bottom <= host.bottom)
        assertTrue("卡文不得被下一张卡覆盖", titleBounds.left >= host.left && titleBounds.right <= host.right)

        // The content-details hero scrolls away instead of taking height from the episodes.
        // The complete selected title remains on the focused episode card.
        composeRule.onNodeWithContentDescription(label).performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dpadReachesSeasonSelectorAndRestoresTheNewSeasonBeforeMovingToCast() {
        val secondSeasonEpisodes = CompletableDeferred<NovumResult<List<Episode>>>()
        val first = Episode("s1e1", "第一集", 1, 1, false, 0L, 45, "fixture://s1e1", overview = "第一季简介")
        val secondSeason = (1..30).map { index ->
            Episode("s2e$index", "第 $index 集", 2, index, index < 20, 0L, 45, "fixture://s2e$index", overview = "分集简介")
        }
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(
                series().copy(
                    logoUrl = "fixture://logo", overview = "剧集简介",
                    cast = List(6) { CastMember("未关联演员$it", null, null) } +
                        CastMember("测试演员", "主角", "fixture://actor", "actor"),
                ),
            )
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("s1", "第一季", 1, 1), Season("s2", "第二季", 2, 2)),
            )
            override suspend fun episodes(seriesId: String, seasonId: String?) =
                if (seasonId == "s2") secondSeasonEpisodes.await() else NovumResult.Success(listOf(first))
        }
        val viewModel = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                        DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
                    }
                }
            }
        }
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        val selector = composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
        selector.performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNode(hasText("第 1 季") and isSelected()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("第 2 季").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertTrue("切季等待期间必须保持加载态", viewModel.state.value.episodesLoading)
            assertEquals("s2", viewModel.state.value.selectedSeasonId)
        }
        selector.assertIsFocused()
        composeRule.runOnIdle { secondSeasonEpisodes.complete(NovumResult.Success(secondSeason)) }
        composeRule.waitForIdle()
        val episode = composeRule.onNodeWithContentDescription("S02E20 · 第 20 集")
            .assertIsFocused().assertIsDisplayed()
        episode.performKeyInput { pressKey(Key.DirectionUp) }
        selector.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("播放 S02E20").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        selector.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        episode.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-cast:6").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        episode.assertIsFocused().assertIsDisplayed()
        // Reveal both neighbouring sections for the gap measurement; the D-pad
        // assertions above already verify the complete episode-focus viewport.
        composeRule.onNodeWithTag("detail-series-content")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100f) }
        composeRule.waitForIdle()
        val episodeSection = composeRule.onNodeWithTag("episode-strip").getUnclippedBoundsInRoot()
        val castSection = composeRule.onNodeWithTag("detail-cast-section").getUnclippedBoundsInRoot()
        assertEquals("同级选集与演职员区块使用统一间距", 32f, (castSection.top - episodeSection.bottom).value, 1f)
    }

    @Test
    fun episodeBrowseScrollsPastTheContentDetailsHeroAndRestoresTheSelectedCardOnReentry() {
        val episodes = listOf(
            Episode("first", "第一集", 1, 1, false, 0L, 45, "fixture://first", overview = "第一集简介"),
            Episode("second", "第二集", 1, 2, true, 0L, 42, "fixture://second", overview = "第二集简介"),
        )
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(
                series().copy(backdropUrl = "fixture://series", overview = "剧集简介"),
            )
            override suspend fun seasons(seriesId: String) = NovumResult.Success(listOf(Season("season", "第一季", 1, 2)))
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(episodes)
        }
        val viewModel = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        var playedId: String? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp).testTag("detail-test-host")) {
                        DetailScreen(
                            onBack = {}, onPlay = { id, _, _ -> playedId = id },
                            onOpenPerson = { _, _ -> }, viewModel = viewModel,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("第一集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("episode-strip-heading").assertIsDisplayed()
        composeRule.onNodeWithTag("detail-backdrop:fixture://first").assertExists()

        composeRule.onNodeWithContentDescription("S01E01 · 第一集").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused().assertIsDisplayed()
        composeRule.onNode(hasText("第二集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail-backdrop:fixture://second").assertExists()
        val card = composeRule.onNodeWithContentDescription("S01E02 · 第二集").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("detail-test-host").fetchSemanticsNode().boundsInRoot
        val heading = composeRule.onNodeWithTag("episode-strip-heading").fetchSemanticsNode().boundsInRoot
        assertTrue("选集行使用完整可滚动内容区域", heading.top >= host.top && heading.bottom < card.top)
        assertTrue("整张卡及放大底边必须留在540画布内", card.bottom + card.height * 0.05f < host.bottom)
        composeRule.runOnIdle { assertEquals(null, playedId) }

        composeRule.onNodeWithContentDescription("S01E02 · 第二集").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("剧集简介")
        composeRule.onNodeWithTag("detail-backdrop:fixture://series").assertExists()
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
        composeRule.onNode(hasText("第二集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("second", playedId) }
    }

    @Test
    fun backLeavesDetailOnTheFirstPressAfterSelectingAnEpisode() {
        val episodes = listOf(
            Episode("ep-1", "第一集", 1, 1, false, 0L, 45, null, overview = null),
            Episode("ep-2", "第二集", 1, 2, false, 0L, 45, null, overview = null),
        )
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series())
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, episodes.size)),
            )
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(episodes)
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        var backCalls = 0
        lateinit var backDispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            NovumTheme {
                DetailScreen(
                    onBack = { backCalls++ },
                    onPlay = { _, _, _ -> },
                    onOpenPerson = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        // Browsing keeps the selected episode without starting playback or changing Back.
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()

        composeRule.runOnIdle {
            assertEquals("ep-2", viewModel.state.value.episodeContextId)
            backDispatcher.onBackPressed()
        }
        composeRule.runOnIdle {
            assertEquals("一次返回就应交给主页导航", 1, backCalls)
            assertEquals("返回不应先重置当前集", "ep-2", viewModel.state.value.episodeContextId)
        }
    }

    private fun mountMovieOverview(overview: String) {
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series().copy(type = "Movie", overview = overview))
        }
        val viewModel = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            NovumTheme {
                DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
    }

    private fun series() = MediaDetail(
        id = "series",
        title = "测试剧集",
        type = "Series",
        year = null,
        rating = null,
        officialRating = null,
        runtimeMinutes = 45,
        overview = null,
        genres = emptyList(),
        posterUrl = null,
        backdropUrl = null,
        isFavorite = false,
        played = false,
        resumePositionMs = 0L,
        childCount = 1,
        premiereDate = null,
        status = null,
        cast = emptyList(),
        studios = emptyList(),
    )
}
