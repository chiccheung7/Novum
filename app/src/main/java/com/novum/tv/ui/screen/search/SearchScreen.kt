package com.novum.tv.ui.screen.search

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.tv.material3.Text
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumOptionListDialog
import com.novum.tv.ui.component.NovumSkeletonPosterGrid
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.component.NovumTextField
import com.novum.tv.ui.component.PosterGrid
import com.novum.tv.ui.component.novumButtonBorder
import com.novum.tv.ui.component.novumButtonColors
import com.novum.tv.ui.component.novumListItemBorder
import com.novum.tv.ui.component.novumListItemColors
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.screen.grid.GridSource
import com.novum.tv.ui.screen.grid.GridViewModel
import com.novum.tv.ui.screen.grid.SearchType
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.delay

/** 输入防抖时长：停顿即搜，无需确认按钮。 */
private const val SEARCH_DEBOUNCE_MS = 500L

enum class SearchCategory(val labelRes: Int) {
    All(R.string.search_category_all),
    Movie(R.string.search_category_movies),
    Series(R.string.search_category_series),
}

/**
 * 搜索页：影片分类筛选、最近搜索，以及可通过遥控器浏览的结果。
 *
 * @param initialQuery 上次离开搜索页时保留的关键词。
 * @param initialCategory 上次离开搜索页时保留的分类。
 * @param onSearchStateChanged 将关键词和分类交给页面宿主保存。
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    onOpenDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: GridViewModel = hiltViewModel(),
    historyViewModel: SearchHistoryViewModel = hiltViewModel(),
    initialQuery: String = "",
    initialCategory: SearchCategory = SearchCategory.All,
    onSearchStateChanged: (query: String, category: SearchCategory) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var clearCount by remember { mutableIntStateOf(0) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var searchedQuery by rememberSaveable { mutableStateOf("") }
    var searchedCategory by rememberSaveable { mutableStateOf(SearchCategory.All) }
    var category by rememberSaveable { mutableStateOf(initialCategory) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val loadMoreFailed by viewModel.loadMoreFailed.collectAsStateWithLifecycle()
    val recentSearches by historyViewModel.recentSearches.collectAsStateWithLifecycle()
    val inputFocus = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    val voiceFocus = remember { FocusRequester() }
    var categoryDialogOpen by remember { mutableStateOf(false) }
    var categoryReturnFocus by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current
    val windowInfo = LocalWindowInfo.current
    var voiceAvailable by remember(context) { mutableStateOf(isSpeechSearchAvailable(context)) }
    var voiceInProgress by rememberSaveable { mutableStateOf(false) }
    var voiceMessage by remember { mutableStateOf<Int?>(null) }
    // 1 returns to the editable field; 2 returns to the originating voice action.
    var voiceReturnFocus by rememberSaveable { mutableIntStateOf(0) }
    val voiceLauncher = rememberLauncherForActivityResult(remember { SpeechSearchContract() }) { result ->
        voiceInProgress = false
        when (result) {
            is SpeechSearchResult.Recognized -> {
                query = result.query
                onSearchStateChanged(result.query, category)
                voiceMessage = null
                voiceReturnFocus = 1
            }
            SpeechSearchResult.Cancelled -> voiceReturnFocus = 2
            SpeechSearchResult.Empty -> {
                voiceMessage = R.string.search_voice_empty
                voiceReturnFocus = 2
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // A provider can be installed or removed while this page is in the back stack.
        voiceAvailable = isSpeechSearchAvailable(context)
        // Activity results normally arrive before Resume. Some TV providers return
        // without delivering one; do not leave a restored action permanently disabled.
        if (voiceInProgress) {
            voiceInProgress = false
            voiceReturnFocus = 2
        }
    }
    LaunchedEffect(voiceReturnFocus, windowInfo.isWindowFocused) {
        if (voiceReturnFocus == 0 || !windowInfo.isWindowFocused) return@LaunchedEffect
        val target = if (voiceReturnFocus == 2 && voiceAvailable) voiceFocus else inputFocus
        repeat(4) {
            inputMode.requestInputMode(InputMode.Keyboard)
            withFrameNanos { }
            if (runCatching { target.requestFocus() }.getOrDefault(false)) {
                voiceReturnFocus = 0
                return@LaunchedEffect
            }
        }
    }

    // Closing the separate dialog window must return to its originating control,
    // even when the newly filtered results finish loading at the same time.
    LaunchedEffect(categoryReturnFocus) {
        if (categoryReturnFocus == 0) return@LaunchedEffect
        repeat(4) {
            withFrameNanos { }
            if (runCatching { categoryFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    // Keep the root page's entry target registered after results arrive. The
    // initial-focus helper acquires focus once; its stable target also lets
    // Down/OK on the selected Search tab return to the field after searching.
    NovumInitialFocus(inputFocus)

    fun searchNow(
        keyword: String,
        selected: SearchCategory,
        force: Boolean = true,
        recordHistory: Boolean = true,
    ) {
        val normalized = keyword.trim()
        if (normalized.isEmpty()) return
        submitted = true
        searchedQuery = normalized
        searchedCategory = selected
        if (recordHistory) historyViewModel.record(normalized)
        fun searchMedia(type: SearchType) {
            if (force) viewModel.search(normalized, type)
            else viewModel.start(GridSource.Search(normalized, type))
        }
        searchMedia(
            when (selected) {
                SearchCategory.All -> SearchType.All
                SearchCategory.Movie -> SearchType.Movie
                SearchCategory.Series -> SearchType.Series
            },
        )
    }

    fun clearSearch() {
        submitted = false
        searchedQuery = ""
        viewModel.clearSearch()
    }

    LaunchedEffect(query, category, voiceInProgress, clearCount) {
        if (voiceInProgress) return@LaunchedEffect
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            clearSearch()
            return@LaunchedEffect
        }
        val selected = category
        val initialClearCount = clearCount
        delay(SEARCH_DEBOUNCE_MS)
        // 输入事件可能已到达，旧防抖任务要等下一帧重组才会被取消。
        if (initialClearCount != clearCount || keyword != query.trim() || selected != category || voiceInProgress) {
            return@LaunchedEffect
        }
        // 去重由 ViewModel 的当前请求决定：返回保留分页，新进程的空 VM 仍会加载。
        searchNow(keyword, selected, force = false, recordHistory = false)
    }

    NovumContentScaffold(
        modifier = modifier,
        contentHorizontalPadding = 0.dp,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
        ) {
            SearchToolbar(
                query = query,
                category = category,
                onQueryChange = {
                    query = it
                    voiceMessage = null
                    // 清空后可能立即离页，或在同一帧回填原词。立即取消旧分页并重新计时。
                    if (it.isBlank()) {
                        clearCount++
                        clearSearch()
                    }
                    onSearchStateChanged(it, category)
                },
                onSearch = { searchNow(query, category) },
                onChooseCategory = { categoryDialogOpen = true },
                inputFocus = inputFocus,
                categoryFocus = categoryFocus,
                voiceFocus = voiceFocus,
                voiceAvailable = voiceAvailable,
                voiceInProgress = voiceInProgress,
                onVoiceSearch = {
                    keyboard?.hide()
                    voiceMessage = null
                    voiceInProgress = true
                    try {
                        voiceLauncher.launch(Unit)
                    } catch (_: ActivityNotFoundException) {
                        voiceInProgress = false
                        voiceAvailable = false
                        voiceMessage = R.string.search_voice_unavailable
                        voiceReturnFocus = 1
                    } catch (_: SecurityException) {
                        voiceInProgress = false
                        voiceAvailable = false
                        voiceMessage = R.string.search_voice_unavailable
                        voiceReturnFocus = 1
                    }
                },
            )

            voiceMessage?.let { message ->
                Text(
                    text = stringResource(message),
                    style = NovumType.Caption,
                    color = NovumPalette.PaperMuted,
                    modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            if (!submitted) {
                if (recentSearches.isNotEmpty()) {
                    SearchHistory(
                        searches = recentSearches,
                        onSelect = { selectedQuery ->
                            query = selectedQuery
                            onSearchStateChanged(selectedQuery, category)
                            runCatching { inputFocus.requestFocus() }.getOrNull()
                            // 历史记录只保存关键词。沿用当前范围，和主动选分类一样立即查询。
                            searchNow(selectedQuery, category, force = false, recordHistory = false)
                        },
                        onClear = {
                            // The clear control disappears with the history. Hand focus to
                            // the stable input before removing it from the focus tree.
                            runCatching { inputFocus.requestFocus() }.getOrNull()
                            historyViewModel.clear()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (query.trim() != searchedQuery || category != searchedCategory) {
                        // Do not leave results for the previous input actionable during debounce.
                        // The skeleton has no focus targets, so the input/category keeps focus.
                        NovumSkeletonPosterGrid()
                    } else {
                        when (val current = state) {
                            UiState.Loading -> NovumSkeletonPosterGrid()
                            is UiState.Empty -> NovumStateView(
                                state = current,
                                onRetry = { searchNow(query, category, recordHistory = false) },
                                emptyMessage = stringResource(R.string.search_empty),
                            )
                            is UiState.Error -> if (voiceInProgress || !windowInfo.isWindowFocused) {
                                // An earlier request may fail while system speech owns
                                // the screen. Defer its modal error until we return.
                                NovumSkeletonPosterGrid()
                            } else {
                                NovumStateView(
                                    state = current,
                                    onRetry = { searchNow(query, category, recordHistory = false) },
                                    onReturn = onBack,
                                )
                            }
                            is UiState.Success -> PosterGrid(
                                items = current.data,
                                onOpenDetail = { itemId ->
                                    // 自动输入不存半成品；选中结果时记录产生该列表的关键词。
                                    historyViewModel.record(searchedQuery)
                                    onOpenDetail(itemId)
                                },
                                onLoadMore = viewModel::loadMore,
                                onRetryLoadMore = if (loadMoreFailed) viewModel::retryLoadMore else null,
                                // 防抖结果不能打断正在输入或选择分类的遥控器焦点。
                                focusOnEnter = false,
                            )
                        }
                    }
                }
            }
        }
    }

    if (categoryDialogOpen) {
        NovumOptionListDialog(
            title = stringResource(R.string.search_scope_title),
            options = listOf(
                stringResource(R.string.search_category_all),
                stringResource(R.string.search_category_movies),
                stringResource(R.string.search_category_series),
            ),
            selectedIndex = category.ordinal,
            onSelect = { index ->
                val candidate = SearchCategory.entries[index]
                if (category != candidate) {
                    category = candidate
                    onSearchStateChanged(query, candidate)
                    // Only typing is debounced. Choosing a category applies immediately.
                    searchNow(query, candidate, force = false, recordHistory = false)
                }
                categoryDialogOpen = false
                categoryReturnFocus++
            },
            onDismiss = {
                categoryDialogOpen = false
                categoryReturnFocus++
            },
            width = 360.dp,
        )
    }
}

/** Optional speech shares the existing field and search/debounce path. */
@Composable
private fun SearchToolbar(
    query: String,
    category: SearchCategory,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onChooseCategory: () -> Unit,
    inputFocus: FocusRequester,
    categoryFocus: FocusRequester,
    voiceFocus: FocusRequester,
    voiceAvailable: Boolean,
    voiceInProgress: Boolean,
    onVoiceSearch: () -> Unit,
) {
    val navigation = LocalNovumTabNavigation.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal)) {
        val stacked = maxWidth < (if (voiceAvailable) 680.dp else 560.dp) || LocalDensity.current.fontScale > 1.5f
        val input: @Composable (Modifier) -> Unit = { inputModifier ->
            NovumTextField(
                value = query,
                onValueChange = onQueryChange,
                label = stringResource(R.string.search_label),
                placeholder = stringResource(R.string.search_placeholder),
                showLabel = false,
                imeAction = ImeAction.Search,
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = inputModifier.focusRequester(inputFocus).onPreviewKeyEvent { event ->
                    // Left/Right belong to the text cursor. Down is the reliable
                    // remote path to the adjacent actions, including an empty page.
                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                        (if (voiceAvailable && !voiceInProgress) voiceFocus else categoryFocus).requestFocus()
                    } else if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp &&
                        navigation?.active == true
                    ) {
                        // BasicTextField owns arrow keys for cursor movement, so
                        // the page's focus-group exit does not receive this Up.
                        if (navigation.headerAvailable) {
                            navigation.retainHeaderFocus = true
                            if (!runCatching { navigation.selectedTabFocus.requestFocus() }.getOrDefault(false)) {
                                navigation.retainHeaderFocus = false
                            }
                        }
                        true
                    } else false
                },
            )
        }
        val scope: @Composable (Modifier) -> Unit = { scopeModifier ->
            val description = stringResource(R.string.search_scope_value, stringResource(category.labelRes))
            Button(
                onClick = onChooseCategory,
                modifier = scopeModifier.heightIn(min = 58.dp).focusRequester(categoryFocus)
                    .focusProperties {
                        left = if (voiceAvailable && !voiceInProgress) voiceFocus else inputFocus
                        up = inputFocus
                    }
                    .testTag("search-category-button").semantics { contentDescription = description },
                shape = ButtonDefaults.shape(NovumShapes.Pill),
                scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.CompactButtonScale),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                colors = novumButtonColors(),
                border = novumButtonBorder(),
            ) {
                Text(stringResource(category.labelRes), style = NovumType.Body)
                Spacer(Modifier.size(16.dp))
                Icon(NovumIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        val voice: @Composable () -> Unit = {
            if (voiceAvailable) {
                val description = stringResource(R.string.search_voice_description)
                Button(
                    onClick = onVoiceSearch,
                    enabled = !voiceInProgress,
                    modifier = Modifier.heightIn(min = 58.dp).focusRequester(voiceFocus)
                        .focusProperties {
                            canFocus = !voiceInProgress
                            left = inputFocus
                            right = categoryFocus
                            up = inputFocus
                        }
                        .testTag("search-voice-button").semantics { contentDescription = description },
                    shape = ButtonDefaults.shape(NovumShapes.Pill),
                    scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.CompactButtonScale),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                    colors = novumButtonColors(),
                    border = novumButtonBorder(),
                ) {
                    Icon(NovumIcons.Microphone, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.search_voice), style = NovumType.Body)
                }
            }
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                input(Modifier.fillMaxWidth())
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    voice()
                    scope(Modifier)
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                input(Modifier.weight(1f))
                voice()
                scope(Modifier)
            }
        }
    }
}

@Composable
private fun SearchHistory(
    searches: List<String>,
    onSelect: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            // 让放大的历史记录和清除按钮保留在滚动视口内。
            .padding(horizontal = NovumDimens.SafeHorizontal)
            .padding(top = 4.dp, bottom = NovumDimens.SafeVertical),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.search_history_title),
                style = NovumType.Caption,
                color = NovumPalette.PaperMuted,
            )
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onClear,
                shape = ButtonDefaults.shape(NovumShapes.Pill),
                scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.CompactButtonScale),
                colors = novumButtonColors(),
                border = novumButtonBorder(),
            ) { Text(stringResource(R.string.search_history_clear), style = NovumType.Caption) }
        }
        Column(Modifier.widthIn(max = 600.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            searches.forEach { term ->
                ListItem(
                    selected = false,
                    onClick = { onSelect(term) },
                    modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
                    shape = ListItemDefaults.shape(NovumShapes.Card),
                    scale = ListItemDefaults.scale(focusedScale = NovumFocusTokens.WideButtonScale),
                    colors = novumListItemColors(),
                    border = novumListItemBorder(),
                    leadingContent = { Icon(NovumIcons.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    headlineContent = { Text(term, style = NovumType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}
