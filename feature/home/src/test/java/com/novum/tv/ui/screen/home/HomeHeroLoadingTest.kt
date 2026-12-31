package com.novum.tv.ui.screen.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeHeroLoadingTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun pendingHeroKeepsItsSpaceAndUpWorksBeforeRecommendationsArrive() {
        val state = LazyListState()
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(preview(), onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, listState = state)
            } }
        }
        val loading = composeRule.onNodeWithText("推荐内容加载中")
        loading.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        loading.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("续播一").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        loading.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test
    fun arrivingHeroReusesTheLoadingFocusAndRemainsAtTheTop() {
        val feed = mutableStateOf(preview())
        val state = LazyListState()
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, listState = state)
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").assertIsFocused()
        composeRule.runOnIdle { feed.value = complete() }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("新到的推荐").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test
    fun userBrowsingResumeKeepsTheirCardWhenHeroArrives() {
        val feed = mutableStateOf(preview())
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("续播一").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.runOnIdle { feed.value = complete() }
        composeRule.onNodeWithContentDescription("续播二").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun enteringHomeWithoutAnOpenedCardRevealsHeroEvenWithARestoredScrollPosition() {
        val state = LazyListState(firstVisibleItemIndex = 1)
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(complete(), onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, listState = state)
            } }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("新到的推荐").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test
    fun anEmptyRecommendationResultReleasesLoadingAndFocusesResume() {
        val feed = mutableStateOf(preview())
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").assertIsFocused()
        composeRule.runOnIdle { feed.value = preview().copy(heroPending = false) }
        composeRule.onNodeWithText("推荐内容加载中").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("续播一").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun aConfirmationStartedWhileLoadingCannotPlayANewlyArrivedHero() {
        val feed = mutableStateOf(preview())
        var played = 0
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = { played++ }, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").performKeyInput { keyDown(Key.DirectionCenter) }
        composeRule.runOnIdle { feed.value = complete() }
        composeRule.onNodeWithText("立即播放").assertIsFocused().performKeyInput { keyUp(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(0, played) }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, played) }
    }

    @Test
    fun aLoadingConfirmationReleasedOnResumeDoesNotOpenItOrSwallowTheNextPress() {
        val feed = mutableStateOf(preview())
        var played = 0
        var opened = 0
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = { opened++ }, onPlay = { played++ }, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").performKeyInput {
            keyDown(Key.DirectionCenter)
            pressKey(Key.DirectionDown)
        }
        val resume = composeRule.onNodeWithContentDescription("续播一").assertIsFocused()
        composeRule.runOnIdle { feed.value = complete() }
        resume.performKeyInput {
            keyUp(Key.DirectionCenter)
            pressKey(Key.DirectionUp)
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(0, opened)
            assertEquals(1, played)
        }
    }

    @Test
    fun aUserWhoMovedToTheHeaderKeepsThatFocusWhenHeroArrives() {
        val feed = mutableStateOf(LoadingHomeFeed)
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, focusEpoch = if (feed.value.isEmpty) 0 else 1,
                    onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.runOnIdle { feed.value = preview() }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.runOnIdle { feed.value = complete() }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.onNodeWithText("新到的推荐").assertIsDisplayed()
    }

    @Test
    fun emptyRecommendationDoesNotStealFocusFromAUserBrowsingResume() {
        val feed = mutableStateOf(preview())
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            } }
        }
        composeRule.onNodeWithText("推荐内容加载中").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("续播一").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.runOnIdle { feed.value = preview().copy(heroPending = false) }
        composeRule.onNodeWithContentDescription("续播二").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun upFromAScrolledResumeRowReattachesTheOffscreenHero() {
        val state = LazyListState()
        composeRule.setContent {
            NovumTheme { HomeNavigationFixture {
                HomeContent(scrollable(), onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, listState = state)
            } }
        }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        val card = composeRule.onNodeWithContentDescription("续播一")
        card.assertIsFocused()
        composeRule.runOnIdle { runBlocking { state.scrollToItem(2); state.scrollToItem(1) } }
        card.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, state.firstVisibleItemIndex) }
        card.performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("新到的推荐").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test
    fun detailReturnKeepsTheResumeCardAndOneUpRevealsHero() {
        val home = mutableStateOf(true)
        lateinit var state: LazyListState
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            NovumTheme { HomeNavigationFixture {
                if (home.value) saved.SaveableStateProvider("home") {
                    state = rememberLazyListState()
                    HomeContent(scrollable(), onOpenDetail = { home.value = false }, onPlay = {},
                        onOpenLibrary = { _, _ -> }, listState = state)
                }
            } }
        }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        val card = composeRule.onNodeWithContentDescription("续播二")
        composeRule.onNodeWithContentDescription("续播一").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.runOnIdle { runBlocking { state.scrollToItem(1) } }
        card.assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        card.assertDoesNotExist()
        composeRule.runOnIdle { home.value = true }
        card.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(state.firstVisibleItemIndex > 0) }
        card.performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("新到的推荐").assertIsDisplayed()
    }

    private fun scrollable() = complete().copy(latest = listOf(
        HomeLatestRow("movies", "电影", List(8) { HomeEntry("movie-$it", "电影 $it") }),
    ))

    private fun preview() = HomeFeed(
        hero = emptyList(),
        resume = HomeRow(HOME_ROW_RESUME, listOf(
            HomeEntry("r1", "续播一", progress = .4f, remainingMinutes = 20),
            HomeEntry("r2", "续播二", progress = .5f, remainingMinutes = 30),
        )),
        nextUp = null, latest = emptyList(), heroPending = true,
    )

    private fun complete() = preview().copy(
        hero = listOf(HomeEntry("hero", "新到的推荐", type = "Movie")), heroPending = false,
    )
}
