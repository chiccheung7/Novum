package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.dispatcher.DefaultDispatcherProvider
import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.repository.DanmuRepository
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.PlaybackRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuComment
import com.novum.tv.model.DanmuMatch
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.FakeCapabilityProvider
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopDanmuRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerDanmuRequestTest {
    @get:Rule val dispatchers = MainDispatcherRule(StandardTestDispatcher())
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun repeatedPendingSearchIsCoalescedAndAnOlderUncancellableResultCannotReplaceTheNewerQuery() = runTest {
        val calls = mutableListOf<String>()
        val first = CompletableDeferred<NovumResult<List<DanmuAnime>>>()
        val second = CompletableDeferred<NovumResult<List<DanmuAnime>>>()
        val repository = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun searchAnime(keyword: String): NovumResult<List<DanmuAnime>> {
                calls += keyword
                return withContext(NonCancellable) { if (keyword == "first") first.await() else second.await() }
            }
        }
        val vm = viewModel(repository)
        advanceUntilIdle()
        vm.searchDanmuAnime(" first ")
        runCurrent()
        vm.searchDanmuAnime("first")
        runCurrent()
        assertEquals(listOf("first"), calls)
        vm.searchDanmuAnime("second")
        runCurrent()
        assertEquals(listOf("first", "second"), calls)
        val newest = listOf(DanmuAnime("new", "New"))
        second.complete(NovumResult.Success(newest))
        runCurrent()
        first.complete(NovumResult.Success(listOf(DanmuAnime("old", "Old"))))
        advanceUntilIdle()
        assertEquals(DanmuSearch.Results("second", newest), vm.state.value.danmu.search)
    }

    @Test
    fun closingPendingEpisodeLookupCancelsItAndRepeatedClicksDoNotIssueAnotherLookup() = runTest {
        var calls = 0
        val result = CompletableDeferred<NovumResult<List<DanmuEpisode>>>()
        val repository = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun episodes(bangumiId: String): NovumResult<List<DanmuEpisode>> {
                calls++
                return withContext(NonCancellable) { result.await() }
            }
        }
        val vm = viewModel(repository)
        advanceUntilIdle()
        val anime = DanmuAnime("fixture", "Fixture")
        vm.openDanmuAnime(anime)
        runCurrent()
        vm.openDanmuAnime(anime)
        runCurrent()
        assertEquals(1, calls)
        vm.closeDanmuSearch()
        result.complete(NovumResult.Success(listOf(DanmuEpisode("late", "Late"))))
        advanceUntilIdle()
        assertEquals(DanmuSearch.Idle, vm.state.value.danmu.search)
    }

    @Test
    fun danmuCredentialFailureDoesNotReplaceThePlaybackPlanOrClearTheAccount() = runTest {
        val error = NovumError.Server(401, "Danmu credential expired")
        val repository = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun searchAnime(keyword: String) = NovumResult.Failure(error)
        }
        val holder = SessionHolder().apply {
            update(Session("https://fixture.test", "fixture-token", "fixture-user", "Fixture", "Fixture", "fixture-device"))
        }
        val identity = holder.capture()
        val vm = viewModel(repository, holder)
        advanceUntilIdle()
        val plan = vm.state.value.data
        vm.searchDanmuAnime("fixture")
        advanceUntilIdle()
        assertEquals(DanmuSearch.Failed(error), vm.state.value.danmu.search)
        assertTrue(vm.state.value.plan is UiState.Success)
        assertEquals(plan, vm.state.value.data)
        assertEquals(identity, holder.capture())
    }

    private val anime = DanmuAnime("series", "星海 第二季")
    private val rows = (250 downTo 1).map { DanmuEpisode("episode-$it", "第${it}话") }
    private open inner class Service : DanmuRepository by NoopDanmuRepository {
        val requests = mutableListOf<String>()
        override suspend fun match(fileName: String): NovumResult<List<DanmuMatch>> {
            requests += "match:$fileName"
            return NovumResult.Success(listOf(DanmuMatch("wrong", "第67集", "星海 第二季")))
        }
        override suspend fun searchAnime(keyword: String): NovumResult<List<DanmuAnime>> {
            requests += "search:$keyword"
            return NovumResult.Success(listOf(DanmuAnime("s1", "星海 第一季"), anime))
        }
        override suspend fun episodes(bangumiId: String): NovumResult<List<DanmuEpisode>> {
            requests += "episodes:$bangumiId"
            return NovumResult.Success(rows)
        }
        override suspend fun comments(episodeId: String): NovumResult<List<DanmuComment>> {
            requests += "comments:$episodeId"
            return NovumResult.Success(listOf(DanmuComment(episodeId, 100L, 1)))
        }
    }

    private fun uhd() = SessionHolder().apply {
        update(Session("https://fixture.test", "token", "user", "name", "server", "device", ServiceKind.UhdNow))
    }

    @Test fun wrongFileMatchFallsBackToUniqueSeriesAndEpisodeWithoutLoadingIncorrectComments() = runTest {
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, fileName = "asset.mkv")
        advanceUntilIdle()
        assertEquals(listOf("match:asset.mkv", "search:星海", "episodes:series", "comments:episode-68"), service.requests)
        assertEquals(DanmuLoad.Loaded("episode-68", 1, "第68话", false), vm.state.value.danmu.load)
    }

    @Test fun aCorrectLaterCandidateAvoidsExtraRequests() = runTest {
        val service = object : Service() {
            override suspend fun match(fileName: String) = NovumResult.Success(listOf(
                DanmuMatch("wrong", "第67集", "星海 第二季"), DanmuMatch("right", "S02E68", "星海")))
        }
        viewModel(service, uhd(), number = 68, fileName = "asset.mkv")
        advanceUntilIdle()
        assertEquals(listOf("comments:right"), service.requests)
    }

    @Test fun missingFileSearchesOnlyOnTheSupportedServiceAndDoesNotGuessAmongDuplicates() = runTest {
        val service = object : Service() {
            override suspend fun episodes(bangumiId: String) = NovumResult.Success(rows + DanmuEpisode("other", "第68集"))
        }
        viewModel(service, number = 68)
        advanceUntilIdle()
        assertTrue(service.requests.isEmpty())
        val vm = viewModel(service, uhd(), number = 68)
        advanceUntilIdle()
        assertEquals(listOf("search:星海"), service.requests)
        assertEquals(DanmuLoad.Unmatched, vm.state.value.danmu.load)
    }

    @Test fun missingSeriesTitleUsesTheExistingSeriesRequestWithoutDelayingThePlan() = runTest {
        val gate = CompletableDeferred<Unit>()
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, seriesGate = gate)
        runCurrent()
        assertTrue(vm.state.value.plan is UiState.Success)
        assertTrue(service.requests.isEmpty())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("search:星海", "episodes:series", "comments:episode-68"), service.requests)
    }

    @Test fun pickingAnOffsetEpisodeDoesNotTeachTheNextEpisodeAnIncorrectSource() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined)
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, prefs = prefs)
        advanceUntilIdle()
        vm.openDanmuAnime(DanmuAnime("other", "合并版"))
        advanceUntilIdle()
        vm.selectDanmuEpisode(rows.single { it.episodeId == "episode-67" })
        advanceUntilIdle()
        assertEquals("episode-67", prefs.get("item-68")?.danmuEpisodeId)
        service.requests.clear()
        viewModel(service, uhd(), number = 69, prefs = prefs)
        advanceUntilIdle()
        assertEquals(listOf("search:星海", "episodes:series", "comments:episode-69"), service.requests)
    }

    @Test fun throttledMatchNeverFansOutToSearch() = runTest {
        val error = NovumError.Server(429, "等待")
        val service = object : Service() {
            override suspend fun match(fileName: String) = NovumResult.Failure(error)
        }
        val vm = viewModel(service, uhd(), number = 68, fileName = "asset.mkv")
        advanceUntilIdle()
        assertTrue(service.requests.isEmpty())
        assertEquals(DanmuLoad.Failed(error), vm.state.value.danmu.load)
    }

    @Test fun lateAutomaticResultsCannotReplaceManualSelection() = runTest {
        val gate = CompletableDeferred<Unit>()
        val service = object : Service() {
            override suspend fun searchAnime(keyword: String) = withContext(NonCancellable) {
                gate.await()
                NovumResult.Success(listOf(anime))
            }
        }
        val vm = viewModel(service, uhd(), number = 68)
        runCurrent()
        assertEquals(DanmuLoad.Matching, vm.state.value.danmu.load)
        vm.selectDanmuEpisode(DanmuEpisode("manual", "选择"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("comments:manual"), service.requests)
        assertEquals("manual", vm.state.value.danmu.comments.single().text)
    }

    @Test fun descendingPageTargetsCurrentNumberRestoresResultsAndPrioritizesManualIdOnReopen() = runTest {
        val service = Service()
        val vm = viewModel(service, number = 68)
        advanceUntilIdle()
        vm.searchDanmuAnime("关键词")
        advanceUntilIdle()
        vm.openDanmuAnime(anime)
        advanceUntilIdle()
        fun selected() = (vm.state.value.danmu.search as DanmuSearch.Episodes).let { it.episodes[it.initialIndex] }
        assertEquals("episode-68", selected().episodeId)
        vm.closeDanmuSearch()
        val results = vm.state.value.danmu.search as DanmuSearch.Results
        assertEquals(1, results.initialIndex)
        assertEquals("关键词", results.keyword)
        assertEquals(listOf("search:关键词", "episodes:series"), service.requests)
        vm.openDanmuAnime(anime)
        advanceUntilIdle()
        vm.selectDanmuEpisode(rows[12])
        advanceUntilIdle()
        vm.openDanmuAnime(anime)
        advanceUntilIdle()
        assertEquals(rows[12], selected())
    }

    @Test fun nextEpisodeUsesTheManuallyChosenSeasonButNotItsEpisodeIdAndCanResetIt() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined)
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, prefs = prefs)
        advanceUntilIdle()
        vm.openDanmuAnime(DanmuAnime("alias", "另一译名 第二季"))
        advanceUntilIdle()
        vm.selectDanmuEpisode(rows.single { it.episodeId == "episode-68" })
        advanceUntilIdle()
        service.requests.clear()
        val next = viewModel(service, uhd(), number = 69, prefs = prefs)
        advanceUntilIdle()
        assertEquals(listOf("episodes:alias", "comments:episode-69"), service.requests)
        assertTrue(next.state.value.danmu.canResetMatch)
        service.requests.clear()
        next.useDanmuAutoMatch()
        advanceUntilIdle()
        assertEquals(listOf("search:星海", "episodes:series", "comments:episode-69"), service.requests)
        assertEquals("episode-68", prefs.get("item-68")?.danmuEpisodeId)
    }

    @Test fun unchangedAutomaticMatchSurvivesVersionSwitchWithoutAnotherRequest() = runTest {
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, fileName = "same.mkv")
        advanceUntilIdle()
        val comments = vm.state.value.danmu.comments
        service.requests.clear()
        vm.adjustDanmuOffset(1_200L)
        vm.selectMediaVersion("second", 10_000L)
        advanceUntilIdle()
        assertTrue(service.requests.isEmpty())
        assertSame(comments, vm.state.value.danmu.comments)
        assertEquals(1_200L, vm.state.value.danmu.offsetMs)
        assertEquals("second", vm.state.value.data?.mediaSourceId)
    }

    @Test fun changedFilenameRematchesButReusesTheSameEpisodesLoadedComments() = runTest {
        val service = Service()
        val vm = viewModel(service, uhd(), number = 68, fileName = "first.mkv",
            fileNameBySource = { if (it == "second") "second.mkv" else "first.mkv" })
        advanceUntilIdle()
        val comments = vm.state.value.danmu.comments
        service.requests.clear()
        vm.selectMediaVersion("second", 10_000L)
        advanceUntilIdle()
        assertEquals(listOf("match:second.mkv", "search:星海", "episodes:series"), service.requests)
        assertSame(comments, vm.state.value.danmu.comments)
    }

    @Test fun manualMatchSurvivesVersionSwitchAndExplicitRetryStillRefreshesIt() = runTest {
        val service = Service()
        val vm = viewModel(service)
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("manual", "手动来源"))
        advanceUntilIdle()
        service.requests.clear()
        vm.selectMediaVersion("second", 0L)
        advanceUntilIdle()
        assertTrue(service.requests.isEmpty())
        assertEquals(DanmuLoad.Loaded("manual", 1, "手动来源", true), vm.state.value.danmu.load)
        vm.retryDanmu()
        advanceUntilIdle()
        assertEquals(listOf("comments:manual"), service.requests)
    }

    @Test fun versionSwitchDoesNotCancelAnIdenticalPendingManualCommentRequest() = runTest {
        val ready = CompletableDeferred<Unit>()
        var calls = 0
        var cancelled = 0
        val service = object : Service() {
            override suspend fun comments(episodeId: String): NovumResult<List<DanmuComment>> {
                calls++
                try { ready.await() } catch (error: kotlinx.coroutines.CancellationException) { cancelled++; throw error }
                return NovumResult.Success(listOf(DanmuComment(episodeId, 0, 1)))
            }
        }
        val vm = viewModel(service)
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("manual", "来源"))
        runCurrent()
        vm.selectMediaVersion("second", 0L)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(0, cancelled)
        ready.complete(Unit)
        advanceUntilIdle()
        assertEquals("manual", (vm.state.value.danmu.load as DanmuLoad.Loaded).episodeId)
    }

    @Test fun turningDanmuOffDropsItsCommentsAndReenablingLoadsAFreshCopy() = runTest {
        val service = Service()
        val vm = viewModel(service)
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("manual", "来源"))
        advanceUntilIdle()
        service.requests.clear()
        vm.setDanmuEnabled(false)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
        vm.setDanmuEnabled(true)
        advanceUntilIdle()
        assertEquals(listOf("comments:manual"), service.requests)
    }

    @Test fun commentsFromThePreviousAccountCannotBePublishedOrReused() = runTest {
        val ready = CompletableDeferred<Unit>()
        val holder = uhd()
        val service = object : Service() {
            override suspend fun comments(episodeId: String) = withContext(NonCancellable) {
                ready.await(); NovumResult.Success(listOf(DanmuComment("old", 0L, 1)))
            }
        }
        val vm = viewModel(service, holder)
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("old", "来源"))
        runCurrent()
        holder.update(null)
        ready.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.danmu.load is DanmuLoad.Loaded)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
        vm.retryDanmu()
        assertEquals(DanmuLoad.Idle, vm.state.value.danmu.load)
    }

    @Test fun accountSwitchDiscardsPendingSearchAndEpisodePages() = runTest {
        for (episodes in listOf(false, true)) {
            val ready = CompletableDeferred<Unit>()
            val holder = uhd()
            val service = object : Service() {
                override suspend fun searchAnime(keyword: String) = withContext(NonCancellable) {
                    ready.await(); NovumResult.Success(listOf(anime))
                }
                override suspend fun episodes(bangumiId: String) = withContext(NonCancellable) {
                    ready.await(); NovumResult.Success(rows)
                }
            }
            val vm = viewModel(service, holder)
            advanceUntilIdle()
            if (episodes) vm.openDanmuAnime(anime) else vm.searchDanmuAnime("星海")
            runCurrent()
            holder.update(null)
            ready.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.state.value.danmu.search is DanmuSearch.Results)
            assertFalse(vm.state.value.danmu.search is DanmuSearch.Episodes)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun offsetWriteFinishesAfterLeavingThePlayer() = runTest {
        val file = temporary.newFile()
        val prefs = ItemPlaybackPrefsStore(file, dispatchers.dispatcher)
        val vm = viewModel(Service(), prefs = prefs, persistenceScope = this)
        advanceUntilIdle()
        vm.adjustDanmuOffset(700L)
        vm.viewModelScope.cancel()
        advanceUntilIdle()
        assertEquals(700L, ItemPlaybackPrefsStore(file, Dispatchers.Unconfined).get("item-null")?.danmuOffsetMs)
    }

    @Test fun offsetResetFinishesAfterLeavingThePlayer() = runTest {
        val file = temporary.newFile()
        val prefs = ItemPlaybackPrefsStore(file, dispatchers.dispatcher)
        prefs.update("item-null", danmuOffsetMs = 700L)
        val vm = viewModel(Service(), prefs = prefs, persistenceScope = this)
        advanceUntilIdle()
        vm.resetDanmuOffset()
        vm.viewModelScope.cancel()
        advanceUntilIdle()
        assertEquals(0L, ItemPlaybackPrefsStore(file, Dispatchers.Unconfined).get("item-null")?.danmuOffsetMs)
    }

    @Test fun globalDanmuSettingsFinishSavingAfterLeavingThePlayer() = runTest {
        val ready = CompletableDeferred<Unit>()
        val backing = FakeSettingsRepository(AppSettings(danmuEnabled = true))
        val delayed = object : SettingsRepository by backing {
            override suspend fun update(transform: (AppSettings) -> AppSettings) { ready.await(); backing.update(transform) }
        }
        val vm = viewModel(Service(), settingsRepository = delayed, persistenceScope = this)
        advanceUntilIdle()
        vm.setDanmuEnabled(false)
        vm.updateDanmuConfig { it.copy(opacity = 0.4f) }
        vm.viewModelScope.cancel()
        ready.complete(Unit)
        advanceUntilIdle()
        assertFalse(backing.settings.first().danmuEnabled)
        assertEquals(0.4f, backing.settings.first().danmuOpacity, 0.001f)
    }

    private fun viewModel(
        repository: DanmuRepository, holder: SessionHolder = SessionHolder(), number: Int? = null,
        fileName: String? = null, seriesGate: CompletableDeferred<Unit>? = null,
        prefs: ItemPlaybackPrefsStore = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined),
        fileNameBySource: (String?) -> String? = { fileName },
        persistenceScope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        settingsRepository: SettingsRepository = FakeSettingsRepository(AppSettings(danmuEnabled = true)),
    ) = PlayerViewModel(
        dispatchers = object : DispatcherProvider by DefaultDispatcherProvider() { override val default = dispatchers.dispatcher },
        playback = object : PlaybackRepository {
            override suspend fun plan(
                itemId: String, startPositionMs: Long, excludeLine: String?, mediaSourceId: String?,
            ): NovumResult<PlaybackPlan> = NovumResult.Success(PlaybackPlan(
                url = "https://fixture.test/video", method = PlayMethod.DirectPlay,
                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                durationMs = 60_000L, startPositionMs = 0L, fileName = fileNameBySource(mediaSourceId),
                mediaSourceId = mediaSourceId ?: "first",
            ))
            override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
            override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
            override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
        },
        media = if (number == null) NoopMediaRepository else object : MediaRepository by NoopMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                if (itemId == "show") seriesGate?.await()
                return NovumResult.Success(MediaDetail(
                    id = itemId, title = if (itemId == "show") "星海" else "起点", type = if (itemId == "show") "Series" else "Episode",
                    year = null, rating = null, officialRating = null, runtimeMinutes = null, overview = null, genres = emptyList(),
                    posterUrl = null, backdropUrl = null, isFavorite = false, played = false, resumePositionMs = 0L,
                    childCount = null, premiereDate = null, status = null, cast = emptyList(), studios = emptyList(),
                    seriesId = "show", seriesTitle = "星海".takeIf { seriesGate == null }, seasonIndex = 2, index = number,
                ))
            }
        },
        settings = settingsRepository,
        danmuRepository = repository,
        capability = FakeCapabilityProvider(),
        playbackPrefs = prefs,
        sessionHolder = holder,
        logger = NoopNovumLogger,
        appContext = ApplicationProvider.getApplicationContext<Context>(),
        appScope = persistenceScope,
        savedStateHandle = SavedStateHandle(mapOf("itemId" to "item-$number")),
    )
}
