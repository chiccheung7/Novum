package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.PersonDto
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.data.session.Session
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHeroPoolTest {
    private val originalSeed = _heroSeedProvider
    private val sessions = SessionHolder().apply { update(session()) }
    private val pool = HomeHeroPool(sessions)
    private var now = 1_800_000_000_000L
    init { pool.nowMs = { now }; _heroSeedProvider = { 42L } }

    @After fun restoreSeed() { _heroSeedProvider = originalSeed }

    @Test fun enrichmentKeepsWatchedItemsAndBackfillsSixteenFromTheWholeBoundedCatalog() = runTest {
        val candidates = (1..120).map { candidate("movie-$it") }
        var requested = emptyList<String>()
        val result = select(candidates, enrich = { ids ->
            requested = ids
            ids.mapIndexed { index, id -> candidate(id).copy(UserData = UserDataDto(Played = index < 70)) }
        })

        assertEquals(HERO_CANDIDATE_LIMIT, requested.size)
        assertEquals(HERO_LIMIT, result.size)
        assertEquals(HERO_LIMIT, result.map { it.Id }.distinct().size)
        assertTrue(result.any { it.UserData?.Played == true })
    }

    @Test fun outageCacheKeepsTheSameBadgesWithoutRetainingUnusedTracksSourcesOrCast() = runTest {
        val streams = listOf(
            MediaStreamDto(Type = "Audio", Codec = "eac3", Profile = "Atmos"),
            MediaStreamDto(Type = "Video", Codec = "hevc", Height = 2160, VideoRange = "HDR"),
            MediaStreamDto(Type = "Audio", Codec = "aac"),
        ) + List(50) { MediaStreamDto(Type = "Subtitle", Index = it) }
        val full = candidate("movie").copy(
            MediaStreams = streams, MediaSources = listOf(MediaSourceDto(MediaStreams = streams)),
            People = listOf(PersonDto(Name = "Cast")),
        )
        select(listOf(candidate("movie")), enrich = { listOf(full) })
        val cached = select(null, enrich = { null }).single()
        assertEquals(2, cached.MediaStreams.size)
        assertTrue(cached.People.isEmpty() && cached.MediaSources.isEmpty())
        assertEquals(full.toHomeEntry("https://fixture.example", FakeMediaStrings),
            cached.toHomeEntry("https://fixture.example", FakeMediaStrings))
    }

    @Test fun blankEnrichedSynopsisKeepsTheUsefulListSynopsis() = runTest {
        val source = candidate("movie").copy(Overview = "List synopsis")

        val result = select(listOf(source), enrich = { ids ->
            ids.map { candidate(it).copy(Overview = "   ") }
        })

        assertEquals("List synopsis", result.single().Overview)
    }

    @Test fun onlyMoviesAndSeriesQualifyAndBothResumeAndNextUpReserveSeriesIdentity() = runTest {
        val resume = ItemDto(Id = "episode-1", Type = "Episode", SeriesId = "series-resume")
        val nextUp = ItemDto(Id = "episode-2", Type = "Episode", SeriesId = "series-next")
        val reserved = listOf(resume, nextUp, candidate("movie-resume")).mapNotNull { it.heroIdentity() }.toSet()
        val result = select(listOf(
            candidate("series-resume").copy(Type = "Series"), candidate("series-next").copy(Type = "Series"),
            candidate("movie-resume"), candidate("episode-3").copy(Type = "Episode"),
            candidate("unknown").copy(Type = null), candidate("keep"),
        ), reserved = reserved)
        assertEquals(listOf("keep"), result.map { it.Id })
    }

    @Test fun progressRefreshKeepsWatchedItemsInOrderAndRemovesOnlyReservedItems() = runTest {
        val source = (1..40).map { candidate("movie-$it") }
        val initial = select(source)
        _heroSeedProvider = { 900L }
        assertEquals(initial, select(source.reversed()))
        val watchedId = initial[0].Id
        val resumedId = initial[1].Id!!
        val updated = select(source, reserved = setOf(resumedId), enrich = { ids ->
            ids.map { id -> candidate(id).copy(UserData = UserDataDto(Played = id == watchedId)) }
        })
        assertEquals(HERO_LIMIT, updated.size)
        val priorOrderWithoutReservation = initial.filterNot { it.Id == resumedId }.map { it.Id }
        assertEquals(priorOrderWithoutReservation, updated.take(priorOrderWithoutReservation.size).map { it.Id })
        assertTrue(updated.any { it.Id == watchedId && it.UserData?.Played == true })
        assertTrue(updated.none { it.Id == resumedId })
    }

    @Test fun explicitRefreshAndTtlReplaceThePoolWhileRecentExposureDiscouragesRepeats() = runTest {
        val source = (1..70).map { candidate("movie-$it") }
        val initial = select(source)
        val refreshed = select(source, force = true)
        assertFalse(initial == refreshed)
        assertTrue(refreshed.count { item -> initial.any { it.Id == item.Id } } < HERO_LIMIT)
        assertEquals(refreshed, select(source))
        now += HERO_POOL_TTL_MS
        assertFalse(refreshed == select(source))
    }

    @Test fun transientSourceFailureKeepsTheLastPoolButSuccessfulEmptyAndSourceChangesDoNot() = runTest {
        val initial = select(listOf(candidate("movie")))
        now += HERO_POOL_TTL_MS * 2
        assertEquals(initial, select(null))
        assertTrue(select(null, sourceId = "another-source").isEmpty())
        assertTrue(select(emptyList()).isEmpty())
        assertTrue(select(null).isEmpty())
    }

    @Test fun fullCatalogDropsVanishedMembersSoNewUnwatchedItemsCanBackfillWithoutLosingOutageCache() = runTest {
        val originalSource = (1..HERO_CANDIDATE_LIMIT).map { candidate("old-$it") }
        val initial = select(originalSource)
        assertEquals(HERO_LIMIT, initial.size)
        // A failed source request has no membership information; retain the pool.
        assertEquals(initial, select(null, enrich = { null }))

        val newSource = listOf(candidate("new-unwatched")) + originalSource.drop(1)
        var enrichedIds = emptyList<String>()
        val updated = select(newSource, enrich = { ids ->
            enrichedIds = ids
            ids.map { id -> candidate(id).copy(UserData = UserDataDto(Played = id.startsWith("old-"))) }
        })

        assertEquals(HERO_CANDIDATE_LIMIT, enrichedIds.size)
        assertTrue("A fresh item must enter a previously full catalog", "new-unwatched" in enrichedIds)
        assertFalse("A successful source response removes vanished members", "old-1" in enrichedIds)
        assertEquals(HERO_LIMIT, updated.size)
        assertTrue("The selected pool cannot retain a vanished catalog member",
            updated.none { it.Id == "old-1" })
        assertTrue(updated.all { it.Id in newSource.mapNotNull(ItemDto::Id) })
        assertFalse(updated.any { it.Id == "old-1" })
        assertEquals(updated, select(null, enrich = { null }))
    }

    @Test fun loggedOutOrReloggedAccountCannotReadAPreviousSessionPool() = runTest {
        val owner = sessions.capture()
        assertEquals(1, select(listOf(candidate("private-movie"))).size)
        sessions.update(null)
        assertTrue(select(null, owner = owner).isEmpty())
        sessions.update(session())
        assertTrue(select(null).isEmpty())
    }

    @Test fun watchedCandidatesRemainAvailableWithoutASeparateFilter() = runTest {
        val watched = candidate("rewatch").copy(UserData = UserDataDto(Played = true))
        assertEquals(listOf("rewatch"), select(listOf(watched)).map { it.Id })
        assertEquals(listOf("rewatch"), select(null).map { it.Id })
    }

    @Test fun enrichmentCannotInjectItemsAndKnownAnimationNeverReentersThroughSparseMetadata() = runTest {
        val source = listOf(candidate("keep"), candidate("animated").copy(Tags = listOf("Anime")))
        val result = select(source, enrich = { listOf(candidate("injected"), candidate("keep")) })
        assertEquals(listOf("keep"), result.map { it.Id })
        assertTrue(select(listOf(candidate("keep").copy(Tags = listOf("Anime"))), enrich = { emptyList() }).isEmpty())
    }

    @Test fun weightedSamplingPrefersFreshUnwatchedAndUnexposedItemsWithoutHardRatingCutoffs() {
        val fresh = candidate("fresh").copy(DateCreated = "2027-01-15T00:00:00Z", CommunityRating = 1f)
        val watched = candidate("watched").copy(UserData = UserDataDto(Played = true), CommunityRating = 10f)
        val exposed = candidate("exposed").copy(CommunityRating = 10f)
        val winners = (1L..300L).map { seed ->
            _heroSeedProvider = { seed }
            weightedHeroOrder(listOf(fresh, watched, exposed), now, mapOf("exposed" to now)).first().Id
        }
        assertTrue(winners.count { it == "fresh" } > winners.count { it == "watched" })
        assertTrue(winners.count { it == "fresh" } > winners.count { it == "exposed" })
        assertTrue(winners.containsAll(listOf("fresh", "watched", "exposed")))
    }

    private suspend fun select(
        source: List<ItemDto>?, sourceId: String = "source",
        force: Boolean = false, reserved: Set<String> = emptySet(), owner: SessionSnapshot = sessions.capture(),
        enrich: suspend (List<String>) -> List<ItemDto>? = { emptyList() },
    ) = pool.select(owner, sourceId, force, source, reserved, enrich)

    private fun candidate(id: String) = ItemDto(Id = id, Type = "Movie", Name = id, BackdropImageTags = listOf("background"))
    private fun session() = Session("https://fixture.example", "fixture-token", "user", "user", "Fixture", "device")
}
