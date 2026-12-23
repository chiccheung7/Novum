package com.novum.tv.ui.screen.grid

import android.app.Application
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class GridScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun emptyLibraryKeepsItsNameAndOffersAFocusedWayBack() {
        var returns = 0
        val model = GridViewModel(NoopMediaRepository)
        compose.setContent { NovumTheme { GridScreen("lib", "华语电影", {}, { returns++ }, viewModel = model) } }
        compose.onNodeWithText("华语电影").assertIsDisplayed()
        compose.onNodeWithText("返回媒体库").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1, returns)
    }

    @Test fun pageFailureLeavesTheCardFocusedAndDpadRetryReturnsToThatCard() {
        val offsets = mutableListOf<Int>()
        val failPage = CompletableDeferred<Unit>()
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun items(
                parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
                filters: String?, searchTerm: String?, includeItemTypes: String?,
            ): NovumResult<MediaPage> {
                offsets += startIndex
                if (offsets.size == 2) {
                    failPage.await()
                    return NovumResult.Failure(NovumError.NotFound())
                }
                val cards = (startIndex until minOf(4, startIndex + 3)).map {
                    MediaItem("$it", "作品 $it", "Movie", null, null, null, null)
                }
                return NovumResult.Success(MediaPage(cards, total = 4))
            }
        }
        val model = GridViewModel(repository)
        compose.setContent { NovumTheme { GridScreen("lib", "电影", {}, {}, viewModel = model) } }
        compose.onNodeWithContentDescription("作品 0").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("作品 1").assertIsFocused()
        compose.runOnIdle { failPage.complete(Unit) }
        compose.onNodeWithText("下一页加载失败", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("作品 1").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("下一页加载失败", substring = true).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithContentDescription("作品 1").assertIsFocused()
        compose.onNodeWithContentDescription("作品 3").assertIsDisplayed()
        compose.onNodeWithText("下一页加载失败", substring = true).assertDoesNotExist()
        assertEquals(listOf(0, 3, 3), offsets)
    }
}
