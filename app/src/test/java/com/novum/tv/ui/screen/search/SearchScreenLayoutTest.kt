package com.novum.tv.ui.screen.search

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.novum.tv.data.search.SearchHistoryStore
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaPage
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.preview.saveCurrentPagePreview
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumBrowseHeader
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native text and real controls at the TV design canvas, saved for visual review. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenLayoutTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun currentSearchResultsAndCategoryDialogAreRenderedFromProduction() {
        val repository = object : MediaRepository by NoopMediaRepository {
            override suspend fun items(parentId: String?, startIndex: Int, limit: Int, sortBy: String,
                ascending: Boolean, filters: String?, searchTerm: String?, includeItemTypes: String?): NovumResult<MediaPage> {
                val titles = listOf("星海来信", "星海归途", "星海之约", "星海漫游", "星海日记", "星海旅人")
                val items = titles.mapIndexed { index, title ->
                    MediaItem("preview-search-$index", title, "Movie", 2026 - index, 8.5f, null, "剧情 · 科幻")
                }
                return NovumResult.Success(MediaPage(items, items.size, hasMore = false))
            }
        }
        installTestSpeechRecognizer(composeRule.activity)
        showSearch(repository = repository, query = "星海")
        composeRule.mainClock.advanceTimeBy(800)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("星海来信").assertIsDisplayed()
        savePreview("current-search-results.png")
        composeRule.onNodeWithTag("search-category-button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("电影").assertIsDisplayed()
        savePreview("current-search-category.png")
    }

    @Test
    fun searchToolsShareOneRowBelowTheHeader() {
        showSearch()
        val input = composeRule.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val scope = composeRule.onNodeWithTag("search-category-button").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue("输入与范围是同一工具栏", kotlin.math.abs(input.center.y - scope.center.y) <= 2f)
        assertTrue("输入框给片名保留主要宽度", input.width > scope.width * 3)
        composeRule.onNodeWithText("电影").assertDoesNotExist()
        composeRule.onNodeWithText("剧集").assertDoesNotExist()
        composeRule.onNodeWithText("输入片名或剧名，停顿后自动搜索").assertDoesNotExist()
        savePreview("search-empty.png")
    }

    @Test
    fun recentSearchesUseReadableListRowsInsteadOfAnotherChipStrip() {
        showSearch(listOf("云初令", "钢铁侠2", "喜人奇妙夜"))
        composeRule.onNodeWithText("最近搜索").assertIsDisplayed()
        val first = composeRule.onNodeWithText("云初令").assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).fetchSemanticsNode().boundsInRoot
        val second = composeRule.onNodeWithText("钢铁侠2").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(first.left, second.left, 1f)
        assertTrue("搜索记录以列表纵向排列", second.top >= first.bottom)
        savePreview("search-history.png")
    }

    @Test
    fun optionalVoiceActionSharesTheToolbarAndHasARemotePathFromTheField() {
        installTestSpeechRecognizer(composeRule.activity)
        showSearch(listOf("云初令", "钢铁侠2", "喜人奇妙夜"))
        val input = composeRule.onNode(hasSetTextAction()).assertIsFocused().fetchSemanticsNode().boundsInRoot
        val voice = composeRule.onNodeWithTag("search-voice-button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val scope = composeRule.onNodeWithTag("search-category-button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(input.center.y, voice.center.y, 2f)
        assertEquals(voice.center.y, scope.center.y, 2f)
        assertTrue("语音按钮与输入、分类互不遮挡", input.right < voice.left && voice.right < scope.left)
        assertTrue("输入框仍有足够空间编辑片名", input.width >= 300f)
        composeRule.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.DirectionDown) }
        val focusedVoice = composeRule.onNodeWithTag("search-voice-button").assertIsFocused().fetchSemanticsNode().boundsInRoot
        assertTrue("聚焦语音按钮后仍不遮挡邻接控件", input.right < focusedVoice.left && focusedVoice.right < scope.left)
        composeRule.onNodeWithTag("search-voice-button").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag("search-category-button").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithTag("search-voice-button").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        savePreview("search-voice.png")
    }

    @Test
    @Config(qualifiers = "w640dp-h540dp-land-mdpi")
    fun enlargedTextWrapsVoiceAndScopeBelowTheFullWidthInput() {
        installTestSpeechRecognizer(composeRule.activity)
        showSearch(fontScale = 2f)
        val input = composeRule.onNode(hasSetTextAction()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val voice = composeRule.onNodeWithTag("search-voice-button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val scope = composeRule.onNodeWithTag("search-category-button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val viewport = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("大字号将工具行下移，保留输入宽度", input.bottom < voice.top && input.bottom < scope.top)
        assertTrue("大字号工具行完整留在视口内：视口=$viewport，输入=$input，语音=$voice，范围=$scope",
            voice.left >= viewport.left && scope.right <= viewport.right)
        composeRule.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("search-voice-button").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag("search-category-button").assertIsFocused()
        savePreview("search-voice-large-text.png")
    }

    private fun showSearch(terms: List<String> = emptyList(), fontScale: Float = 1f,
        repository: MediaRepository = NoopMediaRepository, query: String = "") {
        val dataStore = object : DataStore<Preferences> {
            override val data = MutableStateFlow<Preferences>(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        val history = SearchHistoryViewModel(SearchHistoryStore(dataStore))
        terms.asReversed().forEach(history::record)
        val grid = GridViewModel(repository)
        val navigation = NovumTabNavigationState().apply {
            active = true
            retainHeaderFocus = true
        }
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale), LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        navigation.selectedTabFocus.requestFocus()
                    }
                    Box(Modifier.fillMaxSize()) {
                        SearchScreen(onOpenDetail = {}, onBack = {}, viewModel = grid, historyViewModel = history,
                            initialQuery = query, modifier = Modifier.fillMaxSize().novumTabContentFocus())
                        NovumBrowseHeader(NovumNavTab.Search, {}, nativeFeaturesAvailable = true)
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("搜索").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
    }

    private fun savePreview(filename: String) {
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        composeRule.saveCurrentPagePreview(composeRule.activity, output)
    }
}
