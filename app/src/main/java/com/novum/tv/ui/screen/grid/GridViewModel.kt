package com.novum.tv.ui.screen.grid

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.MediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 内容类型筛选（规范 搜索/收藏：全部 / 电影 / 剧集）。
 *
 * 走 Emby `IncludeItemTypes` 参数——与观看状态筛选不同，该参数服务端原生支持。
 */
enum class SearchType(
    /** 传给 Emby `IncludeItemTypes` 的值；null 表示不过滤。 */
    val embyIncludeItemTypes: String?,
) {
    All(null),
    Movie("Movie"),
    Series("Series"),
}

/**
 * 海报网格的数据源。
 *
 * 媒体库、收藏、搜索三种页面共用一套分页与状态机，差异只在查询参数。
 */
sealed interface GridSource {

    /** 某个媒体库的全部条目。 */
    data class Library(val libraryId: String) : GridSource

    /** 当前用户的收藏；[type] 为类型筛选。 */
    data class Favorites(val type: SearchType = SearchType.All) : GridSource

    /** 按关键词搜索；[type] 为类型筛选。 */
    data class Search(val query: String, val type: SearchType = SearchType.All) : GridSource
}

/** 排序选项（规范 片名 / 上映年份 / 评分）。 */
enum class SortOption(
    /** 传给 Emby `SortBy` 参数的值。 */
    val embySortBy: String,
    /** 排序方向：片名升序、年份与评分降序。 */
    val ascending: Boolean,
) {
    Name("SortName", true),
    Year("PremiereDate", false),
    Rating("CommunityRating", false),
}

/**
 * 网格 ViewModel：分页加载媒体库、收藏和搜索结果。
 *
 * [start] 在数据源变化时重置列表；[loadMore] 使用 loading 与 total 防止重复加载。
 * 加载更多失败时保留已有内容。切换排序将 startIndex 归零并重新请求第一页。
 * 网关忽略 IsPlayed/IsUnplayed；收藏仍使用 Filters=IsFavorite。
 *
 * @param repository 媒体库仓储。
 */
@HiltViewModel
class GridViewModel @Inject constructor(
    private val repository: MediaRepository,
) : ViewModel() {

    val favoriteSortingAvailable: Boolean get() = repository.supportsFavoriteSorting()

    private val _state = MutableStateFlow<UiState<List<MediaItem>>>(UiState.Loading)
    val state: StateFlow<UiState<List<MediaItem>>> = _state.asStateFlow()

    /** 服务端报告的总条数（随当前排序重查刷新），页面标题右侧展示。 */
    private val _totalCount = MutableStateFlow(0)
    val totalCount: StateFlow<Int> = _totalCount.asStateFlow()

    private val _loadMoreFailed = MutableStateFlow(false)
    val loadMoreFailed: StateFlow<Boolean> = _loadMoreFailed.asStateFlow()
    // 收藏静默刷新可能只取回前几页。补页再次失败时，仍需保留后面尚未重试的偏移。
    private val failedFavoriteOffsets = sortedSetOf<Int>()
    private var pendingFavoriteRetry: Int? = null

    // 即使刷新结果与原列表相同，也要让网格按当前可见范围重新判断是否需要翻页。
    private val _favoritesRefreshVersion = MutableStateFlow(0)
    val favoritesRefreshVersion = _favoritesRefreshVersion.asStateFlow()

    // 默认按年份从新到旧，按下当前选中项即翻转箭头。
    private val _sortOption = MutableStateFlow(SortOption.Year)
    private val _sortDescending = MutableStateFlow(true)
    val sortDescending: StateFlow<Boolean> = _sortDescending.asStateFlow()
    val sortOption: StateFlow<SortOption> = _sortOption.asStateFlow()

    private var source: GridSource? = null
    private var startIndex = 0
    private var total = 0
    private var more: Boolean? = null
    private var loading = false
    private var loadJob: Job? = null
    /** 请求序号：旧请求即使没有被及时取消，也不允许写回状态。 */
    private var requestSeq = 0
    // Contains only IDs in the published list. A failed silent refresh leaves both unchanged.
    private var displayedIds = hashSetOf<String>()
    private var hasFavoritesResumed = false
    private var lastFavoriteTargetId: String? = null
    // Only the in-flight refresh reads this bound. Moving focus must not recompose the grid.
    private var favoriteRefreshSize: Int? = null

    /**
     * 绑定数据源并加载第一页；数据源未变化时直接返回。
     *
     * @param source 数据源。
     */
    fun start(source: GridSource) {
        if (this.source == source) return
        reset(source)
    }

    /**
     * 强制按关键词重新搜索（同一关键词再次点击也要刷新）。
     *
     * @param query 关键词。
     * @param type 类型筛选（全部/电影/剧集），切类型也会重新取数。
     */
    fun search(query: String, type: SearchType = SearchType.All) {
        reset(GridSource.Search(query, type))
    }

    /** 清空输入会结束本次搜索。保留输入从详情返回仍可复用原来的分页。 */
    fun clearSearch() {
        if (source !is GridSource.Search) return
        source = null
        requestSeq++
        loadJob?.cancel()
        loadJob = null
        loading = false
        clearResults()
    }

    /**
     * 切换收藏页的类型筛选（全部/电影/剧集），回到第一页重新取数。
     *
     * @param type 目标类型。
     */
    fun setFavoritesType(type: SearchType) {
        val current = source as? GridSource.Favorites ?: return
        if (current.type == type) return
        reset(GridSource.Favorites(type))
    }

    /**
     * 媒体库和收藏切换排序时重载第一页，搜索保持关键词顺序。
     * 切换排序项使用该项的默认方向，点按已选项翻转方向。
     *
     * @param option 目标排序。
     */
    fun setSortOption(option: SortOption) {
        if (_sortOption.value == option) {
            _sortDescending.value = !_sortDescending.value
        } else {
            _sortOption.value = option
            _sortDescending.value = !option.ascending
        }
        when (val current = source) {
            is GridSource.Library -> reset(current)
            is GridSource.Favorites -> reset(current)
            // 搜索：结果由关键词决定，排序不重查（Emby 搜索接口不支持 SortBy）
            else -> Unit
        }
    }

    /**
     * 返回收藏页时静默刷新，失败保留已有内容，不进入 Loading 态。
     * 从头重查至打开过的卡片所在位置，避免把旧分页中已取消的收藏拼回新列表。
     */
    fun refreshFavorites(openedId: String? = null) {
        if (source !is GridSource.Favorites) return
        // 与首屏/分页共用同一请求队列：返回页时若还有在途 loadMore，
        // 不能让两个协程同时改 total/startIndex 和列表状态。
        val hasContent = _state.value is UiState.Success || _state.value is UiState.Empty
        val index = if (openedId == null) -1 else currentItems().indexOfFirst { it.id == openedId }
        load(reset = true, silent = hasContent, requiredItems = index + 1)
    }

    /** 首次进入复用初始请求。从后台返回时没有详情入口，按上次移焦目标刷新。 */
    fun onFavoritesResume(openedId: String? = null) {
        if (hasFavoritesResumed) refreshFavorites(openedId ?: lastFavoriteTargetId)
        hasFavoritesResumed = true
    }

    /** 记录焦点或长按排队的目标。刷新期间只扩大查询范围，避免截掉尚未移开的卡片。 */
    fun onFavoriteTarget(index: Int) {
        if (source !is GridSource.Favorites) return
        lastFavoriteTargetId = currentItems().getOrNull(index)?.id ?: return
        favoriteRefreshSize?.let { favoriteRefreshSize = maxOf(it, index + 1) }
    }

    /** 错误态重试。 */
    fun retry() {
        source?.let { reset(it) }
    }

    /** 滚动接近底部时加载下一页。 */
    fun loadMore() {
        if (loading || _loadMoreFailed.value || more == false || (more == null && startIndex >= total)) return
        load(reset = false)
    }

    // The footer changes the visible range. Only an explicit retry may resume paging after a failure.
    fun retryLoadMore() {
        if (!_loadMoreFailed.value) return
        if (loading) {
            // 静默刷新时重试按钮仍可操作。连按只记一次，刷新后只重试同一页。
            if (favoriteRefreshSize != null) pendingFavoriteRetry = startIndex
            return
        }
        _loadMoreFailed.value = false
        failedFavoriteOffsets.remove(startIndex)
        load(reset = false)
    }

    private fun reset(source: GridSource) {
        this.source = source
        load(reset = true)
    }

    private fun clearResults() {
        lastFavoriteTargetId = null
        pendingFavoriteRetry = null
        failedFavoriteOffsets.clear()
        startIndex = 0
        total = 0
        more = null
        displayedIds = hashSetOf()
        _loadMoreFailed.value = false
        _totalCount.value = 0
        _state.value = UiState.Loading
    }

    /**
     * 发起请求：新请求一律取消在途请求，并通过序号拦住已无法取消的迟达结果。
     *
     * @param reset 是否回到第一页。
     * @param silent 静默刷新（收藏页返回）：不进入 Loading，失败保留已有内容。
     */
    private fun load(reset: Boolean, silent: Boolean = false, requiredItems: Int = 0) {
        val current = source ?: return
        val seq = ++requestSeq
        loadJob?.cancel()
        val start = if (reset) 0 else startIndex
        loading = true
        favoriteRefreshSize = if (silent) requiredItems else null
        // 静默刷新保留现有列表及游标，等成功后一起替换。否则连续刷新取消
        // 前一次请求后，第二次失败只能恢复到已被清零的游标。
        if (reset && !silent) clearResults()
        loadJob = viewModelScope.launch {
            var cursor = start
            var checkedNextPage = false
            val existing = if (reset) emptyList() else currentItems()
            val ids = if (reset) hashSetOf() else displayedIds
            val additions = mutableListOf<MediaItem>()
            val retryOffset = failedFavoriteOffsets.firstOrNull()
            try {
                while (true) {
                    // UHD caps requests at 100. Only catch up to the user's navigation target.
                    val remaining = (favoriteRefreshSize ?: 0) - additions.size
                    val batch = if (remaining > PAGE_SIZE) MAX_REFRESH_SIZE else PAGE_SIZE
                    // 刷新可取 100 项，普通翻页取 60 项，两种批次都不能跨过待重试的页首。
                    val limit = retryOffset?.let { minOf(batch, it - cursor) } ?: batch
                    when (val result = fetch(current, cursor, limit)) {
                        is NovumResult.Success -> {
                            if (seq != requestSeq) return@launch
                            val page = result.value
                            // 缺少 ID 的条目也占用服务器偏移；只有原始空页才代表已到末尾。
                            val next = (cursor.toLong() + page.receivedCount.coerceAtLeast(0))
                                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            val hasMore = next > cursor && (page.hasMore ?: (next < page.total))
                            // Only hash the incoming page. Until it adds a new ID the set is unchanged,
                            // so skipping a duplicate page cannot leak state if the next fetch fails.
                            page.items.filterTo(additions) { ids.add(it.id) }
                            val required = favoriteRefreshSize ?: 0
                            val failedCursor = hasMore && next == retryOffset
                            // 过滤或去重后可能不足一页。不能自动重试失败的游标，也不能清空重试入口。
                            if (silent && failedCursor && additions.isEmpty()) return@launch
                            if (hasMore && !failedCursor && (additions.isEmpty() || additions.size < required)) {
                                cursor = next
                                continue
                            }
                            // 新增收藏可能把原卡挤到下一页。先合并一批再交给网格，避免临时替代项覆盖焦点。
                            if (hasMore && !failedCursor && required > 0 && !checkedNextPage &&
                                mayHaveMovedToNextPage(required - 1, ids)
                            ) {
                                checkedNextPage = true
                                cursor = next
                                continue
                            }
                            val merged = when {
                                additions.isEmpty() -> existing
                                existing.isEmpty() -> additions
                                else -> existing + additions
                            }
                            displayedIds = ids
                            total = page.total
                            more = hasMore
                            if (!hasMore) failedFavoriteOffsets.clear()
                            _loadMoreFailed.value = failedCursor
                            startIndex = next
                            _totalCount.value = if (page.totalIsExact) page.total else 0
                            _state.value = if (merged.isEmpty()) UiState.Empty() else UiState.Success(merged)
                        }

                        is NovumResult.Failure -> {
                            if (seq != requestSeq) return@launch
                            when {
                                reset && !silent -> _state.value = UiState.Error(result.error)
                                !reset -> {
                                    // 已跳过的整页可能只有重复项或无效项，重试应从实际失败处开始。
                                    startIndex = cursor
                                    if (current is GridSource.Favorites) failedFavoriteOffsets.add(cursor)
                                    _loadMoreFailed.value = true
                                }
                                else -> Unit
                            }
                        }
                    }
                    break
                }
            } finally {
                if (seq == requestSeq) {
                    loading = false
                    favoriteRefreshSize = null
                    if (silent) {
                        _favoritesRefreshVersion.value = seq
                        val retry = pendingFavoriteRetry
                        pendingFavoriteRetry = null
                        if (retry == startIndex && _loadMoreFailed.value) {
                            loadJob = null
                            retryLoadMore()
                        }
                    }
                }
            }
        }
    }

    private fun mayHaveMovedToNextPage(index: Int, ids: Set<String>): Boolean {
        val previous = currentItems()
        val target = previous.getOrNull(index) ?: return false
        // 已经看到原卡的后一项时，按取消收藏处理，不继续寻找已移除的条目。
        val following = previous.getOrNull(index + 1)
        return target.id !in ids && (following == null || following.id !in ids)
    }

    private suspend fun fetch(
        source: GridSource,
        start: Int,
        limit: Int,
    ): NovumResult<com.novum.tv.model.MediaPage> =
        when (source) {
            is GridSource.Library -> repository.items(
                parentId = source.libraryId,
                startIndex = start,
                limit = PAGE_SIZE,
                sortBy = _sortOption.value.embySortBy,
                ascending = !_sortDescending.value,
            )

            is GridSource.Favorites -> repository.items(
                parentId = null,
                startIndex = start,
                limit = limit,
                filters = FILTER_FAVORITE,
                includeItemTypes = source.type.embyIncludeItemTypes,
                // 收藏页接排序条后，排序参数必须传给服务端
                sortBy = _sortOption.value.embySortBy,
                ascending = !_sortDescending.value,
            )

            is GridSource.Search -> repository.items(
                parentId = null,
                startIndex = start,
                limit = PAGE_SIZE,
                sortBy = SORT_BY_NAME,
                searchTerm = source.query,
                includeItemTypes = source.type.embyIncludeItemTypes,
            )
        }

    private fun currentItems(): List<MediaItem> = (_state.value as? UiState.Success)?.data.orEmpty()

    private companion object {
        const val PAGE_SIZE = 60
        const val MAX_REFRESH_SIZE = 100
        const val FILTER_FAVORITE = "IsFavorite"
        const val SORT_BY_NAME = "SortName"
    }
}
