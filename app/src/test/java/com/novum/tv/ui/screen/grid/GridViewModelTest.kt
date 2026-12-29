package com.novum.tv.ui.screen.grid

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.MediaPage
import com.novum.tv.model.Season
import com.novum.tv.testing.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 网格 ViewModel 测试：排序切换、分页归零和 Emby 查询参数映射。
 * state 为 StateFlow，测试调度器空转后读取 value 得到终态。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsLibraryAndReportsTotal() = runTest {
        val repository = FakeGridRepository(total = 2368)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library(libraryId = "lib-1"))
        advanceUntilIdle()

        val success = successItems(viewModel)
        assertEquals(1, repository.calls.size)
        assertEquals("lib-1", repository.calls.single().parentId)
        assertEquals(2368, viewModel.totalCount.value)
        // 默认按年份从新到旧。
        assertEquals("默认年份", "PremiereDate", repository.calls.single().sortBy)
        assertEquals("年份降序", false, repository.calls.single().ascending)
        assertNull("默认无观看状态过滤", repository.calls.single().filters)
        assertEquals(60, success.size)
    }

    @Test
    fun sortOptionPassesSortByAndOrder() = runTest {
        val repository = FakeGridRepository(total = 0)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library(libraryId = "lib-1"))
        advanceUntilIdle()

        // 默认已选年份降序，第一次确认即反转。
        viewModel.setSortOption(SortOption.Year)
        advanceUntilIdle()
        assertEquals("年份应传 PremiereDate", "PremiereDate", repository.calls.last().sortBy)
        assertEquals(true, repository.calls.last().ascending)
        assertEquals(false, viewModel.sortDescending.value)

        viewModel.setSortOption(SortOption.Year)
        advanceUntilIdle()
        assertEquals(false, repository.calls.last().ascending)

        // 换档（评分）：首次点击恒降序
        viewModel.setSortOption(SortOption.Rating)
        advanceUntilIdle()
        assertEquals("评分应传 CommunityRating", "CommunityRating", repository.calls.last().sortBy)
        assertEquals("换档首点恒降序", false, repository.calls.last().ascending)
    }

    @Test
    fun nameSortStartsAscendingOnFirstClick() = runTest {
        val repository = FakeGridRepository(total = 0)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library(libraryId = "lib-1"))
        advanceUntilIdle()

        // 片名档首点按 A→Z（SortOption.ascending = true）；此前恒降序会按 Z→A 排
        viewModel.setSortOption(SortOption.Name)
        advanceUntilIdle()
        assertEquals("片名应传 SortName", "SortName", repository.calls.last().sortBy)
        assertEquals("片名首点应升序", true, repository.calls.last().ascending)

        viewModel.setSortOption(SortOption.Name)
        advanceUntilIdle()
        assertEquals("同档再点翻降序", false, repository.calls.last().ascending)
    }

    @Test
    fun loadMoreAccumulatesUntilSortResets() = runTest {
        val repository = FakeGridRepository(total = 90, pageSize = 60)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library(libraryId = "lib-1"))
        advanceUntilIdle()
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals("第一页 + 第二页", 90, successItems(viewModel).size)
        assertEquals(2, repository.calls.size)
        assertEquals("第二页 startIndex=60", 60, repository.calls.last().startIndex)

        viewModel.setSortOption(SortOption.Year)
        advanceUntilIdle()
        assertEquals("切排序后回第一页重查（limit 不变）", 60, repository.calls.last().limit)
        assertEquals(0, repository.calls.last().startIndex)
    }

    @Test
    fun favoritesSourceRespondsToSort() = runTest {
        val repository = FakeGridRepository(total = 8)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()

        viewModel.setSortOption(SortOption.Year)
        advanceUntilIdle()
        assertEquals(true, repository.calls.last().ascending)
        viewModel.setSortOption(SortOption.Rating)
        advanceUntilIdle()

        assertEquals("收藏数据源应因排序重查", 3, repository.calls.size)
        assertEquals("收藏仍走 IsFavorite", "IsFavorite", repository.calls.last().filters)
        assertEquals("评分排序生效", "CommunityRating", repository.calls.last().sortBy)
    }

    @Test
    fun failedPageWaitsForExplicitRetryAndKeepsTheSameCursorAcrossSources() = runTest {
        for (source in listOf(GridSource.Library("lib"), GridSource.Favorites(), GridSource.Search("电影"))) {
            val repository = FakeGridRepository(total = 90)
            val viewModel = GridViewModel(repository)
            viewModel.start(source)
            advanceUntilIdle()
            val first = successItems(viewModel)
            repository.response = { NovumResult.Failure(NovumError.NotFound()) }
            viewModel.loadMore()
            advanceUntilIdle()
            assertTrue(viewModel.loadMoreFailed.value)
            assertEquals(first, successItems(viewModel))
            viewModel.loadMore()
            advanceUntilIdle()
            assertEquals(2, repository.calls.size)

            repository.response = null
            viewModel.retryLoadMore()
            viewModel.retryLoadMore()
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 60), repository.calls.map { it.startIndex })
            assertEquals(repository.calls[1], repository.calls[2])
            assertEquals(false, viewModel.loadMoreFailed.value)
            assertEquals(90, successItems(viewModel).distinctBy { it.id }.size)
        }
    }

    @Test
    fun changingSortDiscardsThePendingRefreshAndItsFailedPagingCursor() = runTest {
        val repository = FakeGridRepository(total = 90)
        val model = GridViewModel(repository)
        model.start(GridSource.Favorites())
        advanceUntilIdle()
        repository.response = { NovumResult.Failure(NovumError.Network()) }
        model.loadMore()
        advanceUntilIdle()
        model.retryLoadMore()
        advanceUntilIdle()
        assertTrue(model.loadMoreFailed.value)
        repository.response = { awaitCancellation() }
        model.refreshFavorites()
        runCurrent()
        repository.response = null
        model.setSortOption(SortOption.Name)
        advanceUntilIdle()
        assertEquals(0, model.favoritesRefreshVersion.value)
        assertEquals(false, model.loadMoreFailed.value)
        model.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(0, 60), repository.calls.filter { it.sortBy == "SortName" }.map { it.startIndex })
        assertEquals(90, successItems(model).size)
    }

    @Test
    fun refreshFavoritesRequeriesSilently() = runTest {
        val repository = FakeGridRepository(total = 8)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()

        // 模拟在详情页取消收藏后回到收藏页：条目数变少
        repository.total = 5
        viewModel.refreshFavorites()
        advanceUntilIdle()

        assertEquals("静默刷新应重查收藏", 2, repository.calls.size)
        assertEquals("刷新后回到第一页", 0, repository.calls.last().startIndex)
        assertEquals("收藏仍走 IsFavorite", "IsFavorite", repository.calls.last().filters)
        assertEquals(5, viewModel.totalCount.value)
        assertEquals("刷新后列表为服务端新值", 5, successItems(viewModel).size)
    }

    @Test
    fun firstFavoritesResumeSharesTheInitialLoadRegardlessOfCompositionOrder() = runTest {
        listOf(true, false).forEach { resumeBeforeStart ->
            val initialResponse = CompletableDeferred<NovumResult<MediaPage>>()
            val repository = FakeGridRepository(total = 8).apply { response = { initialResponse.await() } }
            val viewModel = GridViewModel(repository)
            if (resumeBeforeStart) viewModel.onFavoritesResume()
            viewModel.start(GridSource.Favorites())
            runCurrent()
            if (!resumeBeforeStart) viewModel.onFavoritesResume()
            runCurrent()
            assertEquals("The first resume must retain its initial request", 1, repository.calls.size)
            initialResponse.complete(NovumResult.Failure(NovumError.NotFound()))
            advanceUntilIdle()
            assertTrue("The original request's failure remains actionable", viewModel.state.value is UiState.Error)
            repository.response = null
            viewModel.onFavoritesResume()
            advanceUntilIdle()
            assertEquals("A later return must retry the failed favorites load", 2, repository.calls.size)
            assertEquals(8, successItems(viewModel).size)
        }
    }

    @Test
    fun refreshDuringFirstFavoritesLoadExposesFailureInsteadOfStayingLoading() = runTest {
        val repository = FakeGridRepository(total = 8).apply {
            response = {
                if (calls.size == 1) awaitCancellation()
                NovumResult.Failure(NovumError.NotFound())
            }
        }
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        runCurrent()

        // The destination can reach ON_RESUME before its first request finishes.
        viewModel.refreshFavorites()
        advanceUntilIdle()

        assertTrue("首次加载失败应显示重试入口", viewModel.state.value is UiState.Error)
        assertEquals(2, repository.calls.size)
    }

    @Test
    fun overlappingFailedFavoritesRefreshesKeepTheExistingPagingCursor() = runTest {
        val repository = FakeGridRepository(total = 90)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()
        repository.response = {
            if (calls.size == 2) awaitCancellation()
            NovumResult.Failure(NovumError.NotFound())
        }

        viewModel.refreshFavorites()
        runCurrent()
        viewModel.refreshFavorites()
        advanceUntilIdle()

        assertEquals(60, successItems(viewModel).size)
        repository.response = null
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals("失败的刷新不能丢失已有分页位置", 60, repository.calls.last().startIndex)
        assertEquals(90, successItems(viewModel).size)
    }

    @Test
    fun emptyLibraryShowsEmptyState() = runTest {
        val repository = FakeGridRepository(total = 0)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library(libraryId = "lib-1"))
        advanceUntilIdle()

        assertTrue(viewModel.state.value is UiState.Empty)
        assertEquals("服务端总数 0 应同步到标题", 0, viewModel.totalCount.value)
    }

    @Test
    fun searchPassesTypeAsIncludeItemTypes() = runTest {
        val repository = FakeGridRepository(total = 12)
        val viewModel = GridViewModel(repository)

        viewModel.search("无间道", SearchType.Movie)
        advanceUntilIdle()

        val call = repository.calls.single()
        assertEquals("电影类型应传 IncludeItemTypes=Movie", "Movie", call.includeItemTypes)
        assertEquals("无间道", call.searchTerm)

        viewModel.search("无间道", SearchType.All)
        advanceUntilIdle()
        assertNull("全部应清掉类型过滤", repository.calls.last().includeItemTypes)
    }

    @Test
    fun clearingSearchCancelsPagingAndDiscardsALateResponse() = runTest {
        val repository = FakeGridRepository(total = 90)
        val viewModel = GridViewModel(repository)
        val search = GridSource.Search("电影")
        viewModel.start(search)
        runCurrent()
        var cancelled = false
        repository.response = {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                cancelled = true
                NovumResult.Success(MediaPage(emptyList(), 90))
            }
        }
        viewModel.loadMore()
        runCurrent()
        viewModel.clearSearch()
        runCurrent()
        assertTrue(cancelled)
        assertEquals(0, viewModel.totalCount.value)
        assertEquals(UiState.Loading, viewModel.state.value)
        repository.response = null
        viewModel.start(search)
        runCurrent()
        assertEquals(listOf(0, 60, 0), repository.calls.map { it.startIndex })
        assertEquals(60, successItems(viewModel).size)
    }

    @Test
    fun favoritesTypeSwitchRequeriesWithIncludeItemTypes() = runTest {
        val repository = FakeGridRepository(total = 8)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()
        assertEquals("收藏默认不带类型过滤", null, repository.calls.single().includeItemTypes)

        viewModel.setFavoritesType(SearchType.Series)
        advanceUntilIdle()

        assertEquals("切类型应重查", 2, repository.calls.size)
        assertEquals("剧集类型应传 IncludeItemTypes=Series", "Series", repository.calls.last().includeItemTypes)
        assertEquals("切类型应回第一页", 0, repository.calls.last().startIndex)
        assertEquals("收藏仍走 IsFavorite", "IsFavorite", repository.calls.last().filters)
    }

    private fun successItems(viewModel: GridViewModel): List<MediaItem> {
        val state = viewModel.state.value
        check(state is UiState.Success) { "state 应处于 Success，实际 $state" }
        return state.data
    }

    @Test
    fun overlappingPagesHaveUniquePosterKeysAndKeepTheServerCursor() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib-1"))
        advanceUntilIdle()
        val firstPage = successItems(viewModel)
        repository.response = {
            NovumResult.Success(MediaPage(firstPage.takeLast(1) + firstPage.take(29).map {
                it.copy(id = "new-${it.id}")
            }, total = 120))
        }
        viewModel.loadMore()
        advanceUntilIdle()
        val merged = successItems(viewModel)
        assertEquals("LazyGrid requires unique item IDs even if a library changes between pages", 89, merged.size)
        assertEquals(merged.size, merged.distinctBy { it.id }.size)

        repository.response = null
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals("The API cursor counts received entries, not deduplicated cards", 90, repository.calls.last().startIndex)
    }

    @Test
    fun anEmptyLastPageStopsFurtherLoadMoreRequests() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib-1"))
        advanceUntilIdle()
        repository.response = { NovumResult.Success(MediaPage(emptyList(), total = 120)) }
        viewModel.loadMore()
        advanceUntilIdle()
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals("A stale server count must not repeatedly request the same empty page", 2, repository.calls.size)
        assertEquals(60, successItems(viewModel).size)
    }

    @Test
    fun emptyCursorPageCannotFetchTheSameOffsetForever() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib"))
        advanceUntilIdle()
        repository.response = { NovumResult.Success(MediaPage(emptyList(), 120, hasMore = true)) }
        repeat(3) { viewModel.loadMore(); advanceUntilIdle() }
        assertEquals(listOf(0, 60), repository.calls.map { it.startIndex })
        assertEquals(60, successItems(viewModel).size)
    }

    @Test
    fun silentRefreshReplacesTheIdIndexAndPreservesEarlierSnapshots() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()
        val first = successItems(viewModel)
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(60, first.size)
        assertEquals(120, successItems(viewModel).size)
        viewModel.refreshFavorites()
        advanceUntilIdle()
        assertEquals(first, successItems(viewModel))
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(120, successItems(viewModel).size)
    }

    @Test
    fun deepFavoritesReturnPublishesFreshPagesTogetherAndFailureRetainsTheOldCursor() = runTest {
        val repository = FakeGridRepository(total = 175)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        advanceUntilIdle()
        viewModel.loadMore()
        advanceUntilIdle()
        val original = successItems(viewModel)
        val fresh = original.filterNot { it.id == "item-108" }
        val tail = CompletableDeferred<NovumResult<MediaPage>>()
        repository.response = {
            val call = calls.last()
            if (call.startIndex == 0) {
                NovumResult.Success(MediaPage(fresh.take(call.limit), total = 100, hasMore = true, totalIsExact = false))
            } else tail.await()
        }
        viewModel.refreshFavorites("item-108")
        runCurrent()
        assertEquals(listOf(0, 100), repository.calls.takeLast(2).map { it.startIndex })
        assertEquals(original, successItems(viewModel))
        tail.complete(NovumResult.Failure(NovumError.Network()))
        advanceUntilIdle()
        assertEquals(175, viewModel.totalCount.value)
        assertEquals(original, successItems(viewModel))
        repository.response = null
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(120, repository.calls.last().startIndex)

        repository.response = {
            val call = calls.last()
            NovumResult.Success(MediaPage(fresh.drop(call.startIndex).take(call.limit), fresh.size))
        }
        viewModel.refreshFavorites("item-108")
        advanceUntilIdle()
        assertEquals(listOf(0, 100), repository.calls.takeLast(2).map { it.startIndex })
        assertEquals(fresh, successItems(viewModel))
        assertEquals(119, viewModel.totalCount.value)
        assertEquals(120, original.size)
    }

    @Test
    fun backgroundResumeKeepsTheLatestFavoriteTargetAndContinuesFromTheFreshCursor() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        viewModel.onFavoritesResume()
        advanceUntilIdle()
        viewModel.loadMore()
        advanceUntilIdle()
        val original = successItems(viewModel)
        repository.response = {
            val call = calls.last()
            NovumResult.Success(MediaPage(original.drop(call.startIndex).take(call.limit), original.size))
        }

        viewModel.onFavoriteTarget(110)
        viewModel.onFavoriteTarget(70)
        viewModel.onFavoriteTarget(120) // 已失效的排队目标不能覆盖最近的有效位置。
        viewModel.onFavoritesResume()
        advanceUntilIdle()
        assertEquals(listOf(0 to 100), repository.calls.drop(2).map { it.startIndex to it.limit })
        assertEquals(original.take(100), successItems(viewModel))
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(100, repository.calls.last().startIndex)
        assertEquals(original, successItems(viewModel))

        viewModel.onFavoritesResume("item-4")
        advanceUntilIdle()
        assertEquals(original.take(60), successItems(viewModel))
    }

    @Test
    fun missingFavoriteChecksOnlyOneMorePageAndNeverRetriesAFailedCursor() = runTest {
        for (failedCursor in listOf(false, true)) {
            val repository = FakeGridRepository(total = 300)
            val model = GridViewModel(repository)
            model.start(GridSource.Favorites())
            advanceUntilIdle()
            val original = successItems(model)
            if (failedCursor) {
                repository.response = { NovumResult.Failure(NovumError.Network()) }
                model.loadMore()
                advanceUntilIdle()
            }
            val requests = repository.calls.size
            repository.response = {
                val offset = calls.last().startIndex
                val replacements = original.mapIndexed { index, card -> card.copy(id = "new-${offset + index}") }
                NovumResult.Success(MediaPage(replacements, total = total))
            }

            model.refreshFavorites("item-59")
            advanceUntilIdle()
            val expected = if (failedCursor) listOf(0) else listOf(0, 60)
            assertEquals(expected, repository.calls.drop(requests).map { it.startIndex })
            assertEquals(failedCursor, model.loadMoreFailed.value)
            assertEquals(expected.size * 60, successItems(model).size)
            if (failedCursor) model.retryLoadMore() else model.loadMore()
            advanceUntilIdle()
            assertEquals(expected.size * 60, repository.calls.last().startIndex)
            assertEquals(false, model.loadMoreFailed.value)
        }
    }

    @Test
    fun pressingRetryDuringASilentRefreshRetriesTheFailedFavoritesPageOnce() = runTest {
        for (refreshFails in listOf(false, true)) {
            val repository = FakeGridRepository(total = 150)
            val model = GridViewModel(repository)
            model.start(GridSource.Favorites())
            advanceUntilIdle()
            val firstPage = successItems(model)
            repository.response = { NovumResult.Failure(NovumError.Network()) }
            model.loadMore()
            advanceUntilIdle()
            val refresh = CompletableDeferred<NovumResult<MediaPage>>()
            repository.response = { refresh.await() }
            model.refreshFavorites("item-59")
            runCurrent()
            assertTrue(model.loadMoreFailed.value)
            repeat(2) { model.retryLoadMore() }
            assertEquals(listOf(0, 60, 0), repository.calls.map { it.startIndex })
            repository.response = null
            refresh.complete(if (refreshFails) NovumResult.Failure(NovumError.Network())
                else NovumResult.Success(MediaPage(firstPage, total = 150)))
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 0, 60), repository.calls.map { it.startIndex })
            assertEquals((0 until 120).map { "item-$it" }, successItems(model).map { it.id })
            assertEquals(false, model.loadMoreFailed.value)
        }
    }

    @Test
    fun aQueuedFavoritesRetryIsDiscardedWhenThePageDisappearsOrSortingChanges() = runTest {
        for (sort in listOf(false, true)) {
            val repository = FakeGridRepository(total = 150)
            val model = GridViewModel(repository)
            model.start(GridSource.Favorites())
            advanceUntilIdle()
            val first = successItems(model)
            repository.response = { NovumResult.Failure(NovumError.Network()) }
            model.loadMore()
            advanceUntilIdle()
            val refresh = CompletableDeferred<NovumResult<MediaPage>>()
            repository.response = { refresh.await() }
            model.refreshFavorites()
            runCurrent()
            model.retryLoadMore()
            repository.response = null
            if (sort) model.setSortOption(SortOption.Name)
            refresh.complete(NovumResult.Success(MediaPage(first.take(45), total = 45)))
            advanceUntilIdle()
            assertEquals(if (sort) 60 else 45, successItems(model).size)
            assertEquals(false, model.loadMoreFailed.value)
            // 后续同一偏移再次失败仍须等待用户确认。
            model.refreshFavorites()
            advanceUntilIdle()
            repository.response = { NovumResult.Failure(NovumError.Network()) }
            model.loadMore()
            advanceUntilIdle()
            repository.response = null
            model.refreshFavorites()
            advanceUntilIdle()
            assertTrue(model.loadMoreFailed.value)
            assertEquals(2, repository.calls.count { it.startIndex == 60 })
        }
    }

    @Test
    fun favoritesResumeStopsAtTheFailedThirdPageEvenAfterAShallowRefresh() = runTest {
        for (focus in listOf(109, 70, 4)) {
            val repository = FakeGridRepository(total = 300, pageSize = 100)
            val model = GridViewModel(repository)
            model.start(GridSource.Favorites())
            model.onFavoritesResume()
            advanceUntilIdle()
            model.loadMore()
            advanceUntilIdle()
            val original = successItems(model)
            repository.response = { NovumResult.Failure(NovumError.Network()) }
            model.loadMore()
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 120), repository.calls.map { it.startIndex })
            assertTrue(model.loadMoreFailed.value)

            repository.response = null
            model.onFavoriteTarget(focus)
            model.onFavoritesResume()
            advanceUntilIdle()
            val refresh = when (focus) {
                109 -> listOf(0 to 100, 100 to 20)
                70 -> listOf(0 to 100)
                else -> listOf(0 to 60)
            }
            assertEquals(refresh, repository.calls.drop(3).map { it.startIndex to it.limit })
            assertEquals(original.take(refresh.sumOf { it.second }), successItems(model))
            assertEquals(focus == 109, model.loadMoreFailed.value)

            // 较浅位置只补到失败页前一项。滚回底部后，自动翻页不应越过原失败位置。
            repeat(2) {
                model.loadMore()
                advanceUntilIdle()
            }
            val beforeRetry = if (focus == 4) listOf(0 to 60, 60 to 60) else listOf(0 to 100, 100 to 20)
            assertEquals(beforeRetry, repository.calls.drop(3).map { it.startIndex to it.limit })
            assertTrue(model.loadMoreFailed.value)
            assertEquals(original, successItems(model))

            model.retryLoadMore()
            model.retryLoadMore()
            advanceUntilIdle()
            model.loadMore()
            advanceUntilIdle()
            val afterRetry = beforeRetry + listOf(120 to 60, 180 to 60)
            assertEquals(afterRetry, repository.calls.drop(3).map { it.startIndex to it.limit })
            assertEquals(false, model.loadMoreFailed.value)
            assertEquals((0 until 240).map { "item-$it" }, successItems(model).map { it.id })
        }
    }

    @Test
    fun retryingAnEarlierFavoritesPageDoesNotSilentlyRetryTheLaterFailure() = runTest {
        val repository = FakeGridRepository(total = 300, pageSize = 100)
        val model = GridViewModel(repository)
        model.start(GridSource.Favorites())
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        val original = successItems(model)
        repository.response = { NovumResult.Failure(NovumError.Network()) }
        model.loadMore()
        advanceUntilIdle()
        repository.response = null
        model.refreshFavorites("item-70")
        advanceUntilIdle()
        repository.response = { NovumResult.Failure(NovumError.Network()) }
        model.loadMore()
        advanceUntilIdle()
        assertTrue(model.loadMoreFailed.value)

        repository.response = null
        model.retryLoadMore()
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(0, 60, 120, 0, 100, 100), repository.calls.map { it.startIndex })
        assertEquals(20, repository.calls.last().limit)
        assertEquals(original, successItems(model))
        assertTrue(model.loadMoreFailed.value)

        model.retryLoadMore()
        advanceUntilIdle()
        assertEquals(120, repository.calls.last().startIndex)
        assertEquals(180, successItems(model).size)
        assertEquals(false, model.loadMoreFailed.value)
    }

    @Test
    fun filteredFavoritesRefreshKeepsTheFailedCursorAvailableForManualRetry() = runTest {
        for (validCount in listOf(59, 0)) {
            val repository = FakeGridRepository(total = 120)
            val model = GridViewModel(repository)
            model.start(GridSource.Favorites())
            advanceUntilIdle()
            val original = successItems(model)
            repository.response = { NovumResult.Failure(NovumError.Network()) }
            model.loadMore()
            advanceUntilIdle()

            val filtered = original.take(validCount)
            repository.response = {
                NovumResult.Success(MediaPage(filtered, total, receivedCount = 60))
            }
            model.refreshFavorites("item-59")
            advanceUntilIdle()
            model.loadMore()
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 0), repository.calls.map { it.startIndex })
            assertEquals(true, model.loadMoreFailed.value)
            val retained = filtered.ifEmpty { original }
            assertEquals(retained, successItems(model))

            repository.response = null
            model.retryLoadMore()
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 0, 60), repository.calls.map { it.startIndex })
            assertEquals(false, model.loadMoreFailed.value)
            assertEquals(retained.size + 60, successItems(model).size)
        }
    }

    @Test
    fun sortingOrChangingFavoritesTypeClearsTheBackgroundTargetEvenIfTheSameIdReturns() = runTest {
        val repository = FakeGridRepository(total = 120)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Favorites())
        viewModel.onFavoritesResume()
        advanceUntilIdle()
        for (sort in listOf(true, false)) {
            viewModel.loadMore()
            advanceUntilIdle()
            viewModel.onFavoriteTarget(70)
            if (sort) viewModel.setSortOption(SortOption.Name) else viewModel.setFavoritesType(SearchType.Movie)
            advanceUntilIdle()
            viewModel.loadMore()
            advanceUntilIdle()
            assertEquals(120, successItems(viewModel).size)
            viewModel.onFavoritesResume()
            advanceUntilIdle()
            assertEquals(60, successItems(viewModel).size)
        }
    }

    @Test
    fun slowFavoritesRefreshOnlyExtendsWhenFocusMovesBeyondTheFirstBatch() = runTest {
        for (target in listOf(70, 110)) {
            val repository = FakeGridRepository(total = 120)
            val viewModel = GridViewModel(repository)
            viewModel.start(GridSource.Favorites())
            advanceUntilIdle()
            viewModel.loadMore()
            advanceUntilIdle()
            val original = successItems(viewModel)
            val firstPage = CompletableDeferred<Unit>()
            repository.response = {
                val call = calls.last()
                if (call.startIndex == 0) firstPage.await()
                NovumResult.Success(MediaPage(original.drop(call.startIndex).take(call.limit), original.size))
            }

            viewModel.refreshFavorites("item-70")
            runCurrent()
            viewModel.onFavoriteTarget(target)
            assertEquals(3, repository.calls.size)
            firstPage.complete(Unit)
            advanceUntilIdle()

            val expected = if (target == 70) listOf(0 to 100) else listOf(0 to 100, 100 to 60)
            assertEquals(expected, repository.calls.drop(2).map { it.startIndex to it.limit })
            assertEquals(original[target], successItems(viewModel)[target])
            viewModel.loadMore()
            advanceUntilIdle()
            assertEquals(listOf(0 to 100, 100 to 60), repository.calls.drop(2).map { it.startIndex to it.limit })
            assertEquals(original, successItems(viewModel))
        }
    }

    @Test
    fun filteredEntriesStillAdvanceTheServerCursor() = runTest {
        val repository = FakeGridRepository(total = 180)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib-1"))
        advanceUntilIdle()
        val initial = successItems(viewModel)
        repository.response = {
            NovumResult.Success(MediaPage(initial.take(59).map { it.copy(id = "page-2-${it.id}") }, 180, receivedCount = 60))
        }
        viewModel.loadMore()
        advanceUntilIdle()
        repository.response = null
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals("The missing-ID entry still occupied one server offset", 120, repository.calls.last().startIndex)
        assertEquals(179, successItems(viewModel).size)
    }

    @Test
    fun aPageWithOnlyFilteredEntriesDoesNotHideLaterResults() = runTest {
        val repository = FakeGridRepository(total = 120).apply {
            response = {
                if (calls.last().startIndex == 0) NovumResult.Success(MediaPage(emptyList(), 120, receivedCount = 60))
                else NovumResult.Success(MediaPage(listOf(MediaItem("valid", "Valid", null, null, null, null, null)), 120))
            }
        }
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib-1"))
        advanceUntilIdle()

        assertEquals(listOf(0, 60), repository.calls.map { it.startIndex })
        assertEquals("valid", successItems(viewModel).single().id)
    }

    @Test
    fun aPageContainingOnlyExistingCardsDoesNotHideLaterResults() = runTest {
        val repository = FakeGridRepository(total = 180)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("lib-1"))
        advanceUntilIdle()
        val initial = successItems(viewModel)
        repository.response = {
            if (calls.last().startIndex == 60) NovumResult.Success(MediaPage(initial, 180))
            else NovumResult.Success(MediaPage(listOf(initial.first().copy(id = "later-result")), 180))
        }

        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals(listOf(0, 60, 120), repository.calls.map { it.startIndex })
        assertEquals("later-result", successItems(viewModel).last().id)
        assertEquals(61, successItems(viewModel).size)
    }

    @Test
    fun retryStartsAtTheFailureAfterSkippingADuplicatePage() = runTest {
        for (source in listOf(GridSource.Library("lib"), GridSource.Favorites(), GridSource.Search("电影"))) {
            val repository = FakeGridRepository(total = 180)
            val model = GridViewModel(repository)
            model.start(source)
            advanceUntilIdle()
            val first = successItems(model)
            repository.response = {
                if (calls.last().startIndex == 60) NovumResult.Success(MediaPage(first, 180))
                else NovumResult.Failure(NovumError.Network())
            }
            model.loadMore()
            advanceUntilIdle()
            assertEquals(first, successItems(model))
            assertTrue(model.loadMoreFailed.value)

            repository.response = null
            model.retryLoadMore()
            advanceUntilIdle()
            assertEquals(listOf(0, 60, 120, 120), repository.calls.map { it.startIndex })
            assertEquals("item-120", successItems(model)[60].id)
            assertEquals(120, successItems(model).size)
            assertEquals(false, model.loadMoreFailed.value)
        }
    }

    @Test
    fun changingSourcesClearsThePreviousCountEvenWhenTheNewRequestFails() = runTest {
        val repository = FakeGridRepository(total = 90)
        val viewModel = GridViewModel(repository)
        viewModel.start(GridSource.Library("old-library"))
        advanceUntilIdle()
        assertEquals(90, viewModel.totalCount.value)
        repository.response = { NovumResult.Failure(NovumError.NotFound()) }

        viewModel.start(GridSource.Library("new-library"))
        advanceUntilIdle()

        assertTrue(viewModel.state.value is UiState.Error)
        assertEquals("The new library must not display the previous library's count", 0, viewModel.totalCount.value)
    }
}

/** 记录式 FakeMediaRepository：记录每次 items 调用的关键参数，页数可配。 */
private class FakeGridRepository(
    total: Int,
    private val pageSize: Int = 60,
) : MediaRepository {

    /** 可变总数：模拟详情页操作后回到收藏页时服务端现况变化。 */
    var total: Int = total

    /** 依序记录的 items 调用参数。 */
    val calls = mutableListOf<ItemCall>()

    var response: (suspend FakeGridRepository.() -> NovumResult<MediaPage>)? = null

    data class ItemCall(
        val parentId: String?,
        val startIndex: Int,
        val limit: Int,
        val sortBy: String,
        val ascending: Boolean,
        val filters: String?,
        val searchTerm: String?,
        val includeItemTypes: String?,
    )

    override suspend fun items(
        parentId: String?,
        startIndex: Int,
        limit: Int,
        sortBy: String,
        ascending: Boolean,
        filters: String?,
        searchTerm: String?,
        includeItemTypes: String?,
    ): NovumResult<MediaPage> {
        calls += ItemCall(parentId, startIndex, limit, sortBy, ascending, filters, searchTerm, includeItemTypes)
        response?.let { return it() }
        // 末页不足一页时只返回剩余条数（真实服务端行为）
        val count = if (startIndex >= total) 0 else minOf(limit, pageSize, total - startIndex)
        val pageItems = List(count) { index ->
            MediaItem(
                id = "item-${startIndex + index}",
                title = "条目 ${startIndex + index}",
                type = null,
                year = null,
                rating = null,
                imageUrl = null,
                subtitle = null,
            )
        }
        return NovumResult.Success(MediaPage(items = pageItems, total = total))
    }

    override suspend fun libraries(): NovumResult<List<MediaLibrary>> = NovumResult.Success(emptyList())

    override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
        NovumResult.Failure(NovumError.NotFound())

    override suspend fun seasons(seriesId: String): NovumResult<List<Season>> = NovumResult.Success(emptyList())

    override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> =
        NovumResult.Success(emptyList())

    // 详情页进场定位的 NextUp 提示——各 fake 默认无提示
    override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> =
        NovumResult.Success(null)

    override suspend fun setFavorite(itemId: String, favorite: Boolean): NovumResult<Boolean> =
        NovumResult.Success(favorite)

    override suspend fun setPlayed(itemId: String, played: Boolean): NovumResult<Boolean> =
        NovumResult.Success(played)

    override suspend fun feed(): NovumResult<com.novum.tv.model.HomeFeed> =
        NovumResult.Failure(NovumError.NotFound())
}
