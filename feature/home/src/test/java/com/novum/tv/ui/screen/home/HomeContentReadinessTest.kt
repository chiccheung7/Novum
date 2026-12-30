package com.novum.tv.ui.screen.home

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeContentReadinessTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun focusOnALoadingHeroDoesNotReportContentReady() {
        val feed = mutableStateOf(fixture().copy(hero = emptyList(), heroPending = true))
        var reports = 0
        composeRule.setContent { NovumTheme { HomeContent(
            feed = feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
            onContentReady = { reports++ },
        ) } }
        composeRule.onNodeWithText("推荐内容加载中").assertIsFocused()
        composeRule.runOnIdle { assertEquals(0, reports); feed.value = fixture() }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, reports) }
    }

    @Test
    fun aRefreshAndFocusChangesDoNotReportTheSameScreenTwice() {
        val feed = mutableStateOf(fixture())
        var reports = 0
        composeRule.setContent { NovumTheme { HomeNavigationFixture { HomeContent(
            feed = feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
            onContentReady = { reports++ },
        ) } } }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, reports); feed.value = fixture().copy(hero = listOf(HomeEntry("hero", "刷新标题"))) }
        composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.runOnIdle { assertEquals(1, reports) }
    }

    @Test
    fun anEmptyRecommendationCanBecomeReadyOnTheFallbackCard() {
        val feed = mutableStateOf(fixture().copy(hero = emptyList(), heroPending = true))
        var reports = 0
        composeRule.setContent { NovumTheme { HomeContent(
            feed = feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
            onContentReady = { reports++ },
        ) } }
        composeRule.onNodeWithText("推荐内容加载中").assertIsFocused()
        composeRule.runOnIdle { feed.value = feed.value.copy(heroPending = false) }
        composeRule.onNodeWithContentDescription("续播条目").assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, reports) }
    }

    @Test
    fun anEmptyHomeReportsAfterTheRetryControlHasFocus() {
        var reports = 0
        composeRule.setContent { NovumTheme { HomeContent(
            feed = fixture().copy(hero = emptyList(), resume = null),
            onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> }, onContentReady = { reports++ },
        ) } }
        composeRule.onNodeWithText("重试").assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, reports) }
    }

    private fun fixture() = HomeFeed(
        hero = listOf(HomeEntry("hero", "推荐条目")),
        resume = HomeRow(HOME_ROW_RESUME, listOf(HomeEntry("resume", "续播条目"))),
        nextUp = null, latest = emptyList(),
    )
}
