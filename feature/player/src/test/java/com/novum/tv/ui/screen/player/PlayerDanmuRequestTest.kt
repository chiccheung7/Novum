package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.repository.DanmuRepository
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.PlaybackRepository
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.FakeCapabilityProvider
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopDanmuRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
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

    private fun viewModel(repository: DanmuRepository, holder: SessionHolder = SessionHolder()) = PlayerViewModel(
        playback = object : PlaybackRepository {
            override suspend fun plan(
                itemId: String, startPositionMs: Long, excludeLine: String?, mediaSourceId: String?,
            ): NovumResult<PlaybackPlan> = NovumResult.Success(PlaybackPlan(
                url = "https://fixture.test/video", method = PlayMethod.DirectPlay,
                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                durationMs = 60_000L, startPositionMs = 0L,
            ))
            override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
            override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
            override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) = Unit
        },
        media = NoopMediaRepository,
        settings = FakeSettingsRepository(AppSettings(danmuEnabled = true)),
        danmuRepository = repository,
        capability = FakeCapabilityProvider(),
        playbackPrefs = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined),
        sessionHolder = holder,
        logger = NoopNovumLogger,
        appContext = ApplicationProvider.getApplicationContext<Context>(),
        appScope = CoroutineScope(Dispatchers.Unconfined),
        savedStateHandle = SavedStateHandle(mapOf("itemId" to "fixture-item")),
    )
}
