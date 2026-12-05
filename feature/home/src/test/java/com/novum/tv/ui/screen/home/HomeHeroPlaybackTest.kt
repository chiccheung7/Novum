package com.novum.tv.ui.screen.home

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.Episode
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.Season
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeHeroPlaybackTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun moviesAndEpisodesUseTheirOwnIdsWithoutResolvingTheSeries() = runTest {
        val repository = HeroPlaybackRepository()
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(HomeEntry("movie", "电影", type = "Movie"), played::add)
        viewModel.playHero(HomeEntry("episode", "分集", type = "Episode", seriesId = "series"), played::add)

        assertEquals(listOf("movie", "episode"), played)
        assertTrue(repository.queries.isEmpty())
    }

    @Test
    fun seriesResumesTheNextUpEpisodeWithoutReplacingItWithTheSeriesId() = runTest {
        val repository = HeroPlaybackRepository().apply {
            nextUp = NovumResult.Success(episode("in-progress", progressMs = 32_000L))
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertEquals(listOf("in-progress"), played)
        assertEquals(listOf("nextUp:series"), repository.queries)
        assertNull(viewModel.heroPlaybackError.value)
    }

    @Test
    fun noNextUpUsesTheFirstUnplayedEpisodeInTheDefaultUnplayedSeason() = runTest {
        val repository = HeroPlaybackRepository().apply {
            seasonResult = NovumResult.Success(listOf(
                Season("special", "特别篇", 0, 1, 0),
                Season("season-1", "第一季", 1, 2, 0),
                Season("season-2", "第二季", 2, 2, 1),
            ))
            episodeResult = NovumResult.Success(listOf(episode("watched", played = true), episode("unwatched")))
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertEquals(listOf("unwatched"), played)
        assertEquals(listOf("nextUp:series", "seasons:series", "episodes:series:season-2"), repository.queries)
    }

    @Test
    fun aWatchedSeriesReplaysTheFirstEpisodeOfTheFirstRegularSeason() = runTest {
        val repository = HeroPlaybackRepository().apply {
            seasonResult = NovumResult.Success(listOf(
                Season("special", "特别篇", 0, 1, 0),
                Season("season-1", "第一季", 1, 2, 0),
            ))
            episodeResult = NovumResult.Success(listOf(episode("first", played = true), episode("second", played = true)))
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertEquals(listOf("first"), played)
        assertEquals("episodes:series:season-1", repository.queries.last())
    }

    @Test
    fun aMissingSeasonListFallsBackToTheSeriesEpisodeQuery() = runTest {
        val repository = HeroPlaybackRepository().apply {
            seasonResult = NovumResult.Success(emptyList())
            episodeResult = NovumResult.Success(listOf(episode("first")))
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertEquals(listOf("first"), played)
        assertEquals("episodes:series:null", repository.queries.last())
    }

    @Test
    fun aFailedNextUpStillAllowsTheDefaultEpisodeFallback() = runTest {
        val repository = HeroPlaybackRepository().apply {
            nextUp = NovumResult.Failure(NovumError.Network())
            episodeResult = NovumResult.Success(listOf(episode("first")))
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertEquals(listOf("first"), played)
        assertNull(viewModel.heroPlaybackError.value)
    }

    @Test
    fun anUnauthorizedNextUpStopsResolutionAndExposesTheError() = runTest {
        val repository = HeroPlaybackRepository().apply {
            nextUp = NovumResult.Failure(NovumError.Unauthorized())
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertTrue(played.isEmpty())
        assertTrue(viewModel.heroPlaybackError.value is NovumError.Unauthorized)
        assertEquals(listOf("nextUp:series"), repository.queries)
    }

    @Test
    fun anEpisodeLoadFailureCanBeShownAndTheSamePlayButtonCanRetry() = runTest {
        val repository = HeroPlaybackRepository().apply {
            episodeResult = NovumResult.Failure(NovumError.Network())
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()
        assertTrue(played.isEmpty())
        assertTrue(viewModel.heroPlaybackError.value is NovumError.Network)
        viewModel.consumeHeroPlaybackError()
        assertNull(viewModel.heroPlaybackError.value)

        repository.episodeResult = NovumResult.Success(listOf(episode("retry-target")))
        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()
        assertEquals(listOf("retry-target"), played)
        assertNull(viewModel.heroPlaybackError.value)
    }

    @Test
    fun aSeriesWithNoPlayableEpisodesExposesAnErrorAndNeverRoutesTheSeriesToPlayer() = runTest {
        val viewModel = HomeViewModel(HeroPlaybackRepository(), NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        advanceUntilIdle()

        assertTrue(played.isEmpty())
        assertEquals(
            NovumError.PlaybackUnavailable(NovumError.PlaybackFailure.SourceUnavailable),
            viewModel.heroPlaybackError.value,
        )
    }

    @Test
    fun repeatedPlayClicksWhileResolvingNavigateOnlyOnce() = runTest {
        val pending = CompletableDeferred<NovumResult<Episode?>>()
        val repository = object : HeroPlaybackRepository() {
            override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> {
                queries += "nextUp:$seriesId"
                return pending.await()
            }
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        viewModel.playHero(seriesEntry, played::add)
        pending.complete(NovumResult.Success(episode("target")))
        advanceUntilIdle()

        assertEquals(listOf("target"), played)
        assertEquals(listOf("nextUp:series"), repository.queries)
    }

    @Test
    fun leavingHomePreventsALateNonCooperativeResponseFromNavigatingOrReplacingANewTarget() = runTest {
        val pending = CompletableDeferred<NovumResult<Episode?>>()
        val repository = object : HeroPlaybackRepository() {
            override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> =
                withContext(NonCancellable) { pending.await() }
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        viewModel.cancelHeroPlayback()
        viewModel.playHero(HomeEntry("movie", "电影", type = "Movie"), played::add)
        pending.complete(NovumResult.Success(episode("stale")))
        advanceUntilIdle()

        assertEquals(listOf("movie"), played)
        assertNull(viewModel.heroPlaybackError.value)
    }

    @Test
    fun playingADifferentHeroCancelsThePendingSeriesInsteadOfIgnoringTheNewChoice() = runTest {
        val pending = CompletableDeferred<NovumResult<Episode?>>()
        val repository = object : HeroPlaybackRepository() {
            override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> =
                withContext(NonCancellable) { pending.await() }
        }
        val viewModel = HomeViewModel(repository, NoopAuthRepository)
        val played = mutableListOf<String>()

        viewModel.playHero(seriesEntry, played::add)
        viewModel.playHero(HomeEntry("new-movie", "新电影", type = "Movie"), played::add)
        pending.complete(NovumResult.Success(episode("stale")))
        advanceUntilIdle()

        assertEquals(listOf("new-movie"), played)
    }

    private val seriesEntry = HomeEntry("series", "剧集", type = "Series")
}

private open class HeroPlaybackRepository : MediaRepository by NoopMediaRepository {
    val queries = mutableListOf<String>()
    var nextUp: NovumResult<Episode?> = NovumResult.Success(null)
    var seasonResult: NovumResult<List<Season>> = NovumResult.Success(listOf(Season("season-1", "第一季", 1, 2)))
    var episodeResult: NovumResult<List<Episode>> = NovumResult.Success(emptyList())

    override suspend fun feed(): NovumResult<HomeFeed> = NovumResult.Success(
        HomeFeed(hero = emptyList(), resume = null, nextUp = null, latest = emptyList()),
    )

    override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> {
        queries += "nextUp:$seriesId"
        return nextUp
    }

    override suspend fun seasons(seriesId: String): NovumResult<List<Season>> {
        queries += "seasons:$seriesId"
        return seasonResult
    }

    override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> {
        queries += "episodes:$seriesId:$seasonId"
        return episodeResult
    }
}

private fun episode(id: String, played: Boolean = false, progressMs: Long = 0L): Episode = Episode(
    id = id,
    title = id,
    seasonIndex = 1,
    index = 1,
    played = played,
    progressMs = progressMs,
    runtimeMinutes = 45,
    imageUrl = null,
    overview = null,
)
