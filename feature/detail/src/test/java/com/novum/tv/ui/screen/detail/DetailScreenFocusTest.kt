package com.novum.tv.ui.screen.detail

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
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
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.Season
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
    fun episodeFocusKeepsPreviewAndCardsVisibleWhileUpdatingThenRestoresOnReentry() {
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
        val preview = composeRule.onNodeWithTag("detail-preview").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("detail-preview-title").assertTextEquals("S01E01 · 第一集").assertIsDisplayed()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("第一集简介").assertIsDisplayed()
        composeRule.onNodeWithTag("detail-backdrop:fixture://first").assertExists()

        composeRule.onNodeWithContentDescription("S01E01 · 第一集").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithTag("detail-preview-title").assertTextEquals("S01E02 · 第二集").assertIsDisplayed()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("第二集简介").assertIsDisplayed()
        composeRule.onNodeWithTag("detail-preview-meta").assertTextEquals("42 分钟 · 已看完")
        composeRule.onNodeWithTag("detail-backdrop:fixture://second").assertExists()
        val card = composeRule.onNodeWithContentDescription("S01E02 · 第二集").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("detail-test-host").fetchSemanticsNode().boundsInRoot
        assertTrue("预览必须始终固定在集卡上方", preview.bottom < card.top)
        assertTrue("整张卡及放大底边必须留在540画布内", card.bottom + card.height * 0.05f < host.bottom)
        composeRule.runOnIdle { assertEquals(null, playedId) }

        composeRule.onNodeWithContentDescription("S01E02 · 第二集").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("剧集简介")
        composeRule.onNodeWithTag("detail-backdrop:fixture://series").assertExists()
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("第二集简介")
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
        // 横向浏览分集即预览：信息块显示当前集，确认键尚未触发播放。
        composeRule.onAllNodesWithText("S01E02 · 第二集").assertCountEquals(2)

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
