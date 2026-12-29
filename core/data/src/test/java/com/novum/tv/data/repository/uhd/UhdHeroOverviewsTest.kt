package com.novum.tv.data.repository.uhd

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.repository.UhdLibraryModeStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.FakeSettingsRepository
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UhdHeroOverviewsTest {
    @Test
    fun coldHomeStartsPlaybackStatesWhileLibraryModeIsStillLoading() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val fixture = Fixture { request ->
            val path = request.url.encodedPath
            if (path.endsWith("/me/library") || path.endsWith("/me/playback-states")) {
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            if (path.endsWith("/library/collections")) """{"items":[]}""" else homeResponse(request)
        }
        val pending = async(Dispatchers.Default) { fixture.repository().feed() }
        try {
            assertTrue("Playback must not queue behind library mode", started.await(5, TimeUnit.SECONDS))
            assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/library/collections") })
        } finally { release.countDown() }
        assertTrue(pending.await() is NovumResult.Success)
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/me/playback-states") })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/library/collections") })
    }

    @Test
    fun selectedCollectionPublishesReadyHeroWhileAnotherCollectionIsStillLoading() = runBlocking {
        val sourceRelease = CountDownLatch(1)
        val otherRelease = CountDownLatch(1)
        val early = CompletableDeferred<HomeFeed>()
        val ready = CompletableDeferred<HomeFeed>()
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"collection","name":"Selected"},{"id":"slow","name":"Slow"}]}"""
            request.url.encodedPath.endsWith("/collection/items") -> {
                check(sourceRelease.await(10, TimeUnit.SECONDS))
                homeResponse(request)
            }
            request.url.encodedPath.endsWith("/slow/items") -> {
                check(otherRelease.await(10, TimeUnit.SECONDS))
                """{"items":[]}"""
            }
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"watching","item_type":"movie","title":"Watching"}],"next_up":[]}"""
            request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        val pending = async(Dispatchers.Default) { fixture.repository().feedWithPreview {
            if (it.heroPending) early.complete(it) else ready.complete(it)
        } }
        try {
            assertTrue(withTimeout(3_000) { early.await() }.hero.isEmpty())
            sourceRelease.countDown()
            val preview = withTimeout(3_000) { ready.await() }
            assertFalse(pending.isCompleted)
            assertTrue(preview.hero.isNotEmpty())
            assertFalse(preview.heroPending)
            assertEquals(early.await().resume, preview.resume)
        } finally {
            sourceRelease.countDown()
            otherRelease.countDown()
        }
        assertTrue(pending.await() is NovumResult.Success)
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/collection/items") })
    }

    @Test
    fun homeLoadsPlaybackAndFourLibrariesConcurrentlyAndPreservesCollectionOrder() = runBlocking {
        val firstLibraries = CountDownLatch(4)
        val playbackStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[${(1..7).joinToString(",") { """{"id":"library-$it","name":"Library $it"}""" }}]}"""
            request.url.encodedPath.endsWith("/items") -> {
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                firstLibraries.countDown()
                try {
                    check(release.await(5, TimeUnit.SECONDS)) { "Library wave was not released" }
                    val id = request.url.pathSegments[5]
                    """{"items":[{"id":"$id","type":"movie","title":"$id"}]}"""
                } finally { active.decrementAndGet() }
            }
            request.url.encodedPath.endsWith("/me/playback-states") -> {
                playbackStarted.countDown()
                """{"resume":[{"item_id":"watching","item_type":"movie","title":"Watching","position_ms":10000}],"next_up":[]}"""
            }
            else -> homeResponse(request)
        } }
        val pending = async(Dispatchers.Default) { fixture.repository().feed() }
        try {
            assertTrue("Continue watching must start without waiting for library responses", playbackStarted.await(5, TimeUnit.SECONDS))
            assertTrue("Four libraries must start before the first response is released", firstLibraries.await(5, TimeUnit.SECONDS))
        } finally { release.countDown() }
        val feed = (pending.await() as NovumResult.Success).value
        assertEquals(4, peak.get())
        assertEquals((1..7).map { "library-$it" }, feed.latest.map { UhdMediaId.decode(it.libraryId)!!.rawId })
        assertEquals("Watching", feed.resume!!.items.single().title)
    }

    @Test
    fun slowSelectedCollectionDoesNotHoldBackTheMergedResumeRow() = runBlocking {
        val release = CountDownLatch(1)
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/collection/items") -> {
                check(release.await(10, TimeUnit.SECONDS))
                homeResponse(request)
            }
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"ep","item_type":"episode","media_id":"show","title":"Watching"}],
                    "next_up":[{"item_id":"next","item_type":"episode","media_id":"show","title":"Duplicate"}]}"""
            request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        val first = CompletableDeferred<HomeFeed>()
        val previews = CopyOnWriteArrayList<HomeFeed>()
        val pending = async(Dispatchers.Default) {
            fixture.repository().feedWithPreview { previews += it; first.complete(it) }
        }
        val preview = try { withTimeout(3_000) { first.await() } } finally { release.countDown() }
        assertTrue(preview.hero.isEmpty())
        assertTrue(preview.heroPending)
        assertEquals("Watching", preview.resume!!.items.single().title)
        val full = (pending.await() as NovumResult.Success).value
        assertEquals(preview.resume, full.resume)
        assertEquals(2, full.hero.size)
        assertEquals(listOf(true, false), previews.map { it.heroPending })
        assertEquals(full.hero.map { it.id }, previews.last().hero.map { it.id })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/collection/items") })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/me/playback-states") })
    }

    @Test
    fun selectedSourceAndResumeAreUsableBeforeSlowRowsAndSynopsisWithoutRefetching() = runBlocking {
        val release = CountDownLatch(1)
        val source = UhdMediaId.encode("collection", "library-5")
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[${(1..5).joinToString(",") { """{"id":"library-$it","name":"Library $it"}""" }}]}"""
            request.url.encodedPath.endsWith("/library-5/items") ->
                """{"items":[{"id":"movie","type":"movie","title":"Movie","fanart_url":"/movie.jpg"}]}"""
            request.url.encodedPath.endsWith("/items") -> {
                check(release.await(10, TimeUnit.SECONDS))
                val id = request.url.pathSegments[5]
                """{"items":[{"id":"$id","type":"tv","title":"$id","logo_url":"/$id.png"}]}"""
            }
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"e1","item_type":"episode","media_id":"library-1","title":"E1"}],
                    "next_up":[{"item_id":"e2","item_type":"episode","media_id":"library-1","title":"E2"}]}"""
            request.url.encodedPath.endsWith("/movies/movie") -> {
                check(release.await(10, TimeUnit.SECONDS))
                """{"description":"Synopsis"}"""
            }
            else -> homeResponse(request)
        } }
        fixture.settings.update { it.copy(homeHeroSourceId = source,
            homeHeroSourceAccountKey = fixture.sessions.playbackPrefsNamespace().orEmpty()) }
        val first = CompletableDeferred<HomeFeed>()
        val pending = async(Dispatchers.Default) {
            fixture.repository().feedWithPreview { assertTrue("Only one preview", first.complete(it)) }
        }
        val preview = try {
            withTimeout(5_000) { first.await() }.also { assertFalse(pending.isCompleted) }
        } finally { release.countDown() }
        assertEquals(source, preview.latest.single().libraryId)
        assertEquals("Movie", preview.hero.single().title)
        assertNull(preview.hero.single().overview)
        assertEquals("E1", preview.resume!!.items.single().title)
        val full = (pending.await() as NovumResult.Success).value
        assertEquals(listOf(5, 1, 2, 3, 4).map { "Library $it" }, full.latest.map { it.libraryName })
        assertEquals("Synopsis", full.hero.single().overview)
        assertEquals("https://access.example/library-1.png", full.resume!!.items.single().logoUrl)
        assertEquals(5, fixture.requests.count { it.url.encodedPath.endsWith("/items") })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/me/playback-states") })
    }

    @Test
    fun repeatedCollectionsAndCardsKeepUniqueKeysAndResumeTakesPriorityOverNextUp() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"same","name":"Library"},{"id":"same","name":"Copy"}]}"""
            request.url.encodedPath.endsWith("/same/items") ->
                """{"items":[{"id":"a","type":"movie","title":"Movie"},{"id":"a","type":"movie","title":"Copy"},
                    {"id":"a","type":"tv","title":"Series"}]}"""
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"e1","item_type":"episode","media_id":"show","title":"Unfinished"}],
                    "next_up":[{"item_id":"e2","item_type":"episode","media_id":"show","title":"Next"}]}"""
            else -> homeResponse(request)
        } }
        val feed = (fixture.repository().feed() as NovumResult.Success).value
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/same/items") })
        assertEquals("Library", feed.libraries.single().name)
        assertEquals(listOf("Movie", "Series"), feed.latest.single().items.map { it.title })
        assertEquals("Unfinished", feed.resume!!.items.single().title)
    }

    @Test
    fun resumeUsesPlaybackLogoOrTheMatchingSeriesArtworkWithoutExtraRequests() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/collection/items") ->
                """{"items":[{"id":"show","type":"tv","title":"Show","logo_url":"/show.png"}]}"""
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"ep","item_type":"episode","media_id":"show","title":"Episode","position_ms":30000,"duration":120},
                    {"item_id":"movie","item_type":"movie","title":"Movie","logo_url":"/film.png"}],"next_up":[]}"""
            else -> homeResponse(request)
        } }
        val feed = (fixture.repository().feed() as NovumResult.Success).value
        val entries = feed.resume!!.items
        assertTrue(entries.first().logoUrl!!.endsWith("/show.png"))
        assertEquals(.25f, entries.first().progress!!, .001f)
        assertTrue(entries.last().logoUrl!!.endsWith("/film.png"))
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/tv/show") })
    }

    @Test
    fun resumeKeepsALogoFromADuplicateNextUpEpisodeOrAlreadyFetchedHero() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"e1","item_type":"episode","media_id":"show","title":"E1"},
                    {"item_id":"movie","item_type":"movie","title":"Film"}],
                    "next_up":[{"item_id":"e2","item_type":"episode","media_id":"show","title":"E2","series_logo_url":"/show.png"}]}"""
            request.url.encodedPath.endsWith("/movies/movie") -> """{"logo_url":"/movie.png"}"""
            request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        val repository = fixture.repository()
        val feed = (repository.feed() as NovumResult.Success).value
        val entries = feed.resume!!.items
        assertEquals(listOf("E1", "Film"), entries.map { it.title })
        assertEquals(listOf("https://access.example/show.png", "https://access.example/movie.png"), entries.map { it.logoUrl })
        assertEquals(entries.last().logoUrl, feed.hero.first().logoUrl)
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/tv/show") })
    }

    @Test
    fun visibleResumeCardsShareMovieAndSeriesLookupsIncludingMissingImagesAndResetOnLineChange() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"e1","item_type":"episode","media_id":"show","title":"E1"},
                    {"item_id":"other","item_type":"movie","title":"Film"}],"next_up":[]}"""
            request.url.encodedPath.endsWith("/library/collections") -> """{"items":[]}"""
            request.url.encodedPath.endsWith("/tv/show") -> """{"logo_url":"/show.png"}"""
            request.url.encodedPath.endsWith("/movies/other") -> "{}"
            else -> homeResponse(request)
        } }
        val repository = fixture.repository()
        val entries = (repository.feed() as NovumResult.Success).value.resume!!.items
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/tv/show") })
        val results = List(5) { async { repository.resumeLogo(entries.first()) } }.map { it.await() }
        assertTrue(results.all { it == "https://access.example/show.png" })
        repeat(2) { assertNull(repository.resumeLogo(entries.last())) }
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/tv/show") })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/movies/other") })
        fixture.sessions.setUhdAccessLine(fixture.sessions.capture(), "https://next.example")
        assertEquals("https://next.example/show.png", repository.resumeLogo(entries.first()))
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/assets") || it.url.encodedPath.endsWith("/credits") })
    }

    @Test
    fun unavailableLibraryDoesNotHideOtherRowsOrContinueWatching() = runBlocking {
        val fixture = Fixture(status = { request -> if (request.url.encodedPath.endsWith("/broken/items")) 503 else 200 }) { request ->
            when {
                request.url.encodedPath.endsWith("/library/collections") ->
                    """{"items":[{"id":"broken","name":"Unavailable"},{"id":"collection","name":"Library"}]}"""
                request.url.encodedPath.endsWith("/broken/items") -> "{}"
                request.url.encodedPath.endsWith("/me/playback-states") ->
                    """{"resume":[{"item_id":"watching","item_type":"movie","title":"Watching","position_ms":10000}],"next_up":[]}"""
                request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
                else -> homeResponse(request)
            }
        }
        val feed = (fixture.repository().feed() as NovumResult.Success).value
        assertEquals(listOf("collection"), feed.latest.map { UhdMediaId.decode(it.libraryId)!!.rawId })
        assertEquals("Watching", feed.resume!!.items.single().title)
    }

    @Test
    fun malformedPlaybackRecordsKeepValidSiblingsAndLibrariesInPreviewAndFullFeed() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_type":"movie","title":"Broken"},
                    {"item_id":"movie","item_type":"movie","title":"Watching"}],
                    "next_up":[{"item_type":"episode","media_id":"show","title":"Broken"},
                    {"item_id":"e2","item_type":"episode","media_id":"show","title":"Next"}]}"""
            request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        val previews = mutableListOf<HomeFeed>()
        val result = fixture.repository().feedWithPreview { previews += it }
        for (feed in listOf(previews.single(), (result as NovumResult.Success).value)) {
            assertEquals(listOf("Watching" to false, "Next" to true), feed.resume!!.items.map { it.title to it.isNextUp })
            assertEquals("全库追新", feed.libraries.single().name)
            assertEquals(feed.libraries.single().id, feed.latest.single().libraryId)
        }
    }

    @Test
    fun optionalHomeBlocksNeverSwallowAnExpiredSession() = runBlocking {
        for (endpoint in listOf("/collection/items", "/me/playback-states")) {
            val fixture = Fixture(status = { request -> if (request.url.encodedPath.endsWith(endpoint)) 401 else 200 }) { request ->
                homeResponse(request)
            }
            val failure = fixture.repository().feedWithPreview { throw AssertionError("Expired session") } as NovumResult.Failure
            assertTrue(failure.error is NovumError.Unauthorized)
        }
    }

    @Test
    fun unavailableContinueWatchingKeepsTheLibraryRowsAvailable() = runBlocking {
        val fixture = Fixture(status = { request -> if (request.url.encodedPath.endsWith("/me/playback-states")) 503 else 200 }) { request ->
            when {
                request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
                else -> homeResponse(request)
            }
        }
        val feed = (fixture.repository().feed() as NovumResult.Success).value
        assertEquals(1, feed.latest.size)
        assertNull(feed.resume)
    }

    @Test
    fun firstVisibleCollectionSuppliesHeroRegardlessOfTheRecentUpdatesName() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"other","name":"电影"},{"id":"collection","name":"★ 全库追新 ★"}]}"""
            request.url.encodedPath.endsWith("/library/collections/other/items") ->
                """{"items":[{"id":"unrelated","type":"movie","title":"Other","fanart_url":"/other.jpg"}]}"""
            request.url.encodedPath.endsWith("/movies/unrelated") -> """{"description":"Other synopsis"}"""
            request.url.encodedPath.endsWith("/me/playback-states") ->
                """{"resume":[{"item_id":"watching","item_type":"movie","title":"Watching","position_ms":10000}],"next_up":[]}"""
            else -> homeResponse(request)
        } }

        val feed = (fixture.repository().feed() as NovumResult.Success).value

        assertEquals(listOf("Other"), feed.hero.map { it.title })
        assertEquals(listOf("电影", "★ 全库追新 ★"), feed.latest.map { it.libraryName })
        assertEquals("Watching", feed.resume!!.items.single().title)
        assertTrue(fixture.requests.any { it.url.encodedPath.endsWith("/movies/unrelated") })
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/movies/movie") || it.url.encodedPath.endsWith("/tv/series") })
    }

    @Test
    fun ordinaryFirstCollectionSuppliesHeroWithoutASpeciallyNamedLibrary() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"collection","name":"电影"}]}"""
            else -> homeResponse(request)
        } }

        val feed = (fixture.repository().feed() as NovumResult.Success).value

        assertEquals(listOf("Movie", "Series"), feed.hero.map { it.title })
        assertEquals("电影", feed.latest.single().libraryName)
    }

    @Test
    fun explicitHeroCollectionUsesItsStableIdAndDoesNotCrossAccounts() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"other","name":"电影"},{"id":"collection","name":"已改名的媒体库"}]}"""
            request.url.encodedPath.endsWith("/library/collections/other/items") ->
                """{"items":[{"id":"unrelated","type":"movie","title":"Other","fanart_url":"/other.jpg"}]}"""
            request.url.encodedPath.endsWith("/movies/unrelated") || request.url.encodedPath.endsWith("/movies/movie") ||
                request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        fixture.settings.update { it.copy(
            homeHeroSourceId = UhdMediaId.encode("collection", "collection"),
            homeHeroSourceAccountKey = fixture.sessions.playbackPrefsNamespace().orEmpty(),
        ) }
        val repository = fixture.repository()

        val selected = (repository.feed() as NovumResult.Success).value
        assertEquals(listOf("Movie", "Series"), selected.hero.map { it.title })
        fixture.sessions.update(Session("https://access.example", "other-credential", "other-user", "", "", "device", ServiceKind.UhdNow))

        val otherAccount = (repository.feed() as NovumResult.Success).value
        assertEquals(listOf("Other"), otherAccount.hero.map { it.title })
    }

    @Test
    fun hiddenExplicitHeroCollectionDoesNotBorrowFromTheFirstVisibleCollection() = runBlocking {
        val fixture = Fixture { request -> homeResponse(request) }
        fixture.settings.update { it.copy(
            homeHeroSourceId = UhdMediaId.encode("collection", "hidden-collection"),
            homeHeroSourceAccountKey = fixture.sessions.playbackPrefsNamespace().orEmpty(),
        ) }

        val result = fixture.repository().feedWithPreview { throw AssertionError("An empty preview has no focus target") }
        val feed = (result as NovumResult.Success).value

        assertTrue(feed.hero.isEmpty())
        assertEquals(2, feed.latest.single().items.size)
        assertTrue(fixture.requests.none { it.url.encodedPath.contains("/movies/") || it.url.encodedPath.contains("/tv/") })
    }

    @Test
    fun homeHeroIncludesWatchedItemsAndKeepsTheFullCollectionRow() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/library/collections/collection/items") ->
                """{"items":[{"id":"movie","type":"movie","title":"Played","fanart_url":"/movie.jpg","user_state":{"played":true}},{"id":"series","type":"tv","title":"Unwatched","fanart_url":"/series.jpg"}]}"""
            request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") -> "{}"
            else -> homeResponse(request)
        } }
        val repository = fixture.repository()

        val feed = (repository.feed() as NovumResult.Success).value
        assertEquals(listOf("Played", "Unwatched"), feed.hero.map { it.title })
        assertEquals(2, feed.latest.single().items.size)
    }

    @Test
    fun feedLoadsMovieAndWholeSeriesDescriptionsOmittedFromMediaSummary() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/movies/movie") -> """{"description":"电影简介"}"""
            request.url.encodedPath.endsWith("/tv/series") -> """{"description":"整部剧集的简介"}"""
            else -> homeResponse(request)
        } }
        val repository = fixture.repository()

        val feed = (repository.feed() as NovumResult.Success).value

        assertEquals(listOf("电影简介", "整部剧集的简介"), feed.hero.map { it.overview })
        assertEquals(listOf("Movie", "Series"), feed.hero.map { it.type })
        assertTrue("列表摘要仍保持轻量，不把详情请求扩展到所有分库行", feed.latest.single().items.all { it.overview == null })
        assertTrue(fixture.requests.none { it.url.encodedPath.endsWith("/assets") || it.url.encodedPath.endsWith("/credits") })
        val again = (repository.feed() as NovumResult.Success).value
        assertEquals(feed.hero, again.hero)
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/movies/movie") })
        assertEquals(1, fixture.requests.count { it.url.encodedPath.endsWith("/tv/series") })
    }

    @Test
    fun episodeHeroUsesSeriesSynopsisAndKeepsItsPlaybackTarget() = runBlocking {
        val fixture = Fixture { request ->
            assertEquals("/api/v1/stream/tv/series", request.url.encodedPath)
            """{"description":"整剧简介，不泄露单集情节"}"""
        }
        val episode = HomeEntry(
            id = UhdMediaId.encode("episode", "episode"),
            title = "剧集名称",
            type = "Episode",
            seriesId = UhdMediaId.encode("tv", "series"),
            overview = "单集剧情",
            backdropUrl = "https://access.example/series.jpg",
        )

        val result = UhdHeroOverviews(fixture.client, fixture.sessions)
            .enrich(listOf(episode), fixture.client.capture(fixture.sessions.capture())).single()

        assertEquals("整剧简介，不泄露单集情节", result.overview)
        assertEquals(episode.id, result.id)
        assertEquals(episode.seriesId, result.seriesId)
        assertEquals(episode.backdropUrl, result.backdropUrl)
    }

    @Test
    fun synopsisFailuresKeepTheOtherHomeContentAvailable() = runBlocking {
        val fixture = Fixture(status = { request -> if (request.url.encodedPath.endsWith("/tv/series")) 503 else 200 }) { request ->
            when {
                request.url.encodedPath.endsWith("/movies/movie") -> """{"description":"电影简介"}"""
                request.url.encodedPath.endsWith("/tv/series") -> "{}"
                else -> homeResponse(request)
            }
        }

        val feed = (fixture.repository().feed() as NovumResult.Success).value

        assertEquals(2, feed.hero.size)
        assertEquals("电影简介", feed.hero[0].overview)
        assertNull(feed.hero[1].overview)
        assertEquals(2, feed.latest.single().items.size)
    }

    @Test
    fun rejectedSessionDuringSynopsisLoadingDoesNotReturnProtectedHomeContent() = runBlocking {
        val fixture = Fixture(status = { request -> if (request.url.encodedPath.endsWith("/tv/series")) 401 else 200 }) { request ->
            when {
                request.url.encodedPath.endsWith("/movies/movie") -> "{}"
                request.url.encodedPath.endsWith("/tv/series") -> "{}"
                else -> homeResponse(request)
            }
        }

        var previews = 0
        val failure = fixture.repository().feedWithPreview { previews++ } as NovumResult.Failure

        assertEquals(1, previews)
        assertTrue(failure.error is NovumError.Unauthorized)
    }

    @Test
    fun cacheNeverReusesAnotherAccountsSynopsisForTheSameMediaId() = runBlocking {
        val fixture = Fixture { request -> when {
            request.url.encodedPath.endsWith("/movies/movie") || request.url.encodedPath.endsWith("/tv/series") ->
                """{"description":"${request.url.host} 简介"}"""
            else -> homeResponse(request)
        } }
        val repository = fixture.repository()
        val first = (repository.feed() as NovumResult.Success).value
        fixture.sessions.update(Session("https://next.example", "next-fixture", "", "", "", "device", ServiceKind.UhdNow))

        val next = (repository.feed() as NovumResult.Success).value

        assertTrue(first.hero.all { it.overview == "access.example 简介" })
        assertTrue(next.hero.all { it.overview == "next.example 简介" })
        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/tv/series") })
    }

    private class Fixture(status: (Request) -> Int = { 200 }, payload: (Request) -> String) {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-credential", "", "", "", "device", ServiceKind.UhdNow))
        }
        val requests = CopyOnWriteArrayList<Request>()
        val settings = FakeSettingsRepository()
        private val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val code = status(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body("{\"ok\":${code == 200},\"data\":${payload(request)}}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = UhdNowClient(Json, sessions, transport)
        fun repository(): UhdMediaRepository {
            val dispatchers = object : DispatcherProvider {
                override val io = Dispatchers.Unconfined
                override val main = Dispatchers.Unconfined
                override val default = Dispatchers.Unconfined
            }
            return UhdMediaRepository(client, sessions, UhdLibraryModeStore(client, sessions), dispatchers, FakeMediaStrings, settings)
        }
    }

    private companion object {
        fun homeResponse(request: Request): String = when {
            request.url.encodedPath.endsWith("/me/library") ->
                """{"collections":[],"preferences":{"mode":"normal","normal_collection_ids":null}}"""
            request.url.encodedPath.endsWith("/library/collections") ->
                """{"items":[{"id":"collection","name":"全库追新"}]}"""
            request.url.encodedPath.endsWith("/library/collections/collection/items") ->
                """{"items":[{"id":"movie","type":"movie","title":"Movie","fanart_url":"/movie.jpg"},{"id":"series","type":"tv","title":"Series","fanart_url":"/series.jpg"}]}"""
            request.url.encodedPath.endsWith("/me/playback-states") -> """{"resume":[],"next_up":[]}"""
            else -> error("Unexpected endpoint ${request.url.encodedPath}")
        }
    }
}
