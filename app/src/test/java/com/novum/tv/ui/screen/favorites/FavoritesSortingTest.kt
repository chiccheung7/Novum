package com.novum.tv.ui.screen.favorites

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class FavoritesSortingTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun unsupportedFavoriteSortingHasNoMisleadingControls() {
        showFavorites(false)
        composeRule.onNodeWithText("片名", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("年份", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("评分", substring = true).assertDoesNotExist()
    }

    @Test fun supportedFavoriteSortingRetainsControls() {
        showFavorites(true)
        composeRule.onNodeWithText("片名", substring = true).assertExists()
        composeRule.onNodeWithText("年份", substring = true).assertExists()
        composeRule.onNodeWithText("评分", substring = true).assertExists()
    }

    @Test fun sortingKeepsItsControlFocusedAndTheRootTabCanReenterBeforeAndAfterLoading() {
        val sortedResponse = CompletableDeferred<Unit>()
        var sortingStarted = false
        val repository = object : MediaRepository by NoopMediaRepository {
            override fun supportsFavoriteSorting(): Boolean = true
            override suspend fun items(
                parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
                filters: String?, searchTerm: String?, includeItemTypes: String?,
            ): NovumResult<MediaPage> {
                if (sortBy == "SortName") {
                    sortingStarted = true
                    sortedResponse.await()
                }
                return NovumResult.Success(MediaPage(
                    List(6) { MediaItem("$it", "收藏作品 $it", "Movie", 2026, null, null, "2026") },
                    total = 6,
                ))
            }
        }
        val model = GridViewModel(repository)
        val navigation = NovumTabNavigationState().apply { active = true; retainHeaderFocus = true }
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        navigation.selectedTabFocus.requestFocus()
                    }
                    Box(Modifier.fillMaxSize()) {
                        FavoritesScreen({}, {}, modifier = Modifier.novumTabContentFocus(), viewModel = model)
                        NovumTopBar(
                            current = NovumNavTab.Favorites,
                            onNavigateTab = {},
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                            showWatchParty = true,
                            modifier = Modifier.padding(
                                horizontal = NovumDimens.SafeHorizontal,
                                vertical = NovumDimens.SafeVertical,
                            ),
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("收藏作品 0").assertIsFocused()
        composeRule.onNodeWithText("片名", substring = true)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertTrue(sortingStarted) }
        composeRule.onNodeWithText("片名", substring = true).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("片名", substring = true).assertIsFocused()

        composeRule.runOnIdle { sortedResponse.complete(Unit) }
        composeRule.onNodeWithContentDescription("收藏作品 0").assertIsDisplayed()
        composeRule.onNodeWithText("片名", substring = true).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("片名", substring = true).assertIsFocused()
    }

    private fun showFavorites(supported: Boolean) {
        val repository = object : MediaRepository by NoopMediaRepository {
            override fun supportsFavoriteSorting(): Boolean = supported
        }
        val model = GridViewModel(repository)
        composeRule.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
    }
}
