package com.novum.tv.ui.screen.detail

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class DetailEpisodeFocusLoadingTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun rapidFocusMovesReadOnlyTheLastEpisodesPreferencesAndVersionsAfterSettling() = runTest {
        var preferenceReads = 0
        val prefs = prefs { preferenceReads++ }
        prefs.update("e1", mediaSourceId = "e1-version")
        prefs.update("e4", mediaSourceId = "e4-version")
        val repository = FocusRepository()
        val vm = model(repository, prefs)
        advanceUntilIdle()
        assertEquals("e1-version", vm.state.value.rememberedMediaSourceId)
        preferenceReads = 0

        vm.focusEpisode("e2")
        assertEquals("e2", vm.state.value.currentEpisode?.id)
        assertNull(vm.state.value.rememberedMediaSourceId)
        advanceTimeBy(200)
        vm.focusEpisode("e3")
        advanceTimeBy(200)
        vm.focusEpisode("e4")
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS - 1)
        runCurrent()
        assertEquals(0, preferenceReads)
        assertTrue(repository.versionCalls.isEmpty())
        assertEquals("e4", vm.state.value.currentEpisode?.id)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("e4"), repository.versionCalls)
        assertEquals(1, preferenceReads)
        assertEquals("e4-version", vm.state.value.rememberedMediaSourceId)
    }

    @Test
    fun repeatedFocusOnTheSameCardDoesNotRestartItsSettleTimer() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(300)
        vm.focusEpisode("e2")
        advanceTimeBy(150)
        runCurrent()
        assertEquals(listOf("e2"), repository.versionCalls)
    }

    @Test
    fun movingFocusCancelsAnAlreadyStartedVersionsRequest() = runTest {
        val cancelled = mutableListOf<String>()
        val repository = FocusRepository(loadVersions = { id ->
            if (id == "e2") try {
                awaitCancellation()
            } finally {
                if (!currentCoroutineContext().isActive) cancelled += id
            } else versions(id)
        })
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS)
        runCurrent()
        assertEquals(listOf("e2"), repository.versionCalls)
        vm.focusEpisode("e3")
        runCurrent()
        assertEquals(listOf("e2"), cancelled)
        advanceUntilIdle()
        assertEquals(listOf("e2", "e3"), repository.versionCalls)
        assertEquals("e3-version", vm.state.value.currentVersions.single().sourceId)
    }

    @Test
    fun cancelledLateResponseCannotReplaceANewerRequestWhenTheSameEpisodeIsRevisited() = runTest {
        val old = CompletableDeferred<List<MediaVersionOption>>()
        var e2Calls = 0
        val repository = FocusRepository(loadVersions = { id ->
            if (id == "e2" && ++e2Calls == 1) withContext(NonCancellable) { old.await() }
            else listOf(MediaVersionOption("$id-new"))
        })
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS)
        runCurrent()
        vm.focusEpisode("e3")
        vm.focusEpisode("e2")
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS)
        runCurrent()
        assertEquals(listOf("e2", "e2"), repository.versionCalls)
        assertEquals("e2-new", vm.state.value.currentVersions.single().sourceId)
        old.complete(listOf(MediaVersionOption("e2-stale")))
        advanceUntilIdle()
        assertEquals("e2-new", vm.state.value.currentVersions.single().sourceId)
    }

    @Test
    fun explicitConfirmationSelectsAndLoadsImmediatelyWithoutWaitingForThePreviousPreview() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(50)
        vm.selectEpisode("e3")
        runCurrent()
        assertEquals("e3", vm.state.value.currentEpisode?.id)
        assertEquals(listOf("e3"), repository.versionCalls)
        assertEquals("e3-version", vm.state.value.currentVersions.single().sourceId)
        advanceUntilIdle()
        assertEquals(listOf("e3"), repository.versionCalls)
    }

    @Test
    fun askingForVersionsPromotesTheCurrentFocusBeforeItsDebounceExpires() = runTest {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val repository = FocusRepository(loadVersions = { response.await() })
        val vm = model(repository, strategy = "ask")
        advanceUntilIdle()
        vm.focusEpisode("e2")
        val answer = async { vm.awaitEpisodeVersions("e2") }
        runCurrent()
        assertEquals("ask", vm.state.value.versionStrategy)
        assertEquals(listOf("e2"), repository.versionCalls)
        assertFalse(answer.isCompleted)
        response.complete(versions("e2"))
        runCurrent()
        assertEquals(versions("e2"), answer.await())
        advanceUntilIdle()
        assertEquals(listOf("e2"), repository.versionCalls)
    }

    @Test
    fun explicitConfirmationAndConcurrentAsksReuseTheSameActiveRequest() = runTest {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val repository = FocusRepository(loadVersions = { response.await() })
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        vm.selectEpisode("e2")
        val first = async { vm.awaitEpisodeVersions("e2") }
        val second = async { vm.awaitEpisodeVersions("e2") }
        runCurrent()
        assertEquals(listOf("e2"), repository.versionCalls)
        response.complete(versions("e2"))
        runCurrent()
        assertEquals(versions("e2"), first.await())
        assertEquals(versions("e2"), second.await())
    }

    @Test
    fun anAskForAnEpisodeThatLostFocusDoesNotReturnItsLateVersions() = runTest {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val repository = FocusRepository(loadVersions = { id ->
            if (id == "e2") withContext(NonCancellable) { response.await() } else versions(id)
        })
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        val answer = async { vm.awaitEpisodeVersions("e2") }
        runCurrent()
        vm.focusEpisode("e3")
        response.complete(versions("e2"))
        advanceUntilIdle()
        assertNull(answer.await())
        assertEquals("e3-version", vm.state.value.currentVersions.single().sourceId)
        assertTrue(vm.state.value.episodes.first { it.id == "e2" }.versions.isEmpty())
    }

    @Test
    fun changingSeasonCancelsThePendingFocusWait() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(100)
        vm.selectSeason("s2")
        advanceUntilIdle()
        assertTrue(repository.versionCalls.isEmpty())
        assertEquals("s2", vm.state.value.selectedSeasonId)
        assertEquals("e21", vm.state.value.currentEpisode?.id)
        assertNull(vm.awaitEpisodeVersions("e2"))
    }

    @Test
    fun changingSeasonDiscardsAnAlreadyRunningNonCooperativeResponse() = runTest {
        val response = CompletableDeferred<List<MediaVersionOption>>()
        val repository = FocusRepository(loadVersions = { withContext(NonCancellable) { response.await() } })
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS)
        runCurrent()
        vm.selectSeason("s2")
        response.complete(versions("e2"))
        advanceUntilIdle()
        assertEquals(listOf("e21"), vm.state.value.episodes.map { it.id })
        assertEquals("e21-version", vm.state.value.currentVersions.single().sourceId)
    }

    @Test
    fun reloadingTheDetailCancelsThePreviousFocusWait() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(100)
        vm.load()
        advanceUntilIdle()
        assertTrue(repository.versionCalls.isEmpty())
        assertEquals("e1", vm.state.value.currentEpisode?.id)
        assertNull(vm.state.value.episodeContextId)
    }

    @Test
    fun invalidFocusOrConfirmationCannotChangeTheCurrentTargetOrCancelAValidPreview() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        vm.focusEpisode("missing")
        vm.selectEpisode("missing")
        assertEquals("e2", vm.state.value.currentEpisode?.id)
        assertNull(vm.awaitEpisodeVersions("missing"))
        advanceUntilIdle()
        assertEquals(listOf("e2"), repository.versionCalls)
    }

    @Test
    fun watchRefreshCannotBypassAnUnsettledEpisodesVersionWait() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        vm.refreshWatchState()
        runCurrent()
        assertTrue(repository.versionCalls.isEmpty())
        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS - 1)
        runCurrent()
        assertTrue(repository.versionCalls.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("e2"), repository.versionCalls)
    }

    @Test
    fun aLateInitialEpisodeListPreservesTheFocusWaitAfterAWatchRefreshPopulatesTheRow() = runTest {
        val initialResponse = CompletableDeferred<Unit>()
        var episodeRequests = 0
        var preferenceReads = 0
        val repository = FocusRepository(beforeEpisodesResponse = {
            if (++episodeRequests == 1) initialResponse.await()
        })
        val vm = model(repository, prefs { preferenceReads++ })
        runCurrent()
        assertEquals(1, episodeRequests)
        assertTrue(vm.state.value.episodes.isEmpty())

        vm.refreshWatchState()
        runCurrent()
        assertEquals(2, episodeRequests)
        assertEquals(4, vm.state.value.episodes.size)
        preferenceReads = 0
        vm.focusEpisode("e2")
        advanceTimeBy(100)
        initialResponse.complete(Unit)
        runCurrent()
        assertEquals("e2", vm.state.value.currentEpisode?.id)
        assertEquals(0, preferenceReads)
        assertTrue(repository.versionCalls.isEmpty())

        advanceTimeBy(EPISODE_FOCUS_SETTLE_MS - 101)
        runCurrent()
        assertEquals(0, preferenceReads)
        assertTrue(repository.versionCalls.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, preferenceReads)
        assertEquals(listOf("e2"), repository.versionCalls)
        assertEquals("e2-version", vm.state.value.currentVersions.single().sourceId)
    }

    @Test
    fun clearingEpisodeContextCancelsItsPendingPreviewAndRestoresTheDefaultTarget() = runTest {
        val repository = FocusRepository()
        val vm = model(repository)
        advanceUntilIdle()
        vm.focusEpisode("e2")
        advanceTimeBy(100)
        vm.clearEpisodeContext()
        advanceUntilIdle()
        assertEquals("e1", vm.state.value.currentEpisode?.id)
        assertTrue(repository.versionCalls.isEmpty())
    }

    @Test
    fun anEmptyInitialEpisodeLoadsWithoutAddingTheOldVersionOnlyDelay() = runTest {
        val repository = FocusRepository(initialVersions = emptyList())
        val vm = model(repository)
        runCurrent()
        assertEquals(listOf("e1"), repository.versionCalls)
        assertEquals("e1-version", vm.state.value.currentVersions.single().sourceId)
    }

    private fun model(
        repository: MediaRepository,
        prefs: ItemPlaybackPrefsStore = prefs(),
        strategy: String = "",
    ) = DetailViewModel(
        repository, RecordingToastSink(), FakeSettingsRepository(AppSettings(versionStrategy = strategy)), prefs,
        NoopNovumLogger, ApplicationProvider.getApplicationContext(),
        SavedStateHandle(mapOf("itemId" to "series")),
    )

    private fun prefs(onRead: () -> Unit = {}) = ItemPlaybackPrefsStore(
        File.createTempFile("novum-detail-focus", ".json"), Dispatchers.Unconfined,
        namespaceProvider = { onRead(); "focus-test" },
    )

    private class FocusRepository(
        private val initialVersions: List<MediaVersionOption> = versions("e1"),
        private val loadVersions: suspend (String) -> List<MediaVersionOption> = { versions(it) },
        private val beforeEpisodesResponse: suspend (String?) -> Unit = {},
    ) : MediaRepository by NoopMediaRepository {
        val versionCalls = mutableListOf<String>()
        override suspend fun detail(itemId: String) = NovumResult.Success(MediaDetail(
            id = "series", title = "合成剧集", type = "Series", year = null, rating = null,
            officialRating = null, runtimeMinutes = null, overview = null, genres = emptyList(),
            posterUrl = null, backdropUrl = null, isFavorite = false, played = false,
            resumePositionMs = 0, childCount = 5, premiereDate = null, status = null,
            cast = emptyList(), studios = emptyList(),
        ))
        override suspend fun seasons(seriesId: String) = NovumResult.Success(
            listOf(Season("s1", "第一季", 1, 4), Season("s2", "第二季", 2, 1)),
        )
        override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> {
            beforeEpisodesResponse(seasonId)
            return NovumResult.Success(
                if (seasonId == "s2") listOf(episode("e21", 2, versions("e21")))
                else (1..4).map { episode("e$it", 1, if (it == 1) initialVersions else emptyList()) },
            )
        }
        override suspend fun episodeVersions(episodeId: String): NovumResult<List<MediaVersionOption>> {
            versionCalls += episodeId
            return NovumResult.Success(loadVersions(episodeId))
        }
        private fun episode(id: String, season: Int, versions: List<MediaVersionOption>) = Episode(
            id, id, season, 1, false, 0, 45, null, overview = null, versions = versions, seasonId = "s$season",
        )
    }

    private companion object {
        fun versions(id: String) = listOf(MediaVersionOption("$id-version"))
    }
}
