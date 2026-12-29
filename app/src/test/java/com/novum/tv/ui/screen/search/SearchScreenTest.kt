package com.novum.tv.ui.screen.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.compose.ui.input.key.Key
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.PersonRef
import com.novum.tv.data.search.SearchHistoryStore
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class SearchScreenTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun automaticSearchPreservesInputAndCategoryFocusButImeCanRepeatTheQuery() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        enterQueryAndWait()
        composeRule.onAllNodesWithText("人物").assertCountEquals(0)
        composeRule.runOnIdle { assertEquals(0, repository.personCalls) }
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, repository.itemCalls) }

        composeRule.onNode(hasSetTextAction()).performImeAction()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals("IME 可强制重复相同关键词", 2, repository.itemCalls) }

        openCategoryDialog()
        composeRule.onNode(hasText("全部") and hasAnyAncestor(isDialog())).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("电影").assertIsFocused()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("电影").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("明确选择分类无需等输入防抖", 3, repository.itemCalls)
        }
        composeRule.mainClock.autoAdvance = true
        awaitDebouncedSearch()
        composeRule.onNodeWithTag("search-category-button").assertIsFocused()
        composeRule.runOnIdle { assertEquals(3, repository.itemCalls) }
    }

    @Test
    fun selectingAnAutomaticSearchResultRecordsTheQueryAndShowsItAfterClearingInput() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        val opened = mutableListOf<String>()
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = { opened += it }, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        composeRule.onAllNodesWithText("最近搜索").assertCountEquals(0)
        composeRule.onNode(hasSetTextAction()).performTextInput("  测试  ")
        awaitDebouncedSearch()
        composeRule.runOnIdle {
            assertTrue("仅输入并自动查询不能记录未确认的关键词", history.recentSearches.value.isEmpty())
        }

        composeRule.onNodeWithContentDescription("条目 0")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(listOf("item-0"), opened)
            assertEquals(listOf("测试"), history.recentSearches.value)
        }

        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("最近搜索").assertIsDisplayed()
        composeRule.onNodeWithText("测试").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        awaitDebouncedSearch()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals("清空后重选相同历史词应重新查询一次", 2, repository.itemCalls) }
    }

    @Test
    fun choosingHistorySearchesImmediatelyInTheCurrentCategoryAndStartsAtPageOne() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        var saved: Pair<String, SearchCategory>? = null
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                    initialCategory = SearchCategory.Movie,
                    onSearchStateChanged = { query, category -> saved = query to category })
            }
        }
        composeRule.onNode(hasSetTextAction()).performTextInput("测试")
        composeRule.onNode(hasSetTextAction()).performImeAction()
        composeRule.runOnIdle { grid.loadMore() }
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNodeWithText("测试").assertIsDisplayed()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("测试").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("测试" to SearchCategory.Movie, saved)
            assertEquals(listOf(0, 60, 0), repository.starts)
            assertEquals("测试" to "Movie", repository.searches.last())
        }
        composeRule.mainClock.autoAdvance = true
        awaitDebouncedSearch()
        composeRule.onNodeWithContentDescription("搜索范围：电影").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("测试")
        composeRule.runOnIdle { assertEquals(3, repository.itemCalls) }
    }

    @Test
    fun clearingAndRefillingTheSameQueryInOneFrameCancelsPagingAndRestartsAtPageOne() {
        var cancelled = false
        val repository = SearchScreenRepository { start ->
            if (start == 60) {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    // A late second page can still return data after cancellation.
                    cancelled = true
                }
            }
        }
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        enterQueryAndWait()
        composeRule.runOnIdle { grid.loadMore() }
        composeRule.runOnIdle { assertEquals(listOf(0, 60), repository.starts) }

        composeRule.mainClock.autoAdvance = false
        composeRule.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) { setText ->
            setText(AnnotatedString(""))
            setText(AnnotatedString("测试"))
        }
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.onNode(hasSetTextAction()).assertTextEquals("测试").assertIsFocused()
        composeRule.onAllNodesWithContentDescription("条目 0").assertCountEquals(0)
        composeRule.runOnIdle {
            assertTrue(cancelled)
            assertEquals(UiState.Loading, grid.state.value)
            assertEquals(listOf(0, 60), repository.starts)
        }

        composeRule.mainClock.autoAdvance = true
        awaitDebouncedSearch()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(listOf(0, 60, 0), repository.starts)
            assertEquals(60, (grid.state.value as UiState.Success).data.size)
            assertTrue(history.recentSearches.value.isEmpty())
        }
    }

    @Test
    fun immediateImeSubmissionAfterRefillingTheSameQueryRunsOnceWithTheSelectedCategory() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        composeRule.setContent {
            NovumTheme {
                SearchScreen(
                    onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                    initialCategory = SearchCategory.Movie,
                )
            }
        }
        enterQueryAndWait()
        val config = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode().config
        val setText = checkNotNull(config[SemanticsActions.SetText].action)
        val submit = checkNotNull(config[SemanticsActions.OnImeAction].action)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            setText(AnnotatedString(""))
            setText(AnnotatedString("测试"))
            submit()
        }
        composeRule.runOnIdle { assertEquals(2, repository.itemCalls) }
        composeRule.mainClock.autoAdvance = true
        awaitDebouncedSearch()
        composeRule.runOnIdle {
            assertEquals(listOf("测试" to "Movie", "测试" to "Movie"), repository.searches)
            assertEquals(listOf("测试"), history.recentSearches.value)
        }
    }

    @Test
    fun clearingAndLeavingInOneFrameDiscardsThePreviousResults() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        val visible = mutableStateOf(true)
        composeRule.setContent {
            if (visible.value) NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        enterQueryAndWait()
        composeRule.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) { setText ->
            setText(AnnotatedString("   "))
            visible.value = false
        }
        composeRule.runOnIdle {
            assertEquals(UiState.Loading, grid.state.value)
            assertEquals(0, grid.totalCount.value)
            grid.loadMore()
        }
        composeRule.runOnIdle { assertEquals(listOf(0), repository.starts) }
    }

    @Test
    fun previousResultsAreNotActionableWhileTheNextQueryIsDebouncing() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        var latestInput = ""
        composeRule.setContent {
            NovumTheme {
                SearchScreen(
                    onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                    onSearchStateChanged = { value, _ -> latestInput = value },
                )
            }
        }
        enterQueryAndWait()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        val searchInput = composeRule.onNode(hasSetTextAction())
        searchInput.performTextInput("追加")
        composeRule.runOnIdle {
            assertEquals("测试追加", latestInput)
            assertEquals("Still inside the next-query debounce window", 1, repository.itemCalls)
        }
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.waitForIdle()

        composeRule.onNode(hasSetTextAction()).assertTextEquals("测试追加")
        composeRule.onAllNodesWithContentDescription("条目 0").assertCountEquals(0)
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.runOnIdle { assertEquals(1, repository.itemCalls) }

        composeRule.mainClock.autoAdvance = true
        awaitDebouncedSearch()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(2, repository.itemCalls)
            assertEquals("测试追加", repository.searches.last().first)
        }
    }

    @Test
    fun returningToSavedSearchKeepsLoadedPagesAndGridPosition() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        val visible = mutableStateOf(true)
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            if (visible.value) {
                saved.SaveableStateProvider("search") {
                    NovumTheme {
                        SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
                    }
                }
            }
        }
        enterQueryAndWait()
        composeRule.runOnIdle { grid.loadMore() }
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(90)
        composeRule.onNodeWithContentDescription("条目 90")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()

        composeRule.runOnIdle { visible.value = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible.value = true }
        awaitDebouncedSearch()

        composeRule.onNodeWithContentDescription("条目 90").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("返回不能重新查询第一页", 2, repository.itemCalls)
            assertEquals(120, (grid.state.value as UiState.Success).data.size)
            assertEquals("搜索不调用服务器不支持的人物接口", 0, repository.personCalls)
        }
    }

    @Test
    fun restoredQueryWithNewViewModelsStillLoadsResults() {
        val repository = SearchScreenRepository()
        val grid = mutableStateOf(GridViewModel(repository))
        val history = historyViewModel()
        val visible = mutableStateOf(true)
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            if (visible.value) {
                saved.SaveableStateProvider("search") {
                    NovumTheme {
                        SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid.value, historyViewModel = history)
                    }
                }
            }
        }
        enterQueryAndWait()
        composeRule.runOnIdle { visible.value = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            grid.value = GridViewModel(repository)
            visible.value = true
        }
        awaitDebouncedSearch()

        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertTrue(grid.value.state.value is UiState.Success)
            assertEquals("新 VM 不能因恢复的查询状态而跳过请求", 2, repository.itemCalls)
            assertEquals(0, repository.personCalls)
        }
    }

    @Test
    fun leavingSearchKeepsQueryAndCategoryButReloadsResultsOnReturn() {
        val repository = SearchScreenRepository()
        val grid = mutableStateOf(GridViewModel(repository))
        val history = historyViewModel()
        val visible = mutableStateOf(true)
        val retainedQuery = mutableStateOf("")
        val retainedCategory = mutableStateOf(SearchCategory.All)
        composeRule.setContent {
            if (visible.value) {
                NovumTheme {
                    SearchScreen(
                        onBack = {},
                        onOpenDetail = {},
                        viewModel = grid.value,
                        historyViewModel = history,
                        initialQuery = retainedQuery.value,
                        initialCategory = retainedCategory.value,
                        onSearchStateChanged = { query, category ->
                            retainedQuery.value = query
                            retainedCategory.value = category
                        },
                    )
                }
            }
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("测试")
        awaitDebouncedSearch()
        openCategoryDialog()
        composeRule.onNodeWithText("电影").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("测试", retainedQuery.value)
            assertEquals(SearchCategory.Movie, retainedCategory.value)
            assertEquals(2, repository.itemCalls)
        }

        composeRule.runOnIdle { visible.value = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            grid.value = GridViewModel(repository)
            visible.value = true
        }
        awaitDebouncedSearch()

        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("搜索范围：电影").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("返回搜索页会用保留的条件重新发起请求", 3, repository.itemCalls)
            assertEquals("测试" to "Movie", repository.searches.last())
        }
    }

    @Test
    fun backFromCategoryDialogKeepsTheSearchAndRestoresItsOriginatingControl() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        var backCount = 0
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = { backCount++ }, viewModel = grid, historyViewModel = history)
            }
        }
        enterQueryAndWait()
        openCategoryDialog()
        composeRule.onNode(hasText("全部") and hasAnyAncestor(isDialog())).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("电影").assertIsFocused()
        // Android's dialog window owns Back; it must dismiss only the scope picker.
        composeRule.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithTag("search-category-button").assertIsFocused()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("测试")
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, backCount)
            assertEquals(1, repository.itemCalls)
        }
    }

    @Test
    fun clearingHistoryReturnsFocusToTheInputBeforeTheListDisappears() {
        val grid = GridViewModel(SearchScreenRepository())
        val history = historyViewModel()
        history.record("测试")
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        composeRule.onNodeWithText("测试").assertIsDisplayed()
        composeRule.onNodeWithText("清除").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("最近搜索").assertDoesNotExist()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.runOnIdle { assertTrue(history.recentSearches.value.isEmpty()) }
    }

    @Test
    fun downFromAnEmptySearchReachesTheScopeControlWithoutOpeningTheKeyboard() {
        val grid = GridViewModel(SearchScreenRepository())
        val history = historyViewModel()
        composeRule.setContent {
            NovumTheme {
                SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history)
            }
        }
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("search-category-button").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNode(hasText("全部") and hasAnyAncestor(isDialog())).assertIsFocused()
    }

    @Test
    fun submittedSearchCanReturnFromTheSelectedTabWithDownAndCenter() {
        val repository = SearchScreenRepository()
        val grid = GridViewModel(repository)
        val history = historyViewModel()
        val navigation = NovumTabNavigationState().apply { active = true; retainHeaderFocus = true }
        val navigated = mutableListOf<NovumNavTab>()
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        navigation.selectedTabFocus.requestFocus()
                    }
                    Box(Modifier.fillMaxSize()) {
                        SearchScreen(
                            modifier = Modifier.novumTabContentFocus(),
                            onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                        )
                        NovumTopBar(
                            current = NovumNavTab.Search,
                            onNavigateTab = { navigated += it },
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
        composeRule.onNodeWithContentDescription("搜索").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        enterQueryAndWait()
        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed()
        listOf(Key.DirectionDown, Key.DirectionCenter).forEach { enterKey ->
            composeRule.onNode(hasSetTextAction()).assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.onNodeWithContentDescription("搜索").assertIsFocused()
                .performKeyInput { pressKey(enterKey) }
            composeRule.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("测试")
        }
        composeRule.runOnIdle {
            assertTrue(navigated.all { it == NovumNavTab.Search })
            assertEquals("进入内容不能重复查询", 1, repository.itemCalls)
        }
    }

    private fun openCategoryDialog() {
        composeRule.onNodeWithTag("search-category-button")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNode(isDialog()).assertExists()
    }

    private fun enterQueryAndWait() {
        composeRule.onNode(hasSetTextAction()).performTextInput("测试")
        awaitDebouncedSearch()
    }

    private fun awaitDebouncedSearch() {
        // 先完成状态变更对应的重组，让 LaunchedEffect 开始500ms防抖，再推进时钟。
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
    }

    private fun historyViewModel(): SearchHistoryViewModel {
        val dataStore = object : DataStore<Preferences> {
            override val data = MutableStateFlow<Preferences>(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        return SearchHistoryViewModel(SearchHistoryStore(dataStore))
    }
}

private class SearchScreenRepository(
    private val beforeResponse: suspend (Int) -> Unit = {},
) : MediaRepository by NoopMediaRepository {
    val starts = mutableListOf<Int>()
    val itemCalls get() = starts.size
    var personCalls = 0
    val searches = mutableListOf<Pair<String?, String?>>()

    override suspend fun items(
        parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
        filters: String?, searchTerm: String?, includeItemTypes: String?,
    ): NovumResult<MediaPage> {
        starts += startIndex
        searches += searchTerm to includeItemTypes
        beforeResponse(startIndex)
        return NovumResult.Success(
            MediaPage(
                (startIndex until (startIndex + limit).coerceAtMost(120)).map { index ->
                    MediaItem("item-$index", "条目 $index", "Movie", 2026, null, null, "2026")
                },
                total = 120,
            ),
        )
    }

    override suspend fun searchPersons(query: String, limit: Int): List<PersonRef> {
        personCalls++
        return emptyList()
    }
}
