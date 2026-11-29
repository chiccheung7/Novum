package com.novum.tv.ui.screen.home

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class HomeBackFocusTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun backReturnsToTheVisiblePlayActionAfterAnExplicitEmptyPoolResult() {
        val initial = HomeFeed(
            hero = listOf(HomeEntry("h1", "原推荐", type = "Movie")),
            resume = null,
            nextUp = null,
            latest = emptyList(),
        )
        val viewModel = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed() = NovumResult.Success(initial)
            override suspend fun refreshHero() = NovumResult.Success(initial.copy(hero = emptyList()))
        }, NoopAuthRepository)
        val toast = NovumToastController()
        lateinit var backDispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
            SideEffect { backDispatcher = owner.onBackPressedDispatcher }
            CompositionLocalProvider(LocalNovumToast provides toast) {
                NovumTheme {
                    HomeScreen(
                        onOpenDetail = {}, onPlay = {}, onNavigateTab = {},
                        onOpenLibrary = { _, _ -> }, viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.onNodeWithText("换一批")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("暂无可推荐的新内容").assertIsDisplayed()
        composeRule.onNodeWithText("换一批").assertIsFocused()

        composeRule.runOnIdle { backDispatcher.onBackPressed() }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
    }
}
