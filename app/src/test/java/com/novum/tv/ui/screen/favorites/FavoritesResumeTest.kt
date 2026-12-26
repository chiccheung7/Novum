package com.novum.tv.ui.screen.favorites

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Text
import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class FavoritesResumeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun firstNavigationResumeKeepsItsInitialRequestAndReturningRefreshesRemovedFavorites() {
        var calls = 0
        val firstResponse = CompletableDeferred<NovumResult<MediaPage>>()
        var remaining = List(90) { item(it.toString()) }
        val refresh = CompletableDeferred<Unit>()
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun items(
                parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
                filters: String?, searchTerm: String?, includeItemTypes: String?,
            ): NovumResult<MediaPage> {
                calls++
                if (calls == 1) return firstResponse.await()
                if (startIndex == 0) refresh.await()
                return NovumResult.Success(MediaPage(remaining.drop(startIndex).take(limit), remaining.size))
            }
        }
        val model = GridViewModel(repository)
        lateinit var navigation: NavHostController
        compose.setContent {
            NovumTheme {
                navigation = rememberNavController()
                NavHost(navigation, startDestination = "home", modifier = Modifier.fillMaxSize()) {
                    composable("home") { NovumButton({ navigation.navigate("favorites") }) { Text("打开收藏") } }
                    composable("favorites") {
                        FavoritesScreen(onOpenDetail = { navigation.navigate("detail") },
                            onBack = { navigation.popBackStack() }, viewModel = model)
                    }
                    composable("detail") { Text("作品详情") }
                }
            }
        }
        compose.onNodeWithText("打开收藏").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals("First resume must share the in-flight initial request", 1, calls) }
        compose.runOnIdle { firstResponse.complete(NovumResult.Success(MediaPage(remaining.take(60), remaining.size))) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(55)
        compose.runOnIdle { assertEquals(2, calls) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(70)
        compose.onNodeWithContentDescription("作品 70").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("作品详情").assertIsDisplayed()
        compose.runOnIdle { remaining = remaining.filterNot { it.id == "70" }; navigation.popBackStack() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("作品 70").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { refresh.complete(Unit) }
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("作品 70").assertDoesNotExist()
        compose.onNodeWithContentDescription("作品 71").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertEquals("Returning from the second page refreshes once", 3, calls) }
    }

    private fun item(id: String) = MediaItem(id, "作品 $id", "Movie", null, null, null, null)
}
