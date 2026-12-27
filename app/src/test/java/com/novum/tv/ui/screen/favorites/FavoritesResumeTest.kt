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
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Text
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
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
    fun firstResumeSharesLoadingAndLaterResumesKeepFocusAcrossBackgroundAndRemoval() {
        var calls = 0
        val firstResponse = CompletableDeferred<NovumResult<MediaPage>>()
        var remaining = List(90) { item(it.toString()) }
        val refresh = CompletableDeferred<Unit>()
        val model = favoritesModel { startIndex, limit ->
            calls++
            if (calls == 1) return@favoritesModel firstResponse.await()
            if (startIndex == 0 && remaining.none { it.id == "70" }) refresh.await()
            remaining.page(startIndex, limit)
        }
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
        // No detail has been opened, so only the grid's focused card identifies the page.
        resumeFromBackground()
        compose.runOnIdle { assertEquals("Background return refreshes once", 3, calls) }
        compose.onNodeWithContentDescription("作品 70").assertIsFocused().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("作品详情").assertIsDisplayed()
        compose.runOnIdle { remaining = remaining.filterNot { it.id == "70" }; navigation.popBackStack() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("作品 70").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { refresh.complete(Unit) }
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("作品 70").assertDoesNotExist()
        compose.onNodeWithContentDescription("作品 71").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertEquals("Returning from the second page refreshes once", 4, calls) }
    }

    @Test
    fun backgroundInsertionKeepsTheFocusedPosterWhileItMovesOntoTheNextPage() {
        val calls = mutableListOf<Int>()
        val secondPage = CompletableDeferred<Unit>()
        var cards = List(150) { item(it.toString()) }
        val model = favoritesModel { startIndex, limit ->
            calls += startIndex
            if (startIndex == 60 && cards.first().id == "new") secondPage.await()
            cards.page(startIndex, limit)
        }
        compose.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(59)
        val poster = compose.onNodeWithContentDescription("作品 59")
        poster.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(0, 60), calls) }

        resumeFromBackground { cards = listOf(item("new")) + cards }
        compose.mainClock.advanceTimeBy(700)
        poster.assertIsFocused().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(0, 60, 0, 60), calls)
            assertEquals(150, model.totalCount.value)
            secondPage.complete(Unit)
        }
        compose.mainClock.advanceTimeBy(700)
        poster.assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertEquals(151, model.totalCount.value) }
    }

    @Test
    fun backgroundRemovalReplacesTheFocusedPosterWithoutTakingFocusFromSorting() {
        var remaining = List(90) { item(it.toString()) }
        val model = favoritesModel { startIndex, limit -> remaining.page(startIndex, limit) }
        compose.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
        fun removeWhileAway(id: String) {
            resumeFromBackground { remaining = remaining.filterNot { it.id == id } }
            compose.mainClock.advanceTimeBy(700)
            compose.onNodeWithContentDescription("作品 $id").assertDoesNotExist()
        }

        compose.onNodeWithContentDescription("作品 0").assertIsFocused()
        val sort = compose.onNodeWithText("片名", substring = true)
        sort.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        removeWhileAway("0")
        compose.onNodeWithContentDescription("作品 1").assertIsDisplayed()
        sort.assertIsFocused()

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(55)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(69)
        compose.onNodeWithContentDescription("作品 70").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().assertIsDisplayed()
        removeWhileAway("70")
        compose.onNodeWithContentDescription("作品 71").assertIsFocused().assertIsDisplayed()
        sort.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        removeWhileAway("71")
        sort.assertIsFocused()
    }

    @Test
    fun unchangedRefreshRestartsInterruptedPagingOnceAndLeavesFailuresForManualRetry() {
        val calls = mutableListOf<Int>()
        val cards = List(90) { item(it.toString()) }
        val model = favoritesModel { startIndex, limit ->
            calls += startIndex
            if (startIndex == 60) when (calls.count { it == 60 }) {
                1 -> awaitCancellation()
                2 -> return@favoritesModel NovumResult.Failure(NovumError.Network())
            }
            cards.page(startIndex, limit)
        }
        compose.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(55)
        compose.onNodeWithContentDescription("作品 55").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        compose.runOnIdle { assertEquals(listOf(0, 60), calls) }

        for (expected in listOf(listOf(0, 60, 0, 60), listOf(0, 60, 0, 60, 0))) {
            resumeFromBackground()
            compose.runOnIdle {
                assertEquals(expected, calls)
                assertEquals(true, model.loadMoreFailed.value)
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.onNodeWithText("下一页加载失败，按确定重试").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(0, 60, 0, 60, 0, 60), calls) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(70)
        compose.onNodeWithContentDescription("作品 70").assertIsDisplayed()
    }

    @Test
    fun leavingTheBottomDuringRefreshDoesNotRequestAnExtraPage() {
        val calls = mutableListOf<Int>()
        val refresh = CompletableDeferred<Unit>()
        val cards = List(90) { item(it.toString()) }
        val model = favoritesModel { startIndex, limit ->
            calls += startIndex
            if (calls.size == 2) refresh.await()
            cards.page(startIndex, limit)
        }
        compose.setContent { NovumTheme { FavoritesScreen({}, {}, viewModel = model) } }
        compose.onNodeWithContentDescription("作品 0").assertIsFocused()
        resumeFromBackground()
        val grid = compose.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(55)
        grid.performScrollToIndex(0)
        compose.runOnIdle { refresh.complete(Unit) }
        compose.runOnIdle { assertEquals(listOf(0, 0), calls) }
        grid.performScrollToIndex(55)
        compose.runOnIdle { assertEquals(listOf(0, 0, 60), calls) }
    }

    private fun resumeFromBackground(whileAway: () -> Unit = {}) {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        whileAway()
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun favoritesModel(fetch: suspend (Int, Int) -> NovumResult<MediaPage>) =
        GridViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun items(
                parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
                filters: String?, searchTerm: String?, includeItemTypes: String?,
            ) = fetch(startIndex, limit)
        })

    private fun List<MediaItem>.page(startIndex: Int, limit: Int) =
        NovumResult.Success(MediaPage(drop(startIndex).take(limit), size))

    private fun item(id: String) = MediaItem(id, "作品 $id", "Movie", null, null, null, null)
}
