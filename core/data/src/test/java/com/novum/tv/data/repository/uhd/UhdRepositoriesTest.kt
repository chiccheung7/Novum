package com.novum.tv.data.repository.uhd

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.repository.DefaultMediaRepository
import com.novum.tv.data.repository.ProviderMediaRepository
import com.novum.tv.data.repository.PlaybackProgressSync
import com.novum.tv.data.repository.UhdFeaturesRepository
import com.novum.tv.data.repository.UhdLibraryModeStore
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.preferredVersion
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopNovumLogger
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UhdRepositoriesTest {
    @Test fun favoriteSortingCapabilityFollowsTheActiveProviderWithoutScanningTheCatalog() {
        val fixture = Fixture { error("Capabilities must not make HTTP requests") }
        val provider = fixture.provider()
        assertFalse(fixture.media().supportsFavoriteSorting())
        assertFalse(provider.supportsFavoriteSorting())
        fixture.sessions.update(Session("https://emby.example", "token", "user", "", "", "device"))
        assertTrue(provider.supportsFavoriteSorting())
        assertTrue(fixture.requests.isEmpty())
    }

    @Test fun queuedNativeActionsCannotBorrowTheNextAccountsCredentials() = runTest {
        val fixture = Fixture { error("An action from the previous login must not reach HTTP") }
        val io = StandardTestDispatcher(testScheduler)
        val media = fixture.media(io)
        val playback = fixture.playback(io = io)
        val favorite = async(start = CoroutineStart.UNDISPATCHED) {
            media.setFavorite(UhdMediaId.encode("movie", "movie-raw"), true)
        }
        val plan = async(start = CoroutineStart.UNDISPATCHED) {
            playback.plan(UhdMediaId.encode("movie", "movie-raw"))
        }
        fixture.sessions.update(Session("https://next.example", "next-fixture", "", "", "", "device", ServiceKind.UhdNow))
        runCurrent()

        assertTrue((favorite.await() as NovumResult.Failure).error is NovumError.Unauthorized)
        assertTrue((plan.await() as NovumResult.Failure).error is NovumError.Unauthorized)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test fun nativeSearchExposesAllReturnedResultsAcrossLocalPages() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("normal")
            request.url.encodedPath.endsWith("/library/search") ->
                """{"items":[${media("one")},${media("two")},${media("three")}],"truncated":true}"""
            else -> error("Unexpected search endpoint")
        } }
        val repository = fixture.media()
        val first = (repository.items(null, 0, 2, searchTerm = "sample") as NovumResult.Success).value
        val second = (repository.items(null, 2, 2, searchTerm = "sample") as NovumResult.Success).value

        assertEquals(listOf("one", "two"), first.items.map { UhdMediaId.decode(it.id)!!.rawId })
        assertEquals(true, first.hasMore)
        assertEquals(listOf("three"), second.items.map { UhdMediaId.decode(it.id)!!.rawId })
        assertEquals(false, second.hasMore)
        assertEquals(1, second.receivedCount)
        assertFalse(first.totalIsExact)
        assertFalse(second.totalIsExact)
        assertEquals("Local pages share one server search response", 1,
            fixture.requests.count { it.url.encodedPath.endsWith("/library/search") })
    }

    @Test fun nativeSearchKeepsItsSnapshotAcrossPagesAndRefreshesForANewSubmissionOrAccount() = runBlocking {
        var catalog = listOf("one", "two", "three")
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("normal")
            request.url.encodedPath.endsWith("/library/search") ->
                """{"items":[${catalog.joinToString(",") { media(it) }}],"truncated":false}"""
            else -> error("Unexpected search endpoint")
        } }
        val repository = fixture.media()
        val first = (repository.items(null, 0, 2, searchTerm = "sample") as NovumResult.Success).value
        catalog = listOf("inserted", "one", "two", "three")
        val second = (repository.items(null, 2, 2, searchTerm = "sample") as NovumResult.Success).value
        assertEquals(listOf("one", "two", "three"), (first.items + second.items).map { UhdMediaId.decode(it.id)!!.rawId })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/library/search") })

        val refreshed = (repository.items(null, 0, 2, searchTerm = "sample") as NovumResult.Success).value
        assertEquals(listOf("inserted", "one"), refreshed.items.map { UhdMediaId.decode(it.id)!!.rawId })
        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/library/search") })

        fixture.sessions.update(Session("https://other.example", "other-credential", "", "", "", "device", ServiceKind.UhdNow))
        catalog = listOf("other-one", "other-two", "other-three")
        val other = (repository.items(null, 2, 2, searchTerm = "sample") as NovumResult.Success).value
        assertEquals(listOf("other-three"), other.items.map { UhdMediaId.decode(it.id)!!.rawId })
        assertEquals(3, fixture.requests.count { it.url.encodedPath.endsWith("/library/search") })
    }

    @Test fun nativeLinePickerProbesEachAccessOriginAndRanksByApiLatency() = runBlocking {
        val fixture = Fixture { request ->
            assertEquals("/api/v1/stream/playback/domains", request.url.encodedPath)
            // The second origin deliberately responds more slowly so this checks
            // measured ordering instead of merely reflecting the API's sort_order.
            if (request.url.host == "second.example") Thread.sleep(120)
            """[{"id":"second","domain":"https://second.example","name":"Second","sort_order":20},{"id":"first","domain":"https://first.example","name":"First","sort_order":1}]"""
        }
        val lines = fixture.lines().lines()
        assertEquals(listOf("First", "Second"), lines.map { it.name })
        assertTrue(lines.all { it.latencyMs in 1 until Long.MAX_VALUE })
        assertTrue("Expected the slower origin to have greater API latency: $lines", lines[0].latencyMs < lines[1].latencyMs)
        assertEquals(3, fixture.requests.size)
        assertEquals(3, fixture.requests.count { it.url.encodedPath.endsWith("/playback/domains") })
        assertEquals(2, fixture.requests.count { it.url.host != "access.example" })
    }

    @Test fun nativeBrowseUsesSelectedAccessLineAndKeepsOriginalAccountIdentity() = runBlocking {
        val fixture = Fixture { request ->
            assertEquals("selected-access.example", request.url.host)
            when {
                request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("normal")
                else -> """{"items":[]}"""
            }
        }
        val owner = fixture.sessions.capture()
        val namespace = owner.playbackPrefsNamespace()
        fixture.sessions.setUhdAccessLine(owner, "https://selected-access.example")
        assertTrue(fixture.media().libraries() is NovumResult.Success)
        assertSame(owner, fixture.sessions.capture())
        assertEquals(namespace, fixture.sessions.playbackPrefsNamespace())
        assertTrue(fixture.requests.any { it.url.encodedPath.endsWith("/library/collections") && it.url.queryParameter("mode") == "normal" })
    }

    @Test fun accountModeIsCachedForCollectionsAndSearch() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("anime")
            request.url.encodedPath.endsWith("/library/collections") -> """{"items":[]}"""
            request.url.encodedPath.endsWith("/library/search") -> """{"items":[],"truncated":false}"""
            else -> error("Unexpected native endpoint: ${request.url.encodedPath}")
        } }
        val repository = fixture.media()
        assertTrue(repository.libraries() is NovumResult.Success)
        assertTrue(repository.items(parentId = null, startIndex = 0, limit = 20, sortBy = "SortName",
            ascending = true, searchTerm = "sample") is NovumResult.Success)

        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/me/library") })
        assertEquals(listOf("anime", "anime"), fixture.requests
            .filter { it.url.encodedPath.endsWith("/library/collections") || it.url.encodedPath.endsWith("/library/search") }
            .map { it.url.queryParameter("mode") })
    }

    @Test fun cachedModeDoesNotCrossSessionSnapshots() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary(
                if (request.url.host == "access.example") "anime" else "normal",
            )
            request.url.encodedPath.endsWith("/library/collections") -> """{"items":[]}"""
            else -> error("Unexpected native endpoint: ${request.url.encodedPath}")
        } }
        assertTrue(fixture.media().libraries() is NovumResult.Success)
        fixture.sessions.update(Session("https://next.example", "next-credential", "", "", "", "device", ServiceKind.UhdNow))
        assertTrue(fixture.media().libraries() is NovumResult.Success)

        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/me/library") })
        assertEquals(listOf("anime", "normal"), fixture.requests
            .filter { it.url.encodedPath.endsWith("/library/collections") }
            .map { it.url.queryParameter("mode") })
    }

    @Test fun calendarOnlyRequestsTheSelectedDayWithCachedAccountMode() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("anime")
            request.url.encodedPath.endsWith("/library/calendar/items") -> """{"items":[
                {"id":"show","type":"tv","schedule":{"air_date":"2026-12-11","estimated":true}}
            ]}"""
            else -> error("Unexpected native endpoint: ${request.url.encodedPath}")
        } }
        val features = fixture.features()
        assertTrue(features.librarySettings() is NovumResult.Success)
        val selectedDays = listOf(5, 6, 7, 1)
        selectedDays.forEach { day ->
            val media = (features.calendar(day) as NovumResult.Success).value.single()
            assertEquals("预计 · 2026-12-11", media.subtitle)
        }

        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/me/library") })
        val calendarRequests = fixture.requests.filter { it.url.encodedPath.contains("/library/calendar/") }
        assertEquals(selectedDays.map { it.toString() }, calendarRequests.map { it.url.queryParameter("weekday") })
        calendarRequests.forEach { request ->
            assertTrue(request.url.encodedPath.endsWith("/library/calendar/items"))
            assertEquals("anime", request.url.queryParameter("mode"))
        }
    }

    @Test fun providerRejectsAnOldNativeRouteAfterSwitchingToEmbyBeforeAnyRequest() = runBlocking {
        val fixture = Fixture { error("No native endpoint may run") }
        val provider = fixture.provider()
        assertTrue(provider.supportsNativeFeatures())
        fixture.sessions.update(Session("https://emby.example", "emby-fixture", "user", "name", "Emby", "device"))
        val series = UhdMediaId.encode("tv", "series-raw")
        val result = provider.detail(series) as NovumResult.Failure
        assertTrue(result.error is NovumError.Unauthorized)
        assertTrue(provider.seasons(series) is NovumResult.Failure)
        assertTrue(provider.items(UhdMediaId.encode("collection", "library"), 0, 30) is NovumResult.Failure)
        assertTrue(provider.setFavorite(series, true) is NovumResult.Failure)
        assertTrue(fixture.requests.isEmpty())
        assertFalse(provider.supportsNativeFeatures())
    }

    @Test fun nativeRepositoryCannotBorrowAnEmbySessionsTokenEvenWithANativeId() = runBlocking {
        val fixture = Fixture { error("Wrong protocol must never reach HTTP") }
        fixture.sessions.update(Session("https://emby.example", "emby-fixture", "user", "name", "Emby", "device"))
        assertTrue(fixture.media().libraries() is NovumResult.Failure)
        assertTrue(fixture.playback().plan(UhdMediaId.encode("movie", "movie")) is NovumResult.Failure)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test fun nativeEpisodeDetailAndSpecialSeasonKeepTheirDifferentOpaqueIds() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/episodes/episode-raw") -> """{"series":${media("series-raw")},"season":{"id":"special-season","season_number":0},"episode":{"id":"episode-raw","media_id":"series-raw","season_id":"special-season","episode_number":2,"title":"Special","duration":1800,"user_state":{"played":false,"position_ms":12000}}}"""
            request.url.encodedPath.endsWith("/assets") -> """{"videos":[],"subtitles":[]}"""
            request.url.encodedPath.endsWith("/credits") -> {
                assertEquals("/api/v1/stream/media/series-raw/credits", request.url.encodedPath)
                """{"items":[{"person_id":"person-raw","name":"Actor","role":"actor"}],"next_cursor":null}"""
            }
            request.url.encodedPath.endsWith("/seasons") -> """{"items":[{"id":"special-season","media_id":"series-raw","season_number":0,"total_episodes":1,"user_state":{"played":false}}]}"""
            request.url.encodedPath.endsWith("/episodes") -> {
                assertEquals("/api/v1/stream/tv/series-raw/seasons/special-season/episodes", request.url.encodedPath)
                """{"page":1,"page_size":100,"total":1,"items":[{"id":"episode-raw","media_id":"series-raw","season_id":"special-season","episode_number":2,"title":"Special","duration":1800,"user_state":{"played":false,"position_ms":12000}}]}"""
            }
            else -> error("Unexpected native endpoint")
        } }
        val repository = fixture.media()
        val detail = (repository.detail(UhdMediaId.encode("episode", "episode-raw")) as NovumResult.Success).value
        assertEquals("Title", detail.seriesTitle)
        assertEquals("Series", detail.seriesId?.let { if (UhdMediaId.decode(it)?.kind == "tv") "Series" else null })
        assertEquals("series-raw", UhdMediaId.decode(detail.seriesId!!)?.rawId)
        assertEquals(0, detail.seasonIndex)
        assertEquals(12000L, detail.resumePositionMs)
        assertNull(detail.isFavorite)
        assertEquals(30, detail.runtimeMinutes)
        assertEquals("person-raw", UhdMediaId.decode(detail.cast.single().id!!)?.rawId)
        val series = UhdMediaId.encode("tv", "series-raw")
        val season = (repository.seasons(series) as NovumResult.Success).value.single()
        assertEquals("special-season", UhdMediaId.decode(season.id)?.rawId)
        val episode = (repository.episodes(series, season.id) as NovumResult.Success).value.single()
        assertEquals(0, episode.seasonIndex)
        assertEquals(season.id, episode.seasonId)
        assertTrue(fixture.requests.none { it.url.encodedPath.contains("/Users/") })
    }

    @Test fun cursorPaginationUsesOpaqueCursorAndDoesNotInventTotal() = runBlocking {
        val fixture = Fixture { request ->
            assertEquals("/api/v1/stream/library/collections/collection-raw/items", request.url.encodedPath)
            assertNull(request.url.queryParameter("mode"))
            if (request.url.queryParameter("cursor") == null) """{"items":[${media("one")}],"next_cursor":"opaque:+/="}"""
            else {
                assertEquals("opaque:+/=", request.url.queryParameter("cursor"))
                """{"items":[${media("two")}],"next_cursor":null}"""
            }
        }
        val repository = fixture.media()
        val collection = UhdMediaId.encode("collection", "collection-raw")
        val first = (repository.items(collection, 0, 1) as NovumResult.Success).value
        assertEquals(true, first.hasMore)
        assertFalse(first.totalIsExact)
        val second = (repository.items(collection, 1, 1) as NovumResult.Success).value
        assertEquals(false, second.hasMore)
        assertTrue(second.totalIsExact)
        assertEquals(2, second.total)
        assertEquals("two", UhdMediaId.decode(second.items.single().id)?.rawId)
        assertEquals(2, fixture.requests.size)
    }

    @Test fun cursorLoopsAcrossFullPagesStopBeforeTheGridCanRequestAnotherDuplicate() = runBlocking {
        for (loop in listOf(listOf("A", "A"), listOf("A", "B", "A"))) {
            val cursors = loop.iterator()
            val fixture = Fixture { """{"items":[${media("one")}],"next_cursor":"${cursors.next()}"}""" }
            val repository = fixture.media()
            val collection = UhdMediaId.encode("collection", "library")
            repeat(loop.size - 1) { assertTrue(repository.items(collection, it, 1) is NovumResult.Success) }
            val result = repository.items(collection, loop.lastIndex, 1) as NovumResult.Failure
            assertTrue(result.error is NovumError.Parse)
            assertEquals(loop.size, fixture.requests.size)
        }
    }

    @Test fun cursorPageRetainsTheTailWhenTheServerIgnoresALimit() = runBlocking {
        val fixture = Fixture { """{"items":[${media("one")},${media("two")},${media("three")}]}""" }
        val repository = fixture.media()
        val collection = UhdMediaId.encode("collection", "library")
        val first = (repository.items(collection, 0, 2) as NovumResult.Success).value
        assertEquals(true, first.hasMore)
        assertTrue(first.totalIsExact)
        val second = (repository.items(collection, 2, 2) as NovumResult.Success).value
        assertEquals(false, second.hasMore)
        assertEquals(3, second.total)
        assertEquals("three", UhdMediaId.decode(second.items.single().id)?.rawId)
    }

    @Test fun shortAndOverlappingEpisodePagesKeepTheLastEpisodeAndUniqueKeys() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/seasons") ->
                """{"items":[{"id":"s1","season_number":1},{"id":"s1","season_number":1}]}"""
            request.url.queryParameter("page") == "1" -> """{"items":[{"id":"e1"},{"id":"e2"}],"total":4}"""
            else -> """{"items":[{"id":"e2"},{"id":"e3"}],"total":4}"""
        } }
        val repository = fixture.media()
        val series = UhdMediaId.encode("tv", "series")
        val season = (repository.seasons(series) as NovumResult.Success).value.single()
        val episodes = (repository.episodes(series, season.id) as NovumResult.Success).value
        assertEquals(listOf("e1", "e2", "e3"), episodes.map { UhdMediaId.decode(it.id)?.rawId })
        assertEquals(listOf("1", "2"), fixture.requests.mapNotNull { it.url.queryParameter("page") })
    }

    @Test fun repeatedEpisodePageStopsWithoutFetchingTheEntireReportedTotal() = runBlocking {
        val fixture = Fixture { request ->
            if (request.url.encodedPath.endsWith("/seasons")) """{"items":[{"id":"s1","season_number":1}]}"""
            else """{"items":[{"id":"e1"}],"total":400}"""
        }
        val episodes = (fixture.media().episodes(UhdMediaId.encode("tv", "series"), null) as NovumResult.Success).value
        assertEquals(1, episodes.size)
        assertEquals(listOf("1", "2"), fixture.requests.mapNotNull { it.url.queryParameter("page") })
    }

    @Test fun completedNativeItemsDiscardStaleResumePositionsForRewatch() = runBlocking {
        for ((played, position, expected) in listOf(Triple(true, 90_000L, 0L),
            Triple(false, 12_000L, 12_000L), Triple(false, -1L, 0L))) {
            val episode = """{"id":"episode-raw","episode_number":1,"title":"Episode",
                "user_state":{"played":$played,"position_ms":$position}}"""
            val fixture = Fixture { request -> when {
                request.url.encodedPath.endsWith("/episodes/episode-raw") ->
                    """{"series":${media("series-raw")},"season":{"season_number":1},"episode":$episode}"""
                request.url.encodedPath.endsWith("/movies/movie-raw") ->
                    """{"id":"movie-raw","title":"Movie","user_state":{"played":$played,"position_ms":$position}}"""
                request.url.encodedPath.endsWith("/assets") -> """{"videos":[],"subtitles":[]}"""
                request.url.encodedPath.endsWith("/credits") -> """{"items":[]}"""
                request.url.encodedPath.endsWith("/seasons") ->
                    """{"items":[{"id":"season-raw","season_number":1}]}"""
                request.url.encodedPath.endsWith("/episodes") -> """{"items":[$episode],"total":1}"""
                else -> error("Unexpected rewatch endpoint")
            } }
            val repository = fixture.media()
            for (id in listOf(UhdMediaId.encode("movie", "movie-raw"), UhdMediaId.encode("episode", "episode-raw"))) {
                val detail = (repository.detail(id) as NovumResult.Success).value
                assertEquals(played, detail.played)
                assertEquals(expected, detail.resumePositionMs)
            }
            val listed = (repository.episodes(UhdMediaId.encode("tv", "series-raw"), null) as NovumResult.Success).value.single()
            assertEquals(played, listed.played)
            assertEquals(expected, listed.progressMs)
        }
    }

    @Test fun planUsesResolvedDomainAndReportsActualSelectedAssetWithoutTokenUrls() = runBlocking {
        val fixture = playbackFixture()
        val repository = fixture.playback()
        val item = UhdMediaId.encode("movie", "movie-raw")
        val plan = (repository.plan(item, mediaSourceId = "asset-two") as NovumResult.Success).value
        assertEquals("https://delivery.example/play/video/two", plan.url)
        assertEquals("https://delivery.example", plan.authorizationOrigin)
        assertEquals("asset-two", plan.mediaSourceId)
        assertEquals("https://delivery.example/play/subtitle/sub", plan.subtitles.single().url)
        assertFalse(plan.url.contains("fixture-credential"))
        val reporter = repository.sessionReporter()
        reporter.reportStarted(item, 5000, plan.method, plan.playSessionId)
        reporter.reportStopped(item, 7000, plan.method, plan.playSessionId)
        val reports = fixture.requests.filter { it.url.encodedPath.contains("/playback/progress") || it.url.encodedPath.contains("/playback/stopped") }
        assertEquals(2, reports.size)
        reports.forEach { request ->
            val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            assertEquals("movie-raw", body["item_id"]!!.jsonPrimitive.content)
            assertEquals("asset-two", body["asset_id"]!!.jsonPrimitive.content)
            assertEquals("fixture-credential", request.header("Authorization"))
            assertEquals("access.example", request.url.host)
        }
        assertEquals("/api/v1/stream/playback/stopped", reports.last().url.encodedPath)
    }

    @Test fun naturalPlaybackCompletionUsesFinishedEndpoint() = runBlocking {
        val fixture = playbackFixture()
        val repository = fixture.playback()
        val item = UhdMediaId.encode("movie", "movie-raw")
        val plan = (repository.plan(item) as NovumResult.Success).value
        val reporter = repository.sessionReporter()

        reporter.reportStarted(item, 0, plan.method, plan.playSessionId)
        reporter.reportFinished(item, 120_000, plan.method, plan.playSessionId)

        val paths = fixture.requests.map { it.url.encodedPath }
        assertTrue(paths.any { it.endsWith("/playback/progress") })
        assertTrue(paths.any { it.endsWith("/playback/finished") })
        assertFalse(paths.any { it.endsWith("/playback/stopped") })
    }

    @Test fun returningToNativeDetailSkipsAssetsAndCreditsForEveryMediaKind() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/episodes/ep") ->
                """{"episode":{"user_state":{"played":false,"position_ms":12000,"favorite":true}}}"""
            request.url.encodedPath.endsWith("/movies/movie") ->
                """{"user_state":{"played":true,"position_ms":12000}}"""
            request.url.encodedPath.endsWith("/tv/series") -> """{"user_state":{"favorite":false}}"""
            else -> error("Unexpected refresh request")
        } }
        val repo = fixture.provider()
        val episode = (repo.watchState(UhdMediaId.encode("episode", "ep")) as NovumResult.Success).value
        assertEquals(12_000L, episode.resumePositionMs)
        assertEquals(true, episode.isFavorite)
        val movie = (repo.watchState(UhdMediaId.encode("movie", "movie")) as NovumResult.Success).value
        assertTrue(movie.played)
        assertEquals(0L, movie.resumePositionMs)
        assertNull(movie.isFavorite)
        val series = (repo.watchState(UhdMediaId.encode("tv", "series")) as NovumResult.Success).value
        assertEquals(false, series.isFavorite)
        assertTrue(repo.watchState("emby-id") is NovumResult.Failure)
        assertEquals(3, fixture.requests.size)
    }

    @Test fun nativeWatchReadsWaitForQueuedStopAndFinishReports() = runBlocking {
        for (finished in listOf(false, true)) {
            val position = AtomicLong(1_000L)
            val played = AtomicBoolean(false)
            val fixture = watchStateFixture { request ->
                if (request.url.encodedPath.contains("/playback/")) {
                    position.set(if (finished) 0L else 7_000L)
                    played.set(finished)
                }
                """{"id":"movie-raw","title":"Movie","user_state":{"played":${played.get()},"position_ms":${position.get()}}}"""
            }
            val io = PausingDispatcher()
            val playback = fixture.playback(io = io)
            val item = UhdMediaId.encode("movie", "movie-raw")
            val plan = (playback.plan(item) as NovumResult.Success).value
            val reporter = playback.sessionReporter()
            val media = fixture.media()
            io.paused = true
            val report = async(start = CoroutineStart.UNDISPATCHED) {
                if (finished) reporter.reportFinished(item, 120_000L, plan.method, plan.playSessionId)
                else reporter.reportStopped(item, 7_000L, plan.method, plan.playSessionId)
            }
            val read = async(start = CoroutineStart.UNDISPATCHED) { media.detail(item) }
            val watch = async(start = CoroutineStart.UNDISPATCHED) { media.watchState(item) }
            val home = async(start = CoroutineStart.UNDISPATCHED) { media.feed() }
            try {
                withTimeout(5_000L) {
                    assertTrue(media.libraries() is NovumResult.Success)
                    assertTrue(media.items(null, 0, 10) is NovumResult.Success)
                }
                assertFalse(report.isCompleted)
                assertFalse("A queued native report owns the read barrier before IO starts", read.isCompleted)
                assertFalse(watch.isCompleted)
                assertFalse("Home's native watch-state read shares the same report barrier", home.isCompleted)
                assertFalse(fixture.requests.any { it.url.encodedPath.endsWith("/movies/movie-raw") })
                assertFalse(fixture.requests.any { it.url.encodedPath.endsWith("/me/playback-states") })
            } finally {
                io.release()
            }
            report.await()
            val detail = (read.await() as NovumResult.Success).value
            assertTrue(home.await() is NovumResult.Success)
            val refreshed = (watch.await() as NovumResult.Success).value
            assertEquals(detail.played, refreshed.played)
            assertEquals(detail.resumePositionMs, refreshed.resumePositionMs)
            assertEquals(finished, detail.played)
            assertEquals(if (finished) 0L else 7_000L, detail.resumePositionMs)
            val paths = fixture.requests.map { it.url.encodedPath }
            val endpoint = if (finished) "/playback/finished" else "/playback/stopped"
            assertTrue(paths.indexOfFirst { it.endsWith(endpoint) } < paths.indexOfFirst { it.endsWith("/movies/movie-raw") })
            assertTrue(paths.indexOfFirst { it.endsWith(endpoint) } < paths.indexOfFirst { it.endsWith("/me/playback-states") })
        }
    }

    @Test fun failedOrCancelledNativeReportsReleaseReaders() = runBlocking {
        for (cancelled in listOf(false, true)) {
            val fixture = watchStateFixture(requestStatus = { if (it.url.encodedPath.endsWith("/playback/stopped")) 503 else 200 }) {
                """{"id":"movie-raw","title":"Movie","user_state":{"position_ms":1000}}"""
            }
            val io = PausingDispatcher()
            val playback = fixture.playback(io = io)
            val item = UhdMediaId.encode("movie", "movie-raw")
            val plan = (playback.plan(item) as NovumResult.Success).value
            io.paused = true
            val report = async(start = CoroutineStart.UNDISPATCHED) {
                playback.reportStopped(item, 7_000L, plan.method, plan.playSessionId)
            }
            val read = async(start = CoroutineStart.UNDISPATCHED) { fixture.media().detail(item) }
            try {
                assertFalse(read.isCompleted)
                if (cancelled) report.cancel()
            } finally {
                io.release()
            }
            if (cancelled) report.cancelAndJoin() else report.await()
            assertTrue(read.await() is NovumResult.Success)
            assertEquals(if (cancelled) 0 else 1, fixture.requests.count { it.url.encodedPath.endsWith("/playback/stopped") })
        }
    }

    @Test fun nativeReadForANewAccountDoesNotWaitForThePreviousAccountsQueuedReport() = runBlocking {
        val fixture = watchStateFixture { """{"id":"movie-raw","title":"Movie"}""" }
        val io = PausingDispatcher()
        val playback = fixture.playback(io = io)
        val item = UhdMediaId.encode("movie", "movie-raw")
        val plan = (playback.plan(item) as NovumResult.Success).value
        val oldReporter = playback.sessionReporter()
        io.paused = true
        val report = async(start = CoroutineStart.UNDISPATCHED) {
            oldReporter.reportStopped(item, 7_000L, plan.method, plan.playSessionId)
        }
        fixture.sessions.update(Session("https://other.example", "other-credential", "", "", "", "device", ServiceKind.UhdNow))

        try {
            assertTrue(withTimeout(5_000L) { fixture.media().detail(item) } is NovumResult.Success)
            assertFalse(report.isCompleted)
        } finally {
            io.release()
        }
        report.await()
        assertFalse(fixture.requests.any { it.url.encodedPath.endsWith("/playback/stopped") })
    }

    @Test fun dolbyStrategyRecognizesVideoRangeAndEncodingWithoutMatchingDvdOrAudio() = runBlocking {
        val item = UhdMediaId.encode("episode", "episode-raw")
        suspend fun selected(range: String, encoding: String = "hevc", strategy: String = "dolby", requested: String? = null): String? {
            val fixture = Fixture { request -> when {
                request.url.encodedPath.endsWith("/domains") -> """[{"id":"line","domain":"https://access.example","name":"Line","sort_order":0}]"""
                request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
                request.url.encodedPath.endsWith("/assets") -> """{"videos":[
                    {"asset_id":"default","episode_id":"episode-raw","video_range":"SDR","name":"DV.mkv","play_url":"/play/default"},
                    {"asset_id":"hdr","episode_id":"episode-raw","video_range":"HDR10","play_url":"/play/hdr"},
                    {"asset_id":"candidate","episode_id":"episode-raw","video_range":"$range","encoding":"$encoding","play_url":"/play/other"}
                ],"subtitles":[]}"""
                else -> error("Unexpected playback endpoint")
            } }
            val repository = fixture.playback(AppSettings(versionStrategy = strategy))
            val plan = (repository.plan(item, mediaSourceId = requested) as NovumResult.Success).value
            val versions = (fixture.media().episodeVersions(item) as NovumResult.Success).value
            assertEquals(plan.mediaSourceId, versions.preferredVersion(strategy, requested)?.sourceId)
            return plan.mediaSourceId
        }
        for (range in listOf("DOVI", "DoViWithHDR10", "Dolby Vision", "dolby_vision", "DV", "DV_HDR10")) {
            assertEquals(range, "candidate", selected(range))
        }
        assertEquals("candidate", selected("HDR10", encoding = "dvh1.08.06"))
        assertEquals("default", selected("DVD"))
        assertEquals("default", selected("Dolby Atmos"))
        assertEquals("hdr", selected("DOVI", requested = "hdr"))
        assertEquals("hdr", selected("DOVI", strategy = "hdr"))
    }

    @Test fun uhdVersionPreviewKeepsRawRatePrecisionAndServerOrderWhenRatesAreMissing() {
        fun version(id: String, bps: Long, bytes: Long) = Json.parseToJsonElement(
            """{"asset_id":"$id","video_bit_rate":$bps,"file_size":$bytes,"duration":120}""",
        ).jsonObject.version()
        val slow = version("slow", 12_000_001L, 500_000_000L)
        val fast = version("fast", 12_000_002L, 200_000_000L)
        assertEquals(slow.bitrate, fast.bitrate)
        assertEquals(fast, listOf(slow, fast).preferredVersion("bitrate", "gone"))
        val noRates = listOf(version("a", 0, 100), version("b", 0, 1000))
        assertEquals("a", noRates.preferredVersion("bitrate", null)?.sourceId)
    }

    @Test fun requestedEpisodeVersionsUseOnlyAssetsAndMatchThePlayersSidecars() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/episodes/episode-raw/assets") -> """{"videos":[
                {"asset_id":"other","episode_id":"other-episode"},
                {"asset_id":"sd","episode_id":"episode-raw","play_url":"/play/sd",
                    "audio_tracks":[{"index":1,"language":"chi","channels":2}]},
                {"asset_id":"4k","episode_id":"episode-raw","play_url":"/play/4k",
                    "audio_tracks":[{"index":1,"title":"Original","language":"eng","channels":6,"codec_name":"eac3","is_default":true}],
                    "subtitle_tracks":[{"index":2,"title":"简体","language":"zh"}]}
            ],"subtitles":[
                {"asset_id":"a","format":"ASS","languages":["chi"],"display_name":"双语","name":"other.ass","play_url":"/sidecar/a"},
                {"asset_id":"b","format":"srt","languages":["en"],"name":"/files/English.srt","play_url":"/sidecar/b"},
                {"asset_id":"c","format":"vtt","languages":["fr"],"play_url":"/sidecar/c"},
                {"asset_id":"d","format":"xml","episode_id":"episode-raw","name":"XML","play_url":"/sidecar/d"},
                {"asset_id":"unusable","format":"zip","play_url":"/sidecar/unusable"},
                {"asset_id":"missing-url","format":"srt"},
                {"asset_id":"unrelated","episode_id":"other-episode","format":"ass","play_url":"/sidecar/other"}
            ]}"""
            request.url.encodedPath.endsWith("/domains") -> """[{"id":"line","domain":"https://access.example","name":"Line","sort_order":0}]"""
            request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
            else -> error("Unexpected episode metadata request")
        } }
        val item = UhdMediaId.encode("episode", "episode-raw")
        val versions = (fixture.provider().episodeVersions(item) as NovumResult.Success).value
        assertEquals("/api/v1/stream/episodes/episode-raw/assets", fixture.requests.single().url.encodedPath)
        assertEquals(listOf("sd", "4k"), versions.map { it.sourceId })
        val (sd, uhd) = versions
        assertEquals("", sd.audioTracks.single().rawLabel)
        assertEquals(2, sd.audioTracks.single().channels)
        assertEquals("Original", uhd.audioTracks.single().rawLabel)
        assertEquals("eng", uhd.audioTracks.single().language)
        assertEquals(6, uhd.audioTracks.single().channels)
        assertTrue(uhd.audioTracks.single().default)
        assertEquals(listOf("双语", "English.srt", "fr", "XML"), sd.subtitleTracks.map { it.label })
        assertEquals("简体", uhd.subtitleTracks.first().rawLabel)
        assertEquals(sd.subtitleTracks, uhd.subtitleTracks.drop(1))
        assertFalse(versions.toString().contains("/sidecar/"))
        assertFalse(versions.toString().contains("/files/"))
        val plan = (fixture.playback().plan(item, mediaSourceId = "4k") as NovumResult.Success).value
        assertEquals(listOf("text/x-ssa", "application/x-subrip", "text/vtt", "application/ttml+xml"), plan.subtitles.map { it.mimeType })
        assertEquals(plan.subtitles.map { it.label.orEmpty() }, sd.subtitleTracks.map { it.rawLabel })
        assertEquals(plan.subtitles.map { it.language }, sd.subtitleTracks.map { it.language })
    }

    @Test fun episodeVersionLookupsNeverUseAnUnrelatedProvider() = runBlocking {
        val fixture = Fixture { error("No remote lookup expected") }
        val provider = fixture.provider()
        assertTrue(provider.episodeVersions("emby-id") is NovumResult.Failure)
        fixture.sessions.update(Session("https://emby.example", "token", "user", "", "", "device"))
        assertTrue(provider.episodeVersions(UhdMediaId.encode("episode", "episode-raw")) is NovumResult.Failure)
        assertTrue((provider.episodeVersions("emby-id") as NovumResult.Success).value.isEmpty())
        assertTrue(fixture.requests.isEmpty())
    }

    @Test fun episodePlaybackRejectsAssetsWithoutTheExactEpisodeId() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/episodes/episode-raw") ->
                """{"series":${media("series-raw")},"episode":{"title":"Episode","episode_number":2}}"""
            request.url.encodedPath.endsWith("/credits") -> """{"items":[]}"""
            request.url.encodedPath.endsWith("/domains") -> """[{"id":"line","domain":"https://access.example","name":"Line","sort_order":0}]"""
            request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
            request.url.encodedPath.endsWith("/episodes/episode-raw/assets") -> """{"videos":[
                {"asset_id":"series-asset","media_id":"series-raw","name":"series.mkv","play_url":"/play/video/series","duration":1000},
                {"asset_id":"unknown-asset","media_id":"series-raw","episode_id":null,"name":"unknown.mkv","play_url":"/play/video/unknown","duration":1000},
                {"asset_id":"other-episode-asset","media_id":"series-raw","episode_id":"another-episode","name":"other.mkv","play_url":"/play/video/other","duration":1000},
                {"asset_id":"matching-episode-asset","media_id":"series-raw","episode_id":"episode-raw","name":"episode.mkv","play_url":"/play/video/episode","duration":1000,"bit_rate":0,"video_bit_rate":17300000}
            ],"subtitles":[]}"""
            else -> error("Unexpected episode playback endpoint")
        } }
        val item = UhdMediaId.encode("episode", "episode-raw")
        val result = fixture.playback().plan(item) as NovumResult.Success
        assertEquals("matching-episode-asset", result.value.mediaSourceId)
        assertEquals("https://delivery.example/play/video/episode", result.value.url)
        assertEquals(17_300_000L, result.value.videoSpec?.bitrate)
        val detail = (fixture.media().detail(item) as NovumResult.Success).value
        assertEquals(result.value.mediaSourceId, detail.versions.single().sourceId)
        assertEquals("17.3 Mbps", detail.versions.single().bitrate)
    }

    @Test fun eachPlanResolvesAgainAndAnOldReporterCannotWriteAfterAccountChange() = runBlocking {
        val fixture = playbackFixture()
        val repository = fixture.playback()
        val item = UhdMediaId.encode("movie", "movie-raw")
        val reporter = repository.sessionReporter()
        val first = (repository.plan(item) as NovumResult.Success).value
        repository.plan(item)
        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/resolve") })
        fixture.sessions.update(Session("https://other.example", "other-credential", "", "", "", "device", ServiceKind.UhdNow))
        reporter.reportProgress(item, 9000, first.method, first.playSessionId)
        assertEquals(0, fixture.requests.count { it.url.encodedPath.endsWith("/progress") })
    }

    @Test fun nativeProviderUsesResolvedAssetsWithoutEmbyTranscodeOptions() = runBlocking {
        val fixture = playbackFixture()
        val result = fixture.playback().plan(UhdMediaId.encode("movie", "movie-raw"))
        val plan = (result as NovumResult.Success).value
        assertEquals("https://delivery.example/play/video/one", plan.url)
        assertEquals("asset-one", plan.mediaSourceId)
        assertTrue(fixture.requests.any { it.url.encodedPath.endsWith("/assets") })
        assertTrue(fixture.requests.none { it.url.encodedPath.contains("/Videos/") })
    }

    @Test fun automaticPlaybackUsesTheFasterAdvertisedAccessLineAndReusesItsMeasurement() = runBlocking {
        val fixture = multiLinePlaybackFixture()
        val repository = fixture.playback()
        val item = UhdMediaId.encode("movie", "movie-raw")

        repeat(2) {
            val plan = (repository.plan(item) as NovumResult.Success).value
            assertEquals("https://fast.example", plan.lineBaseUrl)
            assertEquals("Fast", plan.lineLabel)
        }
        assertEquals("https://fast.example", fixture.sessions.uhdAccessServer())
        val domains = fixture.requests.filter { it.url.encodedPath.endsWith("/domains") }
        assertEquals(2, domains.count { it.url.host == "access.example" })
        assertEquals(1, domains.count { it.url.host == "fast.example" })
        assertEquals(2, fixture.requests.count {
            it.url.host == "fast.example" && it.url.encodedPath.endsWith("/fast/resolve")
        })
    }

    @Test fun manualPinSelectsTheNamedAccessLineWithoutProbingAlternatives() = runBlocking {
        val fixture = multiLinePlaybackFixture()
        val preferences = AppSettings(
            pinnedLineUrl = "https://ACCESS.example:443/",
            pinnedLineAccountKey = checkNotNull(fixture.sessions.playbackPrefsNamespace()),
        )
        val repository = fixture.playback(preferences)
        val item = UhdMediaId.encode("movie", "movie-raw")
        val plan = (repository.plan(item) as NovumResult.Success).value

        assertEquals("https://access.example", plan.lineBaseUrl)
        val retry = repository.plan(item, excludeLine = plan.lineBaseUrl) as NovumResult.Success
        assertEquals(plan.lineBaseUrl, retry.value.lineBaseUrl)
        assertTrue(fixture.requests.none { it.url.host == "fast.example" })
    }

    @Test fun retryWithOnlyOneAccessLineRefreshesTheSameAssetAtTheRequestedPosition() = runBlocking {
        val repository = playbackFixture().playback()
        val retry = repository.plan(UhdMediaId.encode("movie", "movie-raw"), startPositionMs = 35_000L,
            excludeLine = "https://access.example", mediaSourceId = "asset-two") as NovumResult.Success
        assertEquals("https://access.example", retry.value.lineBaseUrl)
        assertEquals("asset-two", retry.value.mediaSourceId)
        assertEquals(35_000L, retry.value.startPositionMs)
    }

    @Test fun retryExcludesTheFailedAccessLine() = runBlocking {
        val fixture = multiLinePlaybackFixture()
        val repository = fixture.playback()
        val item = UhdMediaId.encode("movie", "movie-raw")
        assertEquals("https://fast.example", (repository.plan(item) as NovumResult.Success).value.lineBaseUrl)

        val retry = repository.plan(item, excludeLine = "https://FAST.example:443/") as NovumResult.Success

        assertEquals("https://access.example", retry.value.lineBaseUrl)
        assertEquals("https://access.example", fixture.sessions.uhdAccessServer())
        assertEquals(listOf("fast.example", "access.example"), fixture.requests.filter {
            it.url.encodedPath.endsWith("/resolve")
        }.map { it.url.host })
    }

    @Test fun malformedPlaybackPlanLeavesTheCurrentAccessLineInPlace() = runBlocking {
        val fixture = multiLinePlaybackFixture(malformedTracks = true)
        val choice = fixture.playback().plan(UhdMediaId.encode("movie", "movie-raw"))

        assertTrue(choice is NovumResult.Failure)
        assertEquals("https://access.example", fixture.sessions.uhdAccessServer())
        assertTrue(fixture.requests.any { it.url.host == "fast.example" && it.url.encodedPath.endsWith("/assets") })
    }

    @Test fun automaticPlaybackRetainsServerOrderWhenNoAdvertisedOriginCanBeMeasured() = runBlocking {
        val fixture = Fixture(requestStatus = { request ->
            if (request.url.encodedPath.endsWith("/domains") && request.url.host != "access.example") 503 else 200
        }) { request ->
            when {
                request.url.encodedPath.endsWith("/domains") ->
                    """[{"id":"second","domain":"https://second.example","name":"Alpha","sort_order":2},
                        {"id":"first","domain":"https://first.example","name":"Zulu","sort_order":1}]"""
                request.url.encodedPath.endsWith("/first/resolve") -> """{"domain":"https://delivery.example"}"""
                request.url.encodedPath.endsWith("/assets") -> """{"videos":[${asset("asset-one", "one")}],"subtitles":[]}"""
                else -> error("Unexpected native playback endpoint")
            }
        }

        val plan = (fixture.playback().plan(UhdMediaId.encode("movie", "movie-raw")) as NovumResult.Success).value

        assertEquals("https://first.example", plan.lineBaseUrl)
    }

    @Test fun forbiddenRemainsForbiddenInsteadOfInvalidatingThePlayingAccount() = runBlocking {
        val fixture = Fixture(status = 403) { "{}" }
        val result = fixture.media().libraries() as NovumResult.Failure
        assertEquals(403, (result.error as NovumError.Server).code)
        assertEquals("fixture-credential", fixture.sessions.capture().token)
    }

    private class Fixture(
        status: Int = 200,
        requestStatus: (Request) -> Int = { status },
        exchange: (Request) -> String,
    ) {
        val sessions = SessionHolder().apply { update(Session("https://access.example", "fixture-credential", "", "", "", "device", ServiceKind.UhdNow)) }
        val requests = CopyOnWriteArrayList<Request>()
        private val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests += request
            val status = requestStatus(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body("{\"ok\":${status == 200},\"data\":${exchange(request)}}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = UhdNowClient(Json, sessions, transport)
        val libraryModes = UhdLibraryModeStore(client, sessions)
        val playbackSync = PlaybackProgressSync(sessions)
        private val dispatchers = object : DispatcherProvider { override val io = Dispatchers.Unconfined; override val main = Dispatchers.Unconfined; override val default = Dispatchers.Unconfined }
        private fun dispatchers(io: CoroutineDispatcher) = object : DispatcherProvider {
            override val io = io
            override val main = Dispatchers.Unconfined
            override val default = Dispatchers.Unconfined
        }
        fun media(io: CoroutineDispatcher = Dispatchers.Unconfined) =
            UhdMediaRepository(client, sessions, libraryModes, dispatchers(io), FakeMediaStrings, FakeSettingsRepository(), playbackSync)
        fun features() = UhdFeaturesRepository(client, sessions, libraryModes, dispatchers)
        private val lineProbe = LineProbe(object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("Native lines must not query Emby")
        }, sessions, NoopNovumLogger, client)
        fun lines() = lineProbe
        fun provider() = ProviderMediaRepository(DefaultMediaRepository(object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("No Emby endpoint may run")
        }, sessions, dispatchers, FakeMediaStrings, NoopNovumLogger), media(), sessions)
        fun playback(preferences: AppSettings = AppSettings(), io: CoroutineDispatcher = Dispatchers.Unconfined) =
            UhdPlaybackRepository(client, sessions, FakeSettingsRepository(preferences), dispatchers(io), lineProbe, playbackSync)
    }

    private fun fixtureLibrary(mode: String) =
        """{"collections":[{"id":"collection-raw","name":"Library"}],"preferences":{"mode":"$mode","${mode}_collection_ids":null}}"""

    private fun playbackFixture() = Fixture { request -> when {
        request.url.encodedPath.endsWith("/domains") -> """[{"id":"line","domain":"https://access.example","name":"Line","sort_order":0}]"""
        request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
        request.url.encodedPath.endsWith("/assets") -> """{"videos":[${asset("asset-one", "one")},${asset("asset-two", "two")}],"subtitles":[{"asset_id":"sub","format":"srt","play_url":"/play/subtitle/sub","languages":["chi"]}]}"""
        else -> "{}"
    } }

    private fun watchStateFixture(requestStatus: (Request) -> Int = { 200 }, state: (Request) -> String) =
        Fixture(requestStatus = requestStatus) { request -> when {
            request.url.encodedPath.endsWith("/domains") -> """[{"id":"line","domain":"https://access.example","name":"Line","sort_order":0}]"""
            request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
            request.url.encodedPath.endsWith("/assets") -> """{"videos":[${asset("asset-one", "one")}],"subtitles":[]}"""
            request.url.encodedPath.endsWith("/credits") -> """{"items":[]}"""
            request.url.encodedPath.endsWith("/me/library") -> fixtureLibrary("normal")
            request.url.encodedPath.endsWith("/library/collections") -> """{"items":[]}"""
            request.url.encodedPath.endsWith("/me/playback-states") -> """{"resume":[],"next_up":[]}"""
            else -> state(request)
        } }

    private class PausingDispatcher : CoroutineDispatcher() {
        @Volatile var paused = false
        private val queued = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = paused
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (paused) queued.add(block) else block.run()
        }
        fun release() {
            paused = false
            while (true) (queued.poll() ?: return).run()
        }
    }

    private fun multiLinePlaybackFixture(malformedTracks: Boolean = false) = Fixture { request ->
        when {
            request.url.encodedPath.endsWith("/domains") -> {
                if (request.url.host == "access.example") Thread.sleep(160)
                """[{"id":"original","domain":"https://access.example","name":"Original","sort_order":0},
                    {"id":"fast","domain":"https://fast.example","name":"Fast","sort_order":1}]"""
            }
            request.url.encodedPath.endsWith("/resolve") -> """{"domain":"https://delivery.example"}"""
            request.url.encodedPath.endsWith("/assets") -> {
                val video = asset("asset-one", "one").let {
                    if (malformedTracks) it.replace("\"audio_tracks\":[]", "\"audio_tracks\":[{}]") else it
                }
                """{"videos":[$video],"subtitles":[]}"""
            }
            else -> error("Unexpected native playback endpoint")
        }
    }

    companion object {
        private fun media(id: String) = """{"id":"$id","type":"tv","title":"Title","release_year":2026,"rating":85,"genres":[],"user_state":{}}"""
        private fun asset(id: String, path: String) = """{"asset_id":"$id","media_id":"movie-raw","name":"$id.mkv","play_url":"/play/video/$path","duration":120,"audio_tracks":[],"subtitle_tracks":[]}"""
    }
}
