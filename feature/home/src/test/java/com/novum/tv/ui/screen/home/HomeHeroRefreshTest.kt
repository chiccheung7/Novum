package com.novum.tv.ui.screen.home

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class HomeHeroRefreshTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun rightFromHeldFavoriteReachesTheFirstReplacementAndDropsTheTemporaryPage() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithContentDescription("加入收藏").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { feed.value = heroFeed("h2", "新推荐") }
        composeRule.onNodeWithContentDescription("推荐第 1 页，共 2 页").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("加入收藏").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("推荐第 1 页，共 2 页").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("加入收藏").assertIsFocused()
    }

    @Test
    fun refreshedPoolCannotChangeTheFocusedPlayTargetUntilFocusLeaves() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        var played: String? = null
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value.withContentFocusTarget(), onOpenDetail = {}, onPlay = { played = it.id }, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.runOnIdle { feed.value = heroFeed("h2", "新推荐") }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("h1", played) }
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET).assertIsFocused()
    }

    @Test
    fun emptyPoolRetainsFocusedActionsAndRemovesThemOnlyAfterFocusLeaves() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value.withContentFocusTarget(), onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { feed.value = heroFeed("h1", "原推荐").copy(hero = emptyList()) }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("详情").assertIsFocused()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("详情").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET).assertIsFocused()
    }

    @Test
    fun metadataForTheSameFocusedIdentityCanUpdate() {
        val feed = mutableStateOf(heroFeed("h1", "原名称"))
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.runOnIdle { feed.value = heroFeed("h1", "补全名称") }
        composeRule.onNodeWithText("补全名称").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
    }

    @Test
    fun aFocusedTargetChangesAtTheExtendedDeadlineEvenWithOnlyOneReplacement() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        var played: String? = null
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed.value, onOpenDetail = {}, onPlay = { played = it.id }, onOpenLibrary = { _, _ -> },
                    heroRotateIdleMs = 1_000L,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.runOnIdle { feed.value = heroFeed("h2", "新推荐") }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(1_100L)
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.mainClock.advanceTimeBy(1_500L)
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("h2", played) }
    }

    @Test
    fun automaticMetadataRefreshKeepsActionFocusWithoutRefreshFeedback() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                )
            }
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { feed.value = heroFeed("h1", "资料已补全") }
        composeRule.onNodeWithText("资料已补全").assertIsDisplayed()
        composeRule.onNodeWithText("详情").assertIsFocused()
        composeRule.onNodeWithText("立即播放").assertIsDisplayed()
        composeRule.onNodeWithText("换一批").assertDoesNotExist()
        composeRule.onNodeWithText("推荐已更新").assertDoesNotExist()
        composeRule.onNodeWithText("正在更换…").assertDoesNotExist()
    }

    private fun heroFeed(id: String, title: String) = HomeFeed(
        hero = listOf(HomeEntry(id, title, type = "Movie")),
        resume = null,
        nextUp = null,
        latest = emptyList(),
    )
}
