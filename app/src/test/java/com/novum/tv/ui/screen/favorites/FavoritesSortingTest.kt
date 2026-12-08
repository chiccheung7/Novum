package com.novum.tv.ui.screen.favorites

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumTheme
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

    private fun showFavorites(supported: Boolean) {
        val repository = object : MediaRepository by NoopMediaRepository {
            override fun supportsFavoriteSorting(): Boolean = supported
        }
        val model = GridViewModel(repository)
        composeRule.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
    }
}
