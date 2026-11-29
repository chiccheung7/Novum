package com.novum.tv.ui.screen.home

import androidx.compose.runtime.mutableStateOf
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
    fun refreshedPoolCannotChangeTheFocusedPlayTargetUntilFocusLeaves() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        var played: String? = null
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = { played = it }, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.runOnIdle { feed.value = heroFeed("h2", "新推荐") }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("h1", played) }
        composeRule.onNodeWithContentDescription("收藏").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
    }

    @Test
    fun emptyPoolRetainsFocusedActionsAndRemovesThemOnlyAfterFocusLeaves() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> })
            }
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { feed.value = heroFeed("h1", "原推荐").copy(hero = emptyList()) }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("详情").assertIsFocused()
        composeRule.onNodeWithContentDescription("收藏").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("详情").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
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
    fun explicitEmptyResultKeepsTheRefreshTargetReachableUntilFocusLeaves() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        val epoch = mutableStateOf(0)
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                    onRefreshHero = {}, heroRefreshEpoch = epoch.value,
                    heroRefreshMessage = if (epoch.value > 0) "暂无可推荐的新内容" else null,
                )
            }
        }
        composeRule.onNodeWithText("换一批").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { feed.value = feed.value.copy(hero = emptyList()); epoch.value++ }
        composeRule.onNodeWithText("换一批").assertIsFocused()
        composeRule.onNodeWithText("暂无可推荐的新内容").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("收藏").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("换一批").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
    }

    @Test
    fun explicitRefreshKeepsItsFocusDuringLoadingFailureAndSuccessfulReplacement() {
        val feed = mutableStateOf(heroFeed("h1", "原推荐"))
        val loading = mutableStateOf(false)
        val epoch = mutableStateOf(0)
        val message = mutableStateOf<String?>(null)
        var requests = 0
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                    onRefreshHero = { requests++; loading.value = true; message.value = null },
                    heroRefreshing = loading.value,
                    heroRefreshEpoch = epoch.value,
                    heroRefreshMessage = message.value,
                )
            }
        }
        composeRule.onNodeWithText("换一批").performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("正在更换…").assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(1, requests) }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.runOnIdle { loading.value = false; message.value = "更换推荐失败" }
        composeRule.onNodeWithText("更换推荐失败").assertIsDisplayed()
        composeRule.onNodeWithText("换一批").assertIsFocused()
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("换一批").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            feed.value = heroFeed("h2", "新推荐")
            epoch.value++
            loading.value = false
        }
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
        composeRule.onNodeWithText("换一批").assertIsFocused()
        composeRule.runOnIdle { assertEquals(2, requests) }
    }

    private fun heroFeed(id: String, title: String) = HomeFeed(
        hero = listOf(HomeEntry(id, title, type = "Movie")),
        resume = null,
        nextUp = null,
        latest = emptyList(),
    )
}
