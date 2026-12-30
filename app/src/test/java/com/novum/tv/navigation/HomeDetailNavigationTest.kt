package com.novum.tv.navigation

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.Season
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.screen.detail.DetailScreen
import com.novum.tv.ui.screen.detail.DetailViewModel
import com.novum.tv.ui.screen.home.HomeContent
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real Home and Detail screens with the typed NavHost, without network/Hilt fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeDetailNavigationTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val temporaryFolder = TemporaryFolder()

    private lateinit var navController: NavHostController
    private lateinit var backDispatcher: OnBackPressedDispatcher
    private var playbackRequests = 0

    @Test
    fun heroConfirmationEntersMovieDetailWithRepeatedCreditsAndReturns() {
        verifyHeroDetailTransition(isSeries = false)
    }

    @Test
    fun heroConfirmationEntersSeriesDetailAndReturns() {
        verifyHeroDetailTransition(isSeries = true)
    }

    @Test
    fun seriesDetailReturnsToTheInvokingEpisodeInsteadOfTheHero() {
        mount(isSeries = true, resume = HomeRow(HOME_ROW_RESUME, listOf(
            HomeEntry("other", "电影"), HomeEntry("episode", "续播剧集", seriesId = "hero"),
        )))
        composeRule.mainClock.autoAdvance = true
        val episode = composeRule.onNodeWithContentDescription("续播剧集")
        episode.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("home-destination").assertDoesNotExist()
        composeRule.onNodeWithText("播放 S01E01").assertIsFocused()
        composeRule.runOnIdle { backDispatcher.onBackPressed() }
        composeRule.onNodeWithTag("detail-destination").assertDoesNotExist()
        episode.assertIsDisplayed().assertIsFocused()
        composeRule.runOnIdle { assertEquals(0, playbackRequests) }
    }

    private fun verifyHeroDetailTransition(isSeries: Boolean) {
        mount(isSeries)
        val detail = composeRule.onNodeWithText("详情")
        detail.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        // Keep down and up separate: OK must navigate once, and its release must
        // not activate the incoming detail page's initial playback action.
        detail.performKeyInput { keyDown(Key.DirectionCenter) }
        composeRule.mainClock.advanceTimeByFrame()
        detail.assertIsFocused()
        detail.performKeyInput { keyUp(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<DetailRoute>() == true)
        }

        // The manual clock samples the animation, but NavHost disposes an old
        // entry in the idle work posted after its final frame. Resume automatic
        // advancement to complete that work before asserting disposal/focus.
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home-destination").assertDoesNotExist()
        composeRule.onAllNodesWithContentDescription("首页").assertCountEquals(0)
        composeRule.onAllNodesWithTag("fixed-navigation").assertCountEquals(0)
        val playLabel = if (isSeries) "播放 S01E01" else "立即播放"
        composeRule.onNode(hasText(playLabel) and hasAnyAncestor(hasTestTag("detail-destination")))
            .assertIsDisplayed().assertIsFocused()
        composeRule.runOnIdle { assertEquals(0, playbackRequests) }

        composeRule.runOnIdle { backDispatcher.onBackPressed() }
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<HomeRoute>() == true)
        }
        composeRule.onAllNodesWithTag("detail-destination").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("首页").assertCountEquals(1)
        composeRule.onNodeWithTag("fixed-navigation").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsDisplayed().assertIsFocused()
    }

    private fun mount(isSeries: Boolean, resume: HomeRow? = null) {
        val type = if (isSeries) "Series" else "Movie"
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String) = NovumResult.Success(detailFixture(type))
            override suspend fun seasons(seriesId: String) = NovumResult.Success(listOf(Season("season", "第一季", 1, 1)))
            override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(
                listOf(Episode("episode", "第一集", 1, 1, false, 0L, 45, null, overview = null)),
            )
        }
        val viewModel = DetailViewModel(
            repository = repository,
            toast = RecordingToastSink(),
            settings = FakeSettingsRepository(),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to "hero")),
        )
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            navController = rememberNavController()
            backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            val currentEntry by navController.currentBackStackEntryAsState()
            val navigation = remember { NovumTabNavigationState() }
            val showNavigation = currentEntry?.destination?.showsBrowseNavigation() == true
            SideEffect {
                navigation.active = showNavigation
                navigation.scrollOwner = currentEntry
            }
            NovumTheme {
                CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                    Box(Modifier.fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = HomeRoute,
                            enterTransition = { fadeIn(tween(300)) },
                            exitTransition = { fadeOut(tween(300)) },
                            popEnterTransition = { fadeIn(tween(300)) },
                            popExitTransition = { fadeOut(tween(300)) },
                        ) {
                            composable<HomeRoute>(popEnterTransition = { homePopEnterTransition(this) }) {
                                Box(Modifier.fillMaxSize().testTag("home-destination")) {
                                    HomeContent(
                                        feed = HomeFeed(
                                            hero = listOf(HomeEntry("hero", "首页推荐", type = type)),
                                            resume = resume,
                                            nextUp = null,
                                            latest = emptyList(),
                                        ),
                                        onOpenDetail = { navController.navigate(DetailRoute(it)) },
                                        onPlay = { playbackRequests++ },
                                        onOpenLibrary = { _, _ -> },
                                        isPageVisible = false,
                                    )
                                }
                            }
                            composable<DetailRoute> {
                                DetailScreen(
                                    onBack = { navController.popBackStack() },
                                    onPlay = { _, _, _ -> playbackRequests++ },
                                    onOpenPerson = { _, _ -> },
                                    modifier = Modifier.padding(top = novumTabContentInset()).testTag("detail-destination"),
                                    viewModel = viewModel,
                                )
                            }
                        }
                        if (showNavigation) {
                            NovumTopBar(
                                current = NovumNavTab.Home,
                                onNavigateTab = {},
                                selectedTabFocus = navigation.selectedTabFocus,
                                modifier = Modifier.testTag("fixed-navigation"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
    }

    private fun detailFixture(type: String) = MediaDetail(
        id = "hero", title = "推荐作品详情", type = type, year = null, rating = null,
        officialRating = null, runtimeMinutes = 45, overview = "作品简介", genres = emptyList(),
        posterUrl = null, backdropUrl = null, isFavorite = false, played = false,
        resumePositionMs = 0L, childCount = null, premiereDate = null, status = null,
        cast = listOf(
            CastMember("同一人物", "演员", null, "person"),
            CastMember("同一人物", "导演", null, "person"),
        ),
        studios = emptyList(),
    )
}
