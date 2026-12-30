package com.novum.tv.ui.screen.detail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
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
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.Episode
import com.novum.tv.model.CastMember
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.model.WatchState
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.component.NovumFastNav
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration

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
                    if (requestData == "fixture://failed") {
                        return ErrorResult(null, chain.request, IllegalStateException("missing image"))
                    }
                    return if (requestData.startsWith("fixture://")) {
                        SuccessResult(
                            image = when (requestData) {
                                "fixture://lighthouse" -> BitmapFactory.decodeFile(
                                    RepoPaths.resolve("feature/home/src/test/resources/art/art0.jpg").path,
                                ).asImage()
                                "fixture://first" -> ColorImage(Color.RED, 960, 540)
                                "fixture://second" -> ColorImage(Color.GREEN, 960, 540)
                                "fixture://series", "fixture://pending-series-logo" -> ColorImage(Color.BLUE, 960, 540)
                                else -> ColorImage(Color.DKGRAY, 960, 540)
                            },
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
    fun episodeChoicesStayLocalUntilPlayAndCommitOnlyForTheChosenEpisode() {
        val english = MediaTrackOption("英语", "eng", rawLabel = "English", channels = 2)
        val versions = listOf(
            MediaVersionOption(
                "uhd", resolution = "4K", dynamicRange = "HDR10",
                audioTracks = listOf(english, MediaTrackOption("国语", "chi", rawLabel = "Mandarin", channels = 6)),
                subtitleTracks = listOf(MediaTrackOption("双语字幕", "chi", rawLabel = "Bilingual")),
            ),
            MediaVersionOption("hd", resolution = "1080p", dynamicRange = "SDR", audioTracks = listOf(english)),
        )
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val plays = mutableListOf<Triple<String, Long?, String?>>()
        mountSeriesFixture(
            series(), listOf(Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = null, versions = versions)),
            versionStrategy = "sdr", playbackPrefs = prefs,
            onPlay = { id, start, source -> plays.add(Triple(id, start, source)) },
        )
        val audio = composeRule.onNodeWithContentDescription("选择音轨")
        val subtitles = composeRule.onNodeWithContentDescription("选择字幕")
        audio.assertDoesNotExist()
        subtitles.assertDoesNotExist()
        composeRule.onNodeWithContentDescription("选择版本").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNode(hasText("测试剧集 · S01E01 · 1080p · SDR") and isSelected())
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("测试剧集 · S01E01 · 4K · HDR10").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        audio.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("英语") and isSelected()).assertIsFocused()
        composeRule.onNodeWithText("国语").performSemanticsAction(SemanticsActions.OnClick)
        subtitles.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("双语字幕") and isSelected()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertTrue("预选不应触发播放", plays.isEmpty()) }
        runBlocking { assertEquals(null, prefs.get("e1")) }
        composeRule.onNodeWithText("播放 S01E01").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(listOf(Triple("e1", null, "uhd")), plays) }
        runBlocking {
            assertEquals(null, prefs.get("series"))
            val saved = checkNotNull(prefs.get("e1"))
            assertEquals("uhd", saved.mediaSourceId)
            assertEquals(ItemPlaybackPrefsStore.TrackRef("国语", "chi", "Mandarin", 6, sourceId = "uhd"), saved.audioTrack)
            assertEquals(ItemPlaybackPrefsStore.TrackRef("双语字幕", "chi", "Bilingual", sourceId = "uhd"), saved.subtitleTrack)
        }
    }

    @Test
    fun askBeforeVersionsArriveWaitsForTheEpisodeAndPlaysTheChosenVersionFromTheStart() {
        val versions = CompletableDeferred<List<MediaVersionOption>>()
        val plays = mutableListOf<Triple<String, Long?, String?>>()
        mountSeriesFixture(
            series(), listOf(Episode("e1", "第一集", 1, 1, false, 30_000L, 45, null, overview = null)),
            versionStrategy = "ask",
            loadVersions = { id ->
                assertEquals("e1", id)
                versions.await()
            },
            onPlay = { id, start, source -> plays.add(Triple(id, start, source)) },
        )
        composeRule.onNodeWithContentDescription("从头播放").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        composeRule.runOnIdle {
            assertTrue("每次询问不能在版本返回前按默认源起播", plays.isEmpty())
            versions.complete(listOf(MediaVersionOption("hd", "高清"), MediaVersionOption("uhd", "超高清")))
        }
        composeRule.onNodeWithText("测试剧集 · S01E01 · 高清").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("测试剧集 · S01E01 · 超高清").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(listOf(Triple("e1", 0L, "uhd")), plays) }
    }

    @Test
    fun focusAndConfirmBeforeRecompositionKeepsTheNewEpisodesVersionWait() {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val requests = mutableListOf<String>()
        val plays = mutableListOf<Triple<String, Long?, String?>>()
        val model = mountSeriesFixture(
            series(), versionWaitEpisodes(), versionStrategy = "ask",
            loadVersions = { id -> requests += id; response.await() },
            onPlay = { id, start, source -> plays += Triple(id, start, source) },
        )
        focusAndConfirmSecondEpisodeInOneFrame(model)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(listOf("e2"), requests)
            assertTrue(plays.isEmpty())
            response.complete(listOf(MediaVersionOption("b-hd", "B 高清"), MediaVersionOption("b-uhd", "B 超高清")))
        }
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 高清").assertIsDisplayed()
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 超高清")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(listOf("e2"), requests)
            assertEquals(listOf(Triple("e2", null, "b-uhd")), plays)
        }
    }

    @Test
    fun focusAndConfirmBeforeRecompositionPlaysTheNewEpisodeWhenOnlyOneVersionArrives() {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val requests = mutableListOf<String>()
        val plays = mutableListOf<String>()
        val model = mountSeriesFixture(
            series(), versionWaitEpisodes(), versionStrategy = "ask",
            loadVersions = { id -> requests += id; response.await() },
            onPlay = { id, _, _ -> plays += id },
        )
        focusAndConfirmSecondEpisodeInOneFrame(model)
        composeRule.waitForIdle()
        composeRule.runOnIdle { response.complete(listOf(MediaVersionOption("b-only", "B 唯一版本"))) }
        composeRule.runOnIdle {
            assertEquals(listOf("e2"), requests)
            assertEquals(listOf("e2"), plays)
        }
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 唯一版本").assertDoesNotExist()
    }

    @Test
    fun leavingTheConfirmedEpisodePreventsItsLateVersionsFromOpeningOrPlaying() {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val requests = mutableListOf<String>()
        val plays = mutableListOf<String>()
        val model = mountSeriesFixture(
            series(), versionWaitEpisodes(), versionStrategy = "ask",
            loadVersions = { id ->
                requests += id
                withContext(NonCancellable) { response.await() }
            },
            onPlay = { id, _, _ -> plays += id },
        )
        focusAndConfirmSecondEpisodeInOneFrame(model)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("S01E03 · 第三集").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals("e3", model.state.value.currentEpisode?.id)
            response.complete(listOf(MediaVersionOption("b-hd", "B 高清"), MediaVersionOption("b-uhd", "B 超高清")))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 高清").assertDoesNotExist()
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 超高清").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("e2"), requests)
            assertTrue(plays.isEmpty())
        }
        composeRule.onNodeWithContentDescription("S01E03 · 第三集")
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(listOf("e3"), plays) }
    }

    @Test
    fun pausingTheSameTargetCancelsItsWaitBeforeVersionsArrive() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val requests = mutableListOf<String>()
        val plays = mutableListOf<String>()
        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        val model = mountSeriesFixture(
            series(), versionWaitEpisodes(), versionStrategy = "ask", lifecycleOwner = owner,
            loadVersions = { id -> requests += id; response.await() },
            onPlay = { id, _, _ -> plays += id },
        )
        focusAndConfirmSecondEpisodeInOneFrame(model)
        composeRule.waitForIdle()
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            response.complete(listOf(MediaVersionOption("b-hd", "B 高清"), MediaVersionOption("b-uhd", "B 超高清")))
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("测试剧集 · S01E02 · B 高清").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("e2"), requests)
            assertTrue(plays.isEmpty())
        }
    }

    private fun versionWaitEpisodes() = listOf(
        Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = null,
            versions = listOf(MediaVersionOption("a", "A"))),
        Episode("e2", "第二集", 1, 2, false, 0L, 45, null, overview = null),
        Episode("e3", "第三集", 1, 3, false, 0L, 45, null, overview = null,
            versions = listOf(MediaVersionOption("c", "C"))),
    )

    private fun focusAndConfirmSecondEpisodeInOneFrame(model: DetailViewModel) {
        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { assertEquals("e1", model.state.value.currentEpisode?.id) }
        val second = composeRule.onNodeWithContentDescription("S01E02 · 第二集").fetchSemanticsNode()
        val requestFocus = checkNotNull(second.config[SemanticsActions.RequestFocus].action)
        val confirm = checkNotNull(second.config[SemanticsActions.OnClick].action)
        // Run the real card's focus and OK callbacks in one UI turn. The old
        // composition still belongs to episode A when B's wait is registered.
        composeRule.runOnIdle {
            assertTrue(requestFocus())
            assertTrue(confirm())
            assertEquals("e2", model.state.value.currentEpisode?.id)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun defaultEpisodeOverviewOpensItsCompleteTextWhenTheSeriesHasNoOverview() {
        val overview = "未寄出的信让邮差重返故乡，第一集的完整简介应在默认播放目标尚未手动选中时也能阅读。"
        val episode = Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = overview)
        val viewModel = mountSeriesFixture(series().copy(overview = null), listOf(episode))
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals("默认入口未设置手动选集语境", null, viewModel.state.value.episodeContextId)
            assertEquals("e1", viewModel.state.value.currentEpisode?.id)
        }
        composeRule.onNodeWithTag("detail-preview-overview").assertDoesNotExist()
        val action = composeRule.onNodeWithContentDescription("展开简介").assertIsDisplayed()
        action.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("剧情简介").assertIsDisplayed()
        composeRule.onNodeWithText("S01E01 · 第一集\n$overview").assertIsDisplayed()
        composeRule.onNodeWithText("关闭").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        action.assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun expandedSeriesOverviewRetainsBothFullSummariesAndFollowsTheSelectedEpisode() {
        val seriesOverview = "灯塔重新亮起后，邮差踏上寻找旧友的旅程。".repeat(30)
        val secondOverview = "第二集里他发现了新的线索，并继续调查岛上的秘密。".repeat(30)
        val episodes = listOf(
            Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = "第一集专属简介"),
            Episode("e2", "第二集", 1, 2, false, 0L, 45, null, overview = secondOverview),
        )
        mountSeriesFixture(series().copy(overview = seriesOverview), episodes)
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals(seriesOverview)
        val action = composeRule.onNodeWithContentDescription("展开简介").assertIsDisplayed()
        action.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        val expected = "测试剧集\n$seriesOverview\n\nS01E02 · 第二集\n$secondOverview"
        val body = composeRule.onNodeWithText(expected).assertIsDisplayed()
        val initialRange = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("两种长简介的全文需要可滚动正文", initialRange.maxValue() > 0f)
        composeRule.onNodeWithText("关闭").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertTrue("遥控器下键可以继续阅读当前集的完整简介",
            body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        body.assertTextEquals(expected)
        composeRule.onNodeWithText("关闭").performKeyInput { pressKey(Key.DirectionCenter) }
        action.assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun fullSeriesMetadataAndAllPlaybackActionsFitWithTheCompleteEpisodeCardOnTheFirstScreen() {
        val versions = listOf(
            MediaVersionOption("source-4k", resolution = "4K", dynamicRange = "HDR10", bitrate = "45 Mbps"),
            MediaVersionOption("source-hd", resolution = "1080p", dynamicRange = "SDR", bitrate = "12 Mbps"),
        )
        val title = "表面心连心背后玩脑筋的全新旅程"
        val episodeOverview = "邮差带着新的线索重返灯塔，寻找失踪多年的朋友。".repeat(12)
        val episodes = listOf(Episode(
            "e1", title, 1, 1, false, 90_000L, 45, "fixture://first", overview = episodeOverview,
            audioFormat = "EAC3", audioProfile = "Dolby Atmos", versions = versions,
        ))
        mountSeriesFixture(
            series().copy(
                year = 2026, rating = 8.6f, officialRating = "TV-MA", resolution = "4K",
                status = "Continuing", genres = listOf("剧情", "悬疑"),
                videoFormats = listOf("Dolby Vision", "HDR10"), audioFormat = "AC3",
                overview = "剧集简介", logoUrl = "fixture://series-logo", backdropUrl = "fixture://series",
            ),
            episodes,
            seasons = listOf(Season("season", "第一季", 1, 1), Season("season-2", "第二季", 2, 1)),
        )
        assertSeriesFirstScreen("播放 S01E01", "detail-preview-logo")
        composeRule.onNodeWithTag("detail-preview-title")
            .assertTextEquals("2026 · 剧集 · TV-MA · 4K · 45 分钟 · 8.6 · 2 季 · 连载中")
        composeRule.onNodeWithTag("detail-preview-meta")
            .assertTextEquals("剧情 · 悬疑 · Dolby Vision · HDR10 · Dolby Atmos · E-AC3")
        listOf("detail-preview-title", "detail-preview-meta").forEach { tag ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("实际元信息不能被两行上限截掉", layouts.single().hasVisualOverflow)
        }
        val host = composeRule.onNodeWithTag("detail-test-host").getUnclippedBoundsInRoot()
        val play = composeRule.onNodeWithText("播放 S01E01").assertIsFocused().getUnclippedBoundsInRoot()
        listOf("从头播放", "收藏", "标为已看", "展开简介", "选择版本").forEach { description ->
            val bounds = composeRule.onNodeWithContentDescription(description).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$description 与播放按钮同行完整可用",
                bounds.left >= host.left && bounds.right <= host.right &&
                    bounds.top >= host.top && bounds.bottom <= host.bottom)
            assertEquals("所有动作应留在同一行", (play.top + play.bottom).value / 2f,
                (bounds.top + bounds.bottom).value / 2f, 1f)
        }
        val before = seriesFirstScreenBounds("播放 S01E01", "detail-preview-logo")
        composeRule.onNodeWithText("播放 S01E01").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        val cardLabel = "S01E01 · $title"
        composeRule.onNodeWithContentDescription(cardLabel).assertIsFocused().assertIsDisplayed()
        assertSeriesFirstScreenUnmoved(before, "播放 S01E01", "detail-preview-logo")
        val titleNode = composeRule.onNode(
            hasText(cardLabel) and hasAnyAncestor(hasTestTag("episode-strip")), useUnmergedTree = true,
        ).assertIsDisplayed()
        val bounds = titleNode.getUnclippedBoundsInRoot()
        assertTrue("完整集标题留在首屏内", bounds.top >= host.top && bounds.bottom <= host.bottom)
        val layouts = mutableListOf<TextLayoutResult>()
        titleNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("卡下集标题继续保留两行", 2, layouts.single().lineCount)
        assertFalse("两行长标题必须完整", layouts.single().hasVisualOverflow)
        composeRule.onNode(
            hasText(episodeOverview) and hasAnyAncestor(hasTestTag("episode-strip")), useUnmergedTree = true,
        ).assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun oversizedInformationFallsBackToScrollingForEpisodeFocusAndCancelsItWhenDirectionReverses() {
        val episode = Episode(
            "e1", "第一集", 1, 1, false, 90_000L, 45, null,
            overview = "邮差重新踏上寻找灯塔的旅程。".repeat(10),
            audioFormat = "EAC3", audioProfile = "Dolby Atmos",
            versions = listOf(MediaVersionOption("source-4k", label = "4K HDR"), MediaVersionOption("source-hd", label = "1080p")),
        )
        mountSeriesFixture(
            series().copy(
                title = "寻找远方灯塔和失落信件的漫长旅程", year = 2026, rating = 8.6f, officialRating = "TV-MA",
                resolution = "4K", status = "Continuing", genres = listOf("剧情", "悬疑"),
                videoFormats = listOf("Dolby Vision", "HDR10"), overview = "剧集简介".repeat(20),
            ),
            episodes = listOf(episode),
            seasons = listOf(Season("season", "第一季", 1, 1), Season("season-2", "第二季", 2, 1)),
            hostWidth = 400.dp, hostHeight = 224.dp, fontScale = 2f,
        )
        val host = composeRule.onNodeWithTag("detail-test-host").getUnclippedBoundsInRoot()
        val information = composeRule.onNodeWithTag("detail-content-hero").getUnclippedBoundsInRoot()
        assertTrue("此用例应确实覆盖主信息高于整个视口的兜底场景",
            information.bottom - information.top > host.bottom - host.top)
        val play = composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
        fun returnToUncomposedStrip() {
            // Keep the original focus but move the tall lazy item back to its start.
            // The target must be absent, otherwise this would only exercise direct focus.
            composeRule.onNodeWithTag("detail-series-content")
                .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10_000f) }
            composeRule.waitForIdle()
            play.assertIsFocused()
            composeRule.onAllNodes(hasTestTag("detail-season-selector")).assertCountEquals(0)
        }
        returnToUncomposedStrip()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        play.assertIsFocused().assertIsDisplayed()
        returnToUncomposedStrip()
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.mainClock.advanceTimeBy(32)
        play.assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600)
        play.assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun loadingArtworkAllowsEpisodeNavigationAndMetadataOmitsViewingProgress() {
        val episodes = listOf(
            Episode("e1", "第一集", 1, 1, false, 60_000L, 45, "fixture://pending-series-logo", overview = null),
            Episode("e2", "第二集", 1, 2, false, 120_000L, 45, "fixture://pending-series-logo", overview = null),
            Episode("e3", "第三集", 1, 3, false, 0L, 45, "fixture://pending-series-logo", overview = null),
        )
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(
                series().copy(year = 2026, childCount = 10, unplayedCount = 3, audioFormat = "EAC3", overview = "剧集简介"),
            )
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, 10, unplayedCount = 3)),
            )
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
                        DetailScreen(onBack = {}, onPlay = { id, _, _ -> playedId = id },
                            onOpenPerson = { _, _ -> }, viewModel = viewModel)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-preview-title").assertTextEquals("2026 · 剧集 · 45 分钟")
        composeRule.onNodeWithTag("detail-preview-meta").assertTextEquals("E-AC3")
        composeRule.onNodeWithText("已看 7/10 集", substring = true).assertDoesNotExist()
        assertSeriesFirstScreen("播放 S01E01", "detail-content-title")
        val firstScreen = seriesFirstScreenBounds("播放 S01E01", "detail-content-title")
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsFocused()
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E01", "detail-content-title")
        composeRule.waitUntil(5_000) { pendingLogoStarted.isCompleted }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E02", "detail-content-title")
        composeRule.onNodeWithContentDescription("S01E02 · 第二集")
            .performKeyInput { pressKey(Key.DirectionRight) }
        val third = composeRule.onNodeWithContentDescription("S01E03 · 第三集")
            .assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("e3", viewModel.state.value.currentEpisode?.id)
            assertTrue("快速切集也应让图片让出导航时间", NovumFastNav.isActive())
        }
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E03", "detail-content-title")
        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
        third.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("detail-preview-meta").assertTextEquals("E-AC3")
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("e2", playedId) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun seriesSynopsisFollowsTheMovieInformationOrderAndSharesTheGenreStyle() {
        val summary = "停航七年后，灯塔又亮了。回岛的邮差带着最后一封信，去寻找一个早已消失的村庄。".repeat(8)
        mountSeriesFixture(
            series().copy(genres = listOf("剧情", "悬疑"), overview = summary),
            listOf(Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = "分集完整简介")),
        )
        val title = composeRule.onNodeWithTag("detail-content-title").getUnclippedBoundsInRoot()
        val metadata = composeRule.onNodeWithTag("detail-preview-title").getUnclippedBoundsInRoot()
        val genre = composeRule.onNodeWithTag("detail-preview-meta").getUnclippedBoundsInRoot()
        val overview = composeRule.onNodeWithTag("detail-preview-overview").assertIsDisplayed().getUnclippedBoundsInRoot()
        val play = composeRule.onNodeWithText("播放 S01E01").assertIsFocused().getUnclippedBoundsInRoot()
        assertTrue("Series information follows the same order as the movie page",
            title.bottom <= metadata.top && metadata.bottom <= genre.top && genre.bottom < overview.top && overview.bottom < play.top)
        assertEquals("Synopsis returns to the title's left alignment", title.left.value, overview.left.value, 1f)
        assertEquals("Synopsis leaves the right artwork visible", 480f, (overview.right - overview.left).value, 1f)
        assertEquals("Metadata and synopsis share a 12dp text-block gap", 12f, (overview.top - genre.bottom).value, 1f)
        assertEquals("Synopsis and action row retain a 16dp gap", 16f, (play.top - overview.bottom).value, 1f)
        val styles = listOf("detail-preview-meta", "detail-preview-overview").associateWith { tag ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            layouts.single()
        }
        val synopsisStyle = styles.getValue("detail-preview-overview")
        assertEquals(NovumType.Caption.fontSize, synopsisStyle.layoutInput.style.fontSize)
        assertTrue("Series synopsis is smaller than the movie body text", synopsisStyle.layoutInput.style.fontSize.value < NovumType.Body.fontSize.value)
        assertEquals("Synopsis retains a two-line preview", 2, synopsisStyle.lineCount)
        assertTrue("The full synopsis is available through its action instead of extending this block", synopsisStyle.isLineEllipsized(1))
        styles.values.forEach { layout ->
            assertEquals("Genre and synopsis use identical colour and opacity", NovumPalette.PaperFaint, layout.layoutInput.style.color)
        }
        composeRule.onNodeWithContentDescription("展开简介").assertIsDisplayed()
        composeRule.onNodeWithText("分集完整简介").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun contentDetailsHeroKeepsTitleMetadataSynopsisAndQuickActionsInOrder() {
        val movie = series().copy(
            type = "Movie", title = "雾海来信", year = 2025, runtimeMinutes = 117, rating = 8.6f,
            genres = listOf("剧情", "悬疑"), videoFormats = listOf("HDR"), resolution = "4K",
            backdropUrl = "fixture://lighthouse",
            overview = "停航七年后，灯塔又亮了。回岛的邮差带着最后一封信，去寻找一个早已消失的村庄。",
            cast = listOf(
                CastMember("沈岚", "饰 林晴", null, "1"), CastMember("周屿", "饰 许远", null, "2"),
                CastMember("林溪", "饰 何静", null, "3"), CastMember("陈澈", "饰 方诚", null, "4"),
                CastMember("夏桐", "导演", null, "5"), CastMember("陆青", "编剧", null, "6"),
            ),
        )
        mountMovie(movie)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("detail-backdrop")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(500)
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
        val cast = composeRule.onNodeWithTag("detail-cast-heading").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("标题、正文和演职员使用相同安全边距", title.left, cast.left, 1f)
        assertEquals(title.left, overview.left, 1f)
        val styles = mapOf(
            "detail-content-title" to NovumType.Display,
            "detail-preview-title" to NovumType.CardTitle,
            "detail-preview-meta" to NovumType.Caption,
            "detail-preview-overview" to NovumType.Body,
            "detail-cast-heading" to NovumType.Section,
        )
        styles.forEach { (tag, style) ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(tag, style.fontSize, layouts.single().layoutInput.style.fontSize)
            if (tag == "detail-preview-meta" || tag == "detail-preview-overview") {
                assertEquals("Movie genre and synopsis share the same colour and opacity",
                    NovumPalette.PaperFaint, layouts.single().layoutInput.style.color)
            }
        }
        val bitmap = savePreview("detail-content-template")
        val rowY = cast.center.y.toInt()
        val rightEdge = bitmap.width - 16
        assertTrue("背景应延伸至演职员行", Color.blue(bitmap.getPixel(rightEdge, rowY)) > 0)
        assertTrue("右侧主视觉应亮于左侧阅读区", Color.red(bitmap.getPixel(rightEdge, 210)) >
            Color.red(bitmap.getPixel(16, 210)))
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-cast:0").assertIsFocused().assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500)
        val scrolled = savePreview("detail-cast-template")
        assertTrue("演职员聚焦时右侧主视觉平滑压暗", Color.red(scrolled.getPixel(rightEdge, 210)) in
            1 until Color.red(bitmap.getPixel(rightEdge, 210)))
    }

    private fun savePreview(name: String): Bitmap {
        val preview = RepoPaths.root.resolve("feature/detail/build/reports/ui-preview/$name.png")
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
        return bitmap
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun pendingEpisodePreservesTheLastImageAndExhaustedFallbacksClearIt() {
        val artwork = mutableStateOf<String?>("fixture://first")
        composeRule.setContent {
            Box(Modifier.requiredSize(960.dp, 540.dp).background(DETAIL_BACKGROUND)) {
                DetailBackdrop(
                    data = series(),
                    episode = Episode("1", "第一集", 1, 1, false, 0L, 45, artwork.value, overview = null),
                    listState = rememberLazyListState(),
                    fullWidthText = false,
                )
            }
        }
        fun pixel(): Int = composeRule.onRoot().captureToImage().asAndroidBitmap().getPixel(830, 180)
        composeRule.onNodeWithTag("detail-backdrop").assertExists()
        composeRule.mainClock.advanceTimeBy(500)
        val before = pixel()
        composeRule.runOnIdle { artwork.value = "fixture://pending-series-logo" }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitUntil(5_000) { pendingLogoStarted.isCompleted }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals("加载中保持旧图", before, pixel())
        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(500)
        assertTrue("新图就绪后替换旧图", Color.blue(pixel()) > Color.blue(before))
        composeRule.runOnIdle { artwork.value = "fixture://failed" }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(500)
        val fallback = pixel()
        assertTrue("所有候选失败后使用非黑的中性渐变", Color.red(fallback) > 0 &&
            kotlin.math.abs(Color.red(fallback) - Color.blue(fallback)) < 8)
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
        composeRule.onNodeWithTag("detail-content-title").assertDoesNotExist()
        composeRule.onNodeWithTag("detail-preview-logo").assertExists()

        pendingLogoGate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-content-title").assertDoesNotExist()
        composeRule.onNodeWithTag("detail-preview-logo").assertIsDisplayed()
    }

    @Test
    fun resumeRefreshesMovieWithoutRecompositionRequestsOrStealingFavoriteFocus() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        var detailCalls = 0
        var watchCalls = 0
        var positionMs = 0L
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                detailCalls++
                return NovumResult.Success(series().copy(type = "Movie", resumePositionMs = 0L, isFavorite = false))
            }
            override suspend fun watchState(itemId: String): NovumResult<WatchState> {
                watchCalls++
                // 首次返回只带进度。再次返回时服务端明确表示已从其他入口取消收藏。
                return NovumResult.Success(WatchState(
                    isFavorite = if (watchCalls == 1) null else false,
                    played = false,
                    resumePositionMs = positionMs,
                ))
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
        composeRule.runOnIdle {
            assertEquals("首次进入和普通重组均不重复请求", 1, detailCalls)
            assertEquals(0, watchCalls)
        }

        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        composeRule.runOnIdle {
            positionMs = 90_000L
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("继续播放").assertExists()
        composeRule.onNodeWithContentDescription("已收藏").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(1, detailCalls)
            assertEquals(1, watchCalls)
        }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(1, detailCalls)
            assertEquals(2, watchCalls)
        }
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
    fun confirmingAnEpisodeCardStartsItAndReturnsToThatCardAfterPlaying() {
        // 单季没有 NextUp，第一未看集在首屏之外。向下仍要一次到达播放目标。
        val episodes = (1..30).map {
            Episode("episode$it", "第${it}集", 1, it, it < 25, 0L, 45, null, overview = "简介")
        }
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series())
            override suspend fun seasons(seriesId: String) = NovumResult.Success(
                listOf(Season("season", "第一季", 1, 1)),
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
        var playedId: String? = null
        lateinit var controller: NavHostController
        composeRule.setContent {
            NovumTheme {
                controller = rememberNavController()
                NavHost(controller, startDestination = "detail") {
                    composable("detail") {
                        DetailScreen(
                            onBack = {},
                            onPlay = { id, _, _ ->
                                playedId = id
                                controller.navigate("player")
                            },
                            onOpenPerson = { _, _ -> },
                            viewModel = viewModel,
                        )
                    }
                    composable("player") { Box(Modifier.testTag("playing")) }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("播放 S01E25").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E25 · 第25集").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        val selected = composeRule.onNodeWithContentDescription("S01E26 · 第26集")
        val left = selected.assertIsFocused().fetchSemanticsNode().boundsInRoot.left
        selected.performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithTag("playing").assertExists()
        composeRule.onNodeWithTag("episode-strip").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals("episode26", playedId)
            controller.popBackStack()
        }
        val returned = selected.assertIsDisplayed().assertIsFocused().fetchSemanticsNode()
        assertEquals("返回后保留横向浏览位置", left, returned.boundsInRoot.left, 1f)
        selected.performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("播放 S01E26").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun failedEpisodesKeepFocusAcrossRetryAndRespectMovingAwayDuringASlowRequest() {
        val failure = NovumResult.Failure(NovumError.Network())
        val first = CompletableDeferred<NovumResult<List<Episode>>>()
        val second = CompletableDeferred<NovumResult<List<Episode>>>()
        var requests = 0
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(series())
            override suspend fun seasons(seriesId: String) = NovumResult.Success(listOf(Season("s1", "第一季", 1, 1)))
            override suspend fun episodes(seriesId: String, seasonId: String?) = when (++requests) {
                1 -> failure
                2 -> first.await()
                else -> second.await()
            }
        }
        val model = DetailViewModel(
            repository = repository, toast = RecordingToastSink(), settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "series")),
        )
        composeRule.setContent {
            NovumTheme {
                DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = model)
            }
        }
        composeRule.onNodeWithText("…").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        val retry = composeRule.onNodeWithText("重试")
        retry.assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("正在加载分集…").assertIsDisplayed()
        retry.assertIsNotEnabled().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(2, requests)
            first.complete(failure)
        }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        retry.assertIsNotEnabled().assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("…").assertIsFocused()
        composeRule.runOnIdle {
            second.complete(NovumResult.Success(listOf(Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = null))))
        }
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsFocused().assertIsDisplayed()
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
        composeRule.waitForIdle()
        val firstScreen = if (uiScale == 1f) {
            assertSeriesFirstScreen("播放 S01E01", "detail-preview-logo")
            val host = composeRule.onNodeWithTag("detail-test-host").getUnclippedBoundsInRoot()
            val firstCard = composeRule.onNodeWithContentDescription("S01E01 · 第一集")
                .assertIsDisplayed().getUnclippedBoundsInRoot()
            val firstTitle = composeRule.onNode(
                hasText("S01E01 · 第一集") and hasAnyAncestor(hasTestTag("episode-strip")), useUnmergedTree = true,
            ).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("首焦仍在播放按钮时，首集卡图和两行集名已完整显示",
                firstCard.top >= host.top && firstTitle.bottom <= host.bottom)
            composeRule.onNode(
                hasText("第一集简介") and hasAnyAncestor(hasTestTag("episode-strip")), useUnmergedTree = true,
            ).assertDoesNotExist()
            savePreview("detail-series-information-template")
            seriesFirstScreenBounds("播放 S01E01", "detail-preview-logo")
        } else null
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
        if (firstScreen != null) assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E01", "detail-preview-logo")
        composeRule.onNodeWithTag("detail-season-selector").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集")
            .assertIsFocused()
        if (firstScreen != null) assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E01", "detail-preview-logo")
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription(label).assertIsFocused()
        composeRule.mainClock.advanceTimeBy(600)
        if (firstScreen != null) assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E02", "detail-preview-logo")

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
        val artwork = composeRule.onNodeWithContentDescription(label).getUnclippedBoundsInRoot()
        assertTrue("卡图及焦点上缘必须完整可见", artwork.top >= heading.bottom && artwork.bottom <= titleBounds.top)
        assertEquals("各级界面缩放均保持16比9卡图", 16f / 9f,
            (artwork.right - artwork.left).value / (artwork.bottom - artwork.top).value, .02f)
        composeRule.onNodeWithTag("detail-episode-preview").assertDoesNotExist()
        composeRule.onNode(
            hasText("第二集简介。".repeat(20)) and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        savePreview("detail-series-episodes-${(uiScale * 100).toInt()}")
        composeRule.onNodeWithContentDescription(label).performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused()
        // Reverse before the Down navigation has settled. The cancelled
        // navigation must never focus the season selector after the Up press.
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("播放 S01E02").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused().assertIsDisplayed()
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
                    Box(Modifier.requiredSize(960.dp, 540.dp).testTag("detail-test-host")) {
                        DetailScreen(onBack = {}, onPlay = { _, _, _ -> }, onOpenPerson = { _, _ -> }, viewModel = viewModel)
                    }
                }
            }
        }
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        val selector = composeRule.onNodeWithTag("detail-season-selector").assertIsFocused()
        assertSeriesFirstScreen("播放 S01E01", "detail-preview-logo")
        val heading = composeRule.onNodeWithTag("episode-strip-heading").getUnclippedBoundsInRoot()
        val button = selector.getUnclippedBoundsInRoot()
        assertTrue("选季入口应靠右，给标题和未看集数留出空间", button.left > 480.dp && button.left > heading.right)
        assertTrue("标题与选季入口应在同一行", button.top <= heading.bottom && button.bottom >= heading.top)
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
        assertSeriesFirstScreen("播放 S02E20", "detail-preview-logo")
        val secondSeasonFirstScreen = seriesFirstScreenBounds("播放 S02E20", "detail-preview-logo")
        episode.performKeyInput { pressKey(Key.DirectionUp) }
        selector.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("播放 S02E20").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        selector.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        episode.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("detail-cast:6").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        episode.assertIsFocused().assertIsDisplayed()
        assertSeriesFirstScreenUnmoved(secondSeasonFirstScreen, "播放 S02E20", "detail-preview-logo")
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
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun episodeBrowseKeepsMainInformationVisibleAndRestoresTheSelectedCardOnReentry() {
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
        assertSeriesFirstScreen("播放 S01E01", "detail-content-title")
        val firstScreen = seriesFirstScreenBounds("播放 S01E01", "detail-content-title")
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsFocused()
        composeRule.waitForIdle()
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E01", "detail-content-title")
        composeRule.onNode(hasText("第一集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("episode-strip-heading").assertIsDisplayed()
        fun backdropPixel(expected: (Int) -> Boolean): Int {
            var pixel = 0
            composeRule.waitUntil(5_000) {
                // The navigation gate uses the Android coroutine clock while
                // the crossfade uses Compose frames. Await the displayed image.
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                composeRule.mainClock.advanceTimeBy(32)
                val bitmap = composeRule.onNodeWithTag("detail-test-host").captureToImage().asAndroidBitmap()
                pixel = bitmap.getPixel(bitmap.width - 18, bitmap.height / 3)
                expected(pixel)
            }
            return pixel
        }
        val firstPixel = backdropPixel { Color.red(it) > Color.green(it) }
        assertTrue("第一集的红色剧照应贯穿页面", Color.red(firstPixel) > Color.green(firstPixel))

        composeRule.onNodeWithContentDescription("S01E01 · 第一集").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused().assertIsDisplayed()
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E02", "detail-content-title")
        composeRule.onNodeWithTag("detail-episode-preview").assertDoesNotExist()
        composeRule.onNode(hasText("第二集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertDoesNotExist()
        val secondPixel = backdropPixel { Color.green(it) > Color.red(it) }
        assertTrue("切换到第二集显示绿色剧照", Color.green(secondPixel) > Color.red(secondPixel))
        val card = composeRule.onNodeWithContentDescription("S01E02 · 第二集").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("detail-test-host").fetchSemanticsNode().boundsInRoot
        val heading = composeRule.onNodeWithTag("episode-strip-heading").fetchSemanticsNode().boundsInRoot
        assertTrue("选集标题与完整卡片应在主信息下方同屏显示", heading.top >= host.top && heading.bottom < card.top)
        assertTrue("整张卡及放大底边必须留在540画布内", card.bottom + card.height * 0.05f < host.bottom)
        composeRule.runOnIdle { assertEquals(null, playedId) }

        composeRule.onNodeWithContentDescription("S01E02 · 第二集").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("剧集简介")
        val seriesPixel = backdropPixel { Color.blue(it) > Color.green(it) }
        assertTrue("回到播放按钮后恢复蓝色剧集主视觉", Color.blue(seriesPixel) > Color.green(seriesPixel))
        composeRule.onNodeWithText("播放 S01E02").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("S01E02 · 第二集").assertIsFocused()
        assertSeriesFirstScreenUnmoved(firstScreen, "播放 S01E02", "detail-content-title")
        composeRule.onNode(hasText("第二集简介") and hasAnyAncestor(hasTestTag("episode-strip")),
            useUnmergedTree = true).assertDoesNotExist()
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

    private fun mountSeriesFixture(
        detail: MediaDetail,
        episodes: List<Episode>,
        seasons: List<Season> = listOf(Season("season", "第一季", 1, episodes.size)),
        hostWidth: Dp = 960.dp,
        hostHeight: Dp = 540.dp,
        fontScale: Float = 1f,
        versionStrategy: String = "",
        playbackPrefs: ItemPlaybackPrefsStore = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
        loadVersions: suspend (String) -> List<MediaVersionOption> = { emptyList() },
        lifecycleOwner: LifecycleOwner? = null,
        onPlay: (String, Long?, String?) -> Unit = { _, _, _ -> },
    ): DetailViewModel {
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(detail)
            override suspend fun seasons(seriesId: String) = NovumResult.Success(seasons)
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(episodes)
            override suspend fun episodeVersions(episodeId: String) = NovumResult.Success(loadVersions(episodeId))
        }
        val model = DetailViewModel(
            repository = repository, toast = RecordingToastSink(),
            settings = FakeSettingsRepository(AppSettings(versionStrategy = versionStrategy)), playbackPrefs = playbackPrefs,
            logger = NoopNovumLogger, appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to detail.id)),
        )
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, fontScale),
                LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current),
            ) {
                NovumTheme {
                    Box(Modifier.requiredSize(hostWidth, hostHeight).testTag("detail-test-host")) {
                        DetailScreen(onBack = {}, onPlay = onPlay, onOpenPerson = { _, _ -> }, viewModel = model)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        return model
    }

    private fun seriesFirstScreenBounds(playLabel: String, identityTag: String): Map<String, DpRect> = buildMap {
        listOf(identityTag, "detail-preview-title", "detail-preview-overview", "episode-strip-heading").forEach { tag ->
            put(tag, composeRule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot())
        }
        put("play", composeRule.onNodeWithText(playLabel).assertIsDisplayed().getUnclippedBoundsInRoot())
    }

    private fun assertSeriesFirstScreen(playLabel: String, identityTag: String) {
        composeRule.waitForIdle()
        val host = composeRule.onNodeWithTag("detail-test-host").getUnclippedBoundsInRoot()
        seriesFirstScreenBounds(playLabel, identityTag).forEach { (part, bounds) ->
            assertTrue("$part 必须完整留在首屏，不能只露出一部分",
                bounds.left >= host.left && bounds.right <= host.right &&
                    bounds.top >= host.top && bounds.bottom <= host.bottom)
        }
        composeRule.onNodeWithTag("detail-preview-overview").assertTextEquals("剧集简介")
    }

    private fun assertSeriesFirstScreenUnmoved(
        before: Map<String, DpRect>,
        playLabel: String,
        identityTag: String,
    ) {
        assertSeriesFirstScreen(playLabel, identityTag)
        val after = seriesFirstScreenBounds(playLabel, identityTag)
        before.forEach { (part, bounds) ->
            assertEquals("选季与左右选集不能把 $part 向上推出首屏", bounds.top.value, after.getValue(part).top.value, 1f)
            assertEquals("选季与左右选集不能改变 $part 的纵向布局", bounds.bottom.value, after.getValue(part).bottom.value, 1f)
        }
    }

    private fun mountMovieOverview(overview: String) = mountMovie(series().copy(type = "Movie", overview = overview))

    private fun mountMovie(movie: MediaDetail) {
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(movie)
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
