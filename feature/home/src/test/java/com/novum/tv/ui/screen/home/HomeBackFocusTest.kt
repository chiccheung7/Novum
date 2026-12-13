package com.novum.tv.ui.screen.home

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import android.app.Activity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.platform.LocalContext
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.component.NovumToastHost
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.awaitCancellation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeBackFocusTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun favoriteAfterRefreshStillAppliesToTheTitleUnderTheRemote() {
        val original = HomeEntry("original", "原推荐", type = "Movie")
        var current = HomeFeed(listOf(original), null, nextUp = null, latest = emptyList())
        val writes = mutableListOf<Pair<String, Boolean>>()
        val vm = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed() = NovumResult.Success(current)
            override suspend fun setFavorite(itemId: String, favorite: Boolean): NovumResult<Boolean> {
                writes += itemId to favorite
                return NovumResult.Success(favorite)
            }
        }, NoopAuthRepository)
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme { HomeScreen({}, {}, { _, _ -> }, viewModel = vm) }
            }
        }
        composeRule.onNodeWithContentDescription("加入收藏").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle {
            current = current.copy(hero = listOf(original.copy(id = "new", title = "新推荐")))
            vm.refresh()
        }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("加入收藏").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("取消收藏").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("加入收藏").assertIsFocused()
        composeRule.runOnIdle { assertEquals(listOf("original" to true, "original" to false), writes) }
    }

    @Test
    fun emptyFeedCanBeRetriedAndFocusReachesNewContent() {
        var current = HomeFeed(emptyList(), null, nextUp = null, latest = emptyList())
        val vm = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed() = NovumResult.Success(current)
        }, NoopAuthRepository)
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme { HomeScreen({}, {}, { _, _ -> }, viewModel = vm) }
            }
        }
        composeRule.onNodeWithText("这里还没有内容").assertIsDisplayed()
        composeRule.runOnIdle { current = current.copy(hero = listOf(HomeEntry("movie", "新推荐"))) }
        composeRule.onNodeWithText("重试").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.onNodeWithText("新推荐").assertIsDisplayed()
    }

    @Test
    fun backWhileHomeIsLoadingFinishesWithoutShowingAnotherExitLayer() {
        val viewModel = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed(): NovumResult<HomeFeed> = awaitCancellation()
        }, NoopAuthRepository)
        val toast = NovumToastController()
        lateinit var backDispatcher: OnBackPressedDispatcher
        lateinit var activity: Activity
        composeRule.setContent {
            val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
            val context = LocalContext.current
            SideEffect {
                backDispatcher = owner.onBackPressedDispatcher
                activity = context as Activity
            }
            CompositionLocalProvider(LocalNovumToast provides toast) {
                NovumTheme {
                    HomeScreen({}, {}, { _, _ -> }, viewModel = viewModel)
                }
            }
        }
        composeRule.runOnIdle { backDispatcher.onBackPressed() }
        assertTrue("Loading home must finish instead of exposing a second exit gate", activity.isFinishing)
    }

    @Test
    fun backReturnsToTheVisiblePlayActionAfterASilentEmptyPoolResult() {
        val initial = HomeFeed(
            hero = listOf(HomeEntry("h1", "原推荐", type = "Movie")),
            resume = null,
            nextUp = null,
            latest = emptyList(),
        )
        var current = initial
        val viewModel = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed() = NovumResult.Success(current)
        }, NoopAuthRepository)
        val toast = NovumToastController()
        lateinit var backDispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
            SideEffect { backDispatcher = owner.onBackPressedDispatcher }
            CompositionLocalProvider(LocalNovumToast provides toast) {
                NovumTheme {
                    HomeScreen(
                        onOpenDetail = {}, onPlay = {},
                        onOpenLibrary = { _, _ -> }, viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle {
            current = initial.copy(hero = emptyList())
            viewModel.refresh()
        }
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
        composeRule.onNodeWithText("详情").assertIsFocused()
        composeRule.onNodeWithText("换一批").assertDoesNotExist()

        composeRule.runOnIdle { backDispatcher.onBackPressed() }
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.onNodeWithText("原推荐").assertIsDisplayed()
    }

    @Test
    fun returningToHomeRefreshesTheFeedWithoutShowingAToast() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
            override val lifecycle: Lifecycle get() = registry
        }
        var title = "原推荐"
        var calls = 0
        val viewModel = HomeViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun feed(): NovumResult<HomeFeed> {
                calls++
                return NovumResult.Success(HomeFeed(
                    hero = listOf(HomeEntry("h1", title, type = "Movie")),
                    resume = null, nextUp = null, latest = emptyList(),
                ))
            }
        }, NoopAuthRepository)
        val toast = NovumToastController()
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalNovumToast provides toast) {
                NovumTheme {
                    HomeScreen({}, {}, { _, _ -> }, viewModel = viewModel)
                    NovumToastHost(toast)
                }
            }
        }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
        val beforeReturn = calls
        composeRule.runOnIdle {
            owner.registry.currentState = Lifecycle.State.STARTED
            title = "返回时更新的作品资料"
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("返回时更新的作品资料").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(beforeReturn + 1, calls)
            assertNull("Refreshing home must not publish a completion toast", toast.current.value)
        }
        composeRule.onNodeWithText("推荐已更新").assertDoesNotExist()
        composeRule.onNodeWithText("换一批").assertDoesNotExist()
    }
}
