package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.EmbyImages
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.QueryResultDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.model.HomeFeed
import com.novum.tv.testing.EmbyApiStub
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import retrofit2.HttpException
import retrofit2.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hero defaults to the first supported library; an explicit account choice remains authoritative. */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultMediaRepositoryFeedTest {
    private val dispatcher: CoroutineDispatcher = StandardTestDispatcher()
    private val originalSeedProvider = _heroSeedProvider
    private val dispatchers = object : DispatcherProvider {
        override val default = dispatcher
        override val io = dispatcher
        override val main = dispatcher
    }

    @After
    fun restoreHeroSeedProvider() {
        _heroSeedProvider = originalSeedProvider
    }

    @Test
    fun homeOverlapsDirectoryResumeAndNextUpBeforeBuildingTheFirstRows() = runTest(dispatcher) {
        val starts = mutableListOf<String>()
        val api = FeedApi(beforeHomeRequest = { endpoint ->
            starts += endpoint
            delay(1_000)
        })
        val pending = async { feed(api) }
        testScheduler.runCurrent()
        assertEquals(listOf("nextUp", "resume", "views"), starts.sorted())
        assertTrue(api.latestCalls.isEmpty())
        val result = pending.await()
        assertEquals(1_000L, testScheduler.currentTime)
        assertEquals("ep-9", result.resume!!.items.single().id)
        assertEquals(3, starts.size)
    }

    @Test
    fun slowLibraryDoesNotDelayThePreviewOrRequireASecondRequest() = runTest(dispatcher) {
        val api = FeedApi(beforeLatest = { if (it == MOVIE_LIBRARY_ID) delay(5_000) })
        val previews = mutableListOf<HomeFeed>()
        val pending = async { repository(api).feedWithPreview { previews += it } }
        testScheduler.runCurrent()
        assertFalse(pending.isCompleted)
        val first = previews.single()
        assertTrue(first.hero.isNotEmpty())
        assertEquals("ep-9", first.resume!!.items.single().id)
        assertEquals(listOf(SOURCE_LIBRARY_ID), first.latest.map { it.libraryId })
        val complete = (pending.await() as NovumResult.Success).value
        assertEquals(5_000L, testScheduler.currentTime)
        assertEquals(first.hero, complete.hero)
        assertEquals(first.resume, complete.resume)
        assertEquals(listOf(SOURCE_LIBRARY_ID, MOVIE_LIBRARY_ID, TV_LIBRARY_ID), complete.latest.map { it.libraryId })
        assertEquals(1, previews.size)
        assertEquals(1, api.itemsCalls.size)
        assertEquals(complete.libraries.size, api.latestCalls.size)
    }

    @Test
    fun slowDirectorySourceOrMetadataCannotBlockAnAlreadyMergedResumeRow() = runTest(dispatcher) {
        for (slow in listOf("views", "source", "enrichment")) {
            val api = FeedApi(
                nextUpItems = listOf(episode("duplicate", "series-9", 10), episode("next", "other", 1)),
                beforeHomeRequest = { if (it == slow) delay(5_000) },
                beforeLatest = { if (slow == "source" && it == SOURCE_LIBRARY_ID) delay(5_000) },
                beforeEnrichment = { if (slow == "enrichment") delay(5_000) },
            )
            val start = testScheduler.currentTime
            val previews = mutableListOf<HomeFeed>()
            val pending = async { repository(api).feedWithPreview { previews += it } }
            testScheduler.advanceTimeBy(500)
            assertFalse(pending.isCompleted)
            assertEquals(slow, 1, previews.size)
            val preview = previews.single()
            assertTrue(preview.hero.isEmpty())
            assertTrue(preview.heroPending)
            assertEquals(listOf("ep-9", "next"), preview.resume!!.items.map { it.id })
            val full = (pending.await() as NovumResult.Success).value
            assertEquals(5_000L, testScheduler.currentTime - start)
            assertEquals(preview.resume, full.resume)
            assertTrue(full.hero.isNotEmpty())
            assertFalse(full.heroPending)
            assertEquals(1, previews.size)
            assertEquals(1, api.itemsCalls.size)
            assertEquals(full.libraries.size, api.latestCalls.size)
        }
    }

    @Test
    fun readyRecommendationReplacesTheEarlyPlaceholderBeforeOtherLibrariesFinish() = runTest(dispatcher) {
        val api = FeedApi(beforeLatest = {
            when (it) {
                SOURCE_LIBRARY_ID -> delay(1_000)
                MOVIE_LIBRARY_ID -> delay(5_000)
            }
        })
        val previews = mutableListOf<HomeFeed>()
        val pending = async { repository(api).feedWithPreview { previews += it } }
        testScheduler.advanceTimeBy(500)
        assertTrue(previews.single().heroPending)
        testScheduler.advanceTimeBy(700)
        assertFalse(pending.isCompleted)
        assertEquals(2, previews.size)
        assertTrue(previews.last().hero.isNotEmpty())
        assertFalse(previews.last().heroPending)
        assertEquals(previews.first().resume, previews.last().resume)
        val complete = (pending.await() as NovumResult.Success).value
        assertEquals(5_000L, testScheduler.currentTime)
        assertEquals(previews.last().hero, complete.hero)
        assertEquals(complete.libraries.size, api.latestCalls.size)
    }

    @Test
    fun aFastSourceKeepsHeroFirstAndDoesNotWaitForThePreviewTimer() = runTest(dispatcher) {
        val api = FeedApi(beforeLatest = { if (it == SOURCE_LIBRARY_ID) delay(100) })
        val previews = mutableListOf<HomeFeed>()
        val feed = (repository(api).feedWithPreview { previews += it } as NovumResult.Success).value
        assertEquals(100L, testScheduler.currentTime)
        assertTrue(previews.isEmpty())
        assertTrue(feed.hero.isNotEmpty())
    }

    @Test
    fun switchingAccountsWhileTheDirectoryIsSlowCancelsTheEarlyPreview() = runTest(dispatcher) {
        val holder = activeHolder()
        val api = FeedApi(beforeHomeRequest = { if (it == "views") delay(1_000) })
        val repo = repository(api, holder)
        val previews = mutableListOf<HomeFeed>()
        val pending = async { repo.feedWithPreview { previews += it } }
        testScheduler.runCurrent()
        holder.update(fixtureSession().copy(userId = "another"))
        testScheduler.advanceTimeBy(500)
        assertTrue(previews.isEmpty())
        assertTrue(pending.await().errorOrNull() is NovumError.Unauthorized)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun emptyResumeNeverReplacesTheSkeletonOrDelaysACancelledRequest() = runTest(dispatcher) {
        val previews = mutableListOf<HomeFeed>()
        val api = FeedApi(resumeItems = emptyList(), beforeLatest = { delay(5_000) })
        val pending = async { repository(api).feedWithPreview { previews += it } }
        testScheduler.advanceTimeBy(500)
        assertTrue(previews.isEmpty())
        pending.cancel()
        pending.join()
        assertTrue(pending.isCancelled)
        assertTrue(api.itemsCalls.isEmpty())
    }

    @Test
    fun repeatedViewsDoNotIssueDuplicateRequestsOrProduceRepeatedRowKeys() = runTest(dispatcher) {
        val api = FeedApi(libraryItems = defaultLibraries() + defaultLibraries())
        val repository = repository(api)
        val libraries = (repository.libraries() as NovumResult.Success).value
        assertEquals(defaultLibraries().map { it.Id }, libraries.map { it.id })
        val feed = (repository.feed() as NovumResult.Success).value
        assertEquals(feed.libraries.size, api.latestCalls.size)
        assertEquals(listOf(SOURCE_LIBRARY_ID, MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertEquals(1, api.latestCalls.count { it.parentId == SOURCE_LIBRARY_ID })
    }

    @Test
    fun decoratedMixedSourceMovesFirstAndKeepsOtherRowsAndResumeInTheirOriginalOrder() = runTest(dispatcher) {
        val feed = feed(FeedApi())

        // 名称允许装饰 emoji，混合库不必具有 movies/tvshows CollectionType。
        assertEquals(listOf(SOURCE_LIBRARY_ID, MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertEquals(listOf("🔥 全库追新 🎬", "电影库", "剧集库"), feed.latest.map { it.libraryName })
        assertTrue(feed.libraries.any { it.id == SOURCE_LIBRARY_ID && it.kind == null })
        assertFalse(feed.libraries.any { it.id == MUSIC_LIBRARY_ID })
        assertEquals(listOf("source-one", "source-two"), feed.latest.first().items.map { it.id })

        val resume = feed.resume!!.items.single()
        assertEquals("ep-9", resume.id)
        assertEquals("续播剧集", resume.title)
        assertEquals("S01E09", resume.subtitle)
        assertEquals(0.5f, resume.progress!!, 0.001f)
        assertFalse(resume.isNextUp)
        assertNull(feed.nextUp)
    }

    @Test
    fun heroSamplesAWiderSourcePoolWithoutGrowingTheLatestRow() = runTest(dispatcher) {
        val source = (1..120).map { candidate("source-$it") }
        val api = FeedApi(sourceItems = source)
        val feed = feed(api)
        val availableIds = source.take(HERO_CANDIDATE_LIMIT).map { it.Id }.toSet()

        assertEquals(HERO_LIMIT, feed.hero.size)
        assertTrue(feed.hero.all { it.id in availableIds })
        assertEquals(18, feed.latest.first().items.size)
        assertEquals(HERO_CANDIDATE_LIMIT, api.latestCalls.single { it.parentId == SOURCE_LIBRARY_ID }.limit)
        assertTrue("候选不再局限于最新行的18部", feed.hero.any { it.id.removePrefix("source-").toInt() > 18 })
        assertEquals(
            setOf(MOVIE_LIBRARY_ID, SOURCE_LIBRARY_ID, TV_LIBRARY_ID, EMPTY_LIBRARY_ID),
            api.latestCalls.map { it.parentId }.toSet(),
        )
        assertEquals(api.latestCalls.size, api.latestCalls.map { it.parentId }.distinct().size)
        val enrichment = api.itemsCalls.single()
        assertEquals(availableIds, enrichment.ids!!.split(',').toSet())
        assertEquals(HERO_CANDIDATE_LIMIT, enrichment.limit)
        assertNull(enrichment.includeItemTypes)
        assertNull(enrichment.minPremiereDate)
        assertNull(enrichment.minDateCreated)
    }

    @Test
    fun heroDoesNotRankOrFilterTheSourceByRatingReleaseDateOrOtherLibraries() = runTest(dispatcher) {
        val source = listOf(
            candidate("old-low-rated-movie").copy(
                PremiereDate = "1988-01-01T00:00:00.000Z",
                ProductionYear = 1988,
                CommunityRating = 1f,
            ),
            candidate("old-series").copy(
                Type = "Series",
                DateCreated = "1988-01-01T00:00:00.000Z",
                DateLastMediaAdded = "1988-01-01T00:00:00.000Z",
            ),
        )
        val api = FeedApi(sourceItems = source)

        val feed = feed(api)

        assertEquals(source.map { it.Id }.toSet(), feed.hero.map { it.id }.toSet())
        assertEquals("剧集", feed.hero.single { it.id == "old-series" }.subtitle)
        assertTrue(api.itemsCalls.all { it.ids != null })
        assertTrue(feed.hero.none { it.id.startsWith("other-") })
    }

    @Test
    fun heroRotationIsDeterministicPerSeed() = runTest(dispatcher) {
        val repository = repository(FeedApi(sourceItems = (1..18).map { candidate("source-$it") }))
        repository.heroSeedProvider = { 7L }

        val first = (repository.feed() as NovumResult.Success).value.hero.map { it.id }
        val second = (repository.feed() as NovumResult.Success).value.hero.map { it.id }

        assertEquals(HERO_LIMIT, first.size)
        assertEquals(first, second)
    }

    @Test
    fun heroRotationChangesAcrossSeeds() = runTest(dispatcher) {
        val repository = repository(FeedApi(sourceItems = (1..18).map { candidate("source-$it") }))
        repository.heroSeedProvider = { 1L }
        val first = (repository.feed() as NovumResult.Success).value.hero.map { it.id }
        repository.heroSeedProvider = { 2L }
        val second = (repository.refreshHero() as NovumResult.Success).value.hero.map { it.id }

        assertTrue(first != second)
        assertEquals(HERO_LIMIT, first.distinct().size)
        assertEquals(HERO_LIMIT, second.distinct().size)
    }

    @Test
    fun selectedLibraryIdIsUsedAcrossRenamesAndIgnoredForAnotherAccount() = runTest(dispatcher) {
        val holder = activeHolder()
        val settings = FakeSettingsRepository(AppSettings(
            homeHeroSourceId = MOVIE_LIBRARY_ID,
            homeHeroSourceAccountKey = holder.playbackPrefsNamespace().orEmpty(),
        ))
        val api = FeedApi(libraryItems = defaultLibraries().map { if (it.Id == MOVIE_LIBRARY_ID) it.copy(Name = "已改名") else it })
        val repo = repository(api, holder, settings)

        val selected = (repo.feed() as NovumResult.Success).value
        assertEquals(listOf("other-movie"), selected.hero.map { it.id })
        assertEquals(HERO_CANDIDATE_LIMIT, api.latestCalls.single { it.parentId == MOVIE_LIBRARY_ID }.limit)
        assertEquals(HOME_LATEST_ROW_LIMIT, api.latestCalls.single { it.parentId == SOURCE_LIBRARY_ID }.limit)

        holder.update(fixtureSession().copy(userId = "another-account"))
        val another = (repo.feed() as NovumResult.Success).value
        assertEquals(setOf("source-one", "source-two"), another.hero.map { it.id }.toSet())
    }

    @Test
    fun automaticHeroSourceFollowsServerOrderInsteadOfTheRecentLibraryName() = runTest(dispatcher) {
        val libraries = defaultLibraries().sortedBy { if (it.Id == MOVIE_LIBRARY_ID) 0 else 1 }
        val api = FeedApi(libraryItems = libraries)

        val feed = feed(api)

        assertEquals(listOf("other-movie"), feed.hero.map { it.id })
        assertEquals(HERO_CANDIDATE_LIMIT, api.latestCalls.single { it.parentId == MOVIE_LIBRARY_ID }.limit)
        assertEquals(HOME_LATEST_ROW_LIMIT, api.latestCalls.single { it.parentId == SOURCE_LIBRARY_ID }.limit)
    }

    @Test
    fun automaticHeroSourceSkipsAudioOnlyLibraries() = runTest(dispatcher) {
        val libraries = defaultLibraries().sortedBy { if (it.Id == MUSIC_LIBRARY_ID) 0 else 1 }

        val feed = feed(FeedApi(libraryItems = libraries))

        assertEquals(setOf("source-one", "source-two"), feed.hero.map { it.id }.toSet())
        assertFalse(feed.libraries.any { it.id == MUSIC_LIBRARY_ID })
    }

    @Test
    fun unavailableExplicitSourceDoesNotBorrowFromTheAutomaticLibrary() = runTest(dispatcher) {
        val holder = activeHolder()
        val settings = FakeSettingsRepository(AppSettings(
            homeHeroSourceId = "hidden-library",
            homeHeroSourceAccountKey = holder.playbackPrefsNamespace().orEmpty(),
        ))

        val feed = (repository(FeedApi(), holder, settings).feed() as NovumResult.Success).value

        assertTrue(feed.hero.isEmpty())
        assertTrue(feed.latest.isNotEmpty())
    }

    @Test
    fun heroExcludesResumeAndNextUpBySeriesIdentityBeforeTheirVisibleRowLimit() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(candidate("series-resume").copy(Type = "Series"), candidate("series-next").copy(Type = "Series"), candidate("keep")),
            resumeItems = listOf(episode("resume", "series-resume", 1)),
            nextUpItems = (1..20).map { episode("next-$it", if (it == 20) "series-next" else "other-series-$it", it) },
        )
        assertEquals(listOf("keep"), feed(api).hero.map { it.id })
    }

    @Test
    fun temporarySourceFailureUsesTheSamePoolButUnauthorizedNeverFallsBackToCachedContent() = runTest(dispatcher) {
        var failure = 0
        val api = FeedApi(beforeLatest = { id ->
            if (id == SOURCE_LIBRARY_ID && failure == 1) error("temporary source outage")
            if (id == SOURCE_LIBRARY_ID && failure == 2) throw HttpException(Response.error<Any>(401, "unauthorized".toResponseBody()))
        })
        val repo = repository(api)
        val first = (repo.feed() as NovumResult.Success).value.hero
        failure = 1
        assertEquals(first, (repo.feed() as NovumResult.Success).value.hero)
        failure = 2
        val rejected = repo.feed()
        assertTrue(rejected is NovumResult.Failure)
        assertTrue((rejected as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    @Test
    fun explicitHeroReplacementReportsSourceFailureWhileQuietRefreshKeepsTheSuccessfulPool() = runTest(dispatcher) {
        var sourceUnavailable = false
        val api = FeedApi(beforeLatest = { id ->
            if (id == SOURCE_LIBRARY_ID && sourceUnavailable) throw IOException("source temporarily unavailable")
        })
        val repo = repository(api)
        val initial = (repo.feed() as NovumResult.Success).value.hero
        assertTrue(initial.isNotEmpty())

        sourceUnavailable = true
        val replacement = repo.refreshHero()
        assertTrue(replacement is NovumResult.Failure)
        assertTrue((replacement as NovumResult.Failure).error is NovumError.Network)

        val quietRefresh = repo.feed()
        assertTrue(quietRefresh is NovumResult.Success)
        assertEquals(initial, (quietRefresh as NovumResult.Success).value.hero)
    }

    @Test
    fun heroFiltersMissingIdsBackgroundsAndResumeEntriesBeforeSampling() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(
                candidate("displayable"),
                candidate("no-background").copy(BackdropImageTags = emptyList()),
                candidate("blank-first-background").copy(BackdropImageTags = listOf(" ", "valid-later-tag")),
                candidate(null),
                candidate(""),
                candidate(" "),
                resumeEpisode(),
            ),
        )

        val feed = feed(api)

        assertEquals(listOf("displayable"), feed.hero.map { it.id })
        assertEquals("displayable", api.itemsCalls.single().ids)
        assertEquals(listOf("ep-9"), feed.resume!!.items.map { it.id })
    }

    @Test
    fun heroExcludesAnimationGenresAndTagsWithoutRemovingTheirLatestOrResumeCards() = runTest(dispatcher) {
        val animated = listOf(
            candidate("animated-movie").copy(Genres = listOf("动画")),
            candidate("animated-series").copy(Type = "Series", Tags = listOf(" Anime ")),
        )
        val liveAction = candidate("live-action", "Animation in the title is not a classification")
        val api = FeedApi(
            sourceItems = animated + liveAction,
            resumeItems = listOf(candidate("animated-resume").copy(Genres = listOf("动画"))),
        )

        val feed = feed(api)

        assertEquals(listOf("live-action"), feed.hero.map { it.id })
        assertEquals((animated + liveAction).map { it.Id }, feed.latest.first().items.map { it.id })
        assertEquals(listOf("animated-resume"), feed.resume!!.items.map { it.id })
        assertEquals("live-action", api.itemsCalls.single().ids)
    }

    @Test
    fun heroAlsoExcludesAnimationDiscoveredDuringFullMetadataEnrichment() = runTest(dispatcher) {
        val source = listOf(candidate("genre-animation"), candidate("tag-animation"), candidate("live-action"))
        val api = FeedApi(
            sourceItems = source,
            enrichedItems = listOf(
                source[0].copy(Genres = listOf("動畫")),
                source[1].copy(Tags = listOf("ANIMATION")),
                source[2].copy(Genres = listOf("剧情")),
            ),
        )

        val feed = feed(api)

        assertEquals(listOf("live-action"), feed.hero.map { it.id })
        assertEquals(source.map { it.Id }, feed.latest.first().items.map { it.id })
        assertEquals(source.mapNotNull { it.Id }.toSet(), api.itemsCalls.single().ids!!.split(',').toSet())
        assertTrue(api.itemsCalls.single().fields.split(',').containsAll(listOf("Genres", "Tags")))
    }

    @Test
    fun enrichmentFailureCannotRestoreAlreadyExcludedAnimation() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(
                candidate("animated").copy(Tags = listOf("动漫")),
                candidate("live-action"),
            ),
            failEnrichment = true,
        )

        val feed = feed(api)

        assertEquals(listOf("live-action"), feed.hero.map { it.id })
        assertEquals("live-action", api.itemsCalls.single().ids)
        assertEquals(listOf("animated", "live-action"), feed.latest.first().items.map { it.id })
    }

    @Test
    fun allAnimationSourceLeavesHeroEmptyWithoutRequestingEnrichment() = runTest(dispatcher) {
        val api = FeedApi(sourceItems = listOf(candidate("animated").copy(Genres = listOf("Animation"))))

        val feed = feed(api)

        assertTrue(feed.hero.isEmpty())
        assertTrue(api.itemsCalls.isEmpty())
        assertEquals(listOf("animated"), feed.latest.first().items.map { it.id })
    }

    @Test
    fun heroDeduplicatesTheSourceAndKeepsTheMoreCompleteDto() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(
                candidate("same-item", "Sparse title"),
                candidate("same-item", "Complete title").copy(
                    CommunityRating = 8.5f,
                    OfficialRating = "PG-13",
                    Overview = "Complete overview",
                    ProductionYear = 2000,
                ),
            ),
        )

        val result = feed(api)
        val hero = result.hero.single()

        assertEquals("same-item", hero.id)
        assertEquals("Complete title", hero.title)
        assertEquals(8.5f, hero.rating!!, 0.001f)
        assertEquals("Complete overview", hero.overview)
        assertEquals("same-item", api.itemsCalls.single().ids)
        assertEquals("同一响应也用于最新行，不能把重复 id 交给 LazyRow", listOf("same-item"), result.latest.first().items.map { it.id })
    }

    @Test
    fun repeatedLatestItemsDoNotConsumeTheVisibleRowLimit() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = List(HOME_LATEST_ROW_LIMIT) { candidate("same-item") } +
                (1..HOME_LATEST_ROW_LIMIT).map { candidate("unique-$it") },
        )

        val latest = feed(api).latest.first().items

        assertEquals(HOME_LATEST_ROW_LIMIT, latest.size)
        assertEquals(listOf("same-item") + (1 until HOME_LATEST_ROW_LIMIT).map { "unique-$it" }, latest.map { it.id })
        assertEquals(latest.size, latest.distinctBy { it.id }.size)
    }

    @Test
    fun heroRefetchesTheSelectedIdsWithFullMetadata() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(candidate("source-one")),
            enrichedItems = listOf(
                candidate("source-one").copy(
                    OfficialRating = "PG-13",
                    Genres = listOf("动作", "科幻"),
                    MediaStreams = listOf(
                        MediaStreamDto(Type = "Video", Codec = "hevc", Height = 2160, VideoRange = "HDR"),
                        MediaStreamDto(Type = "Audio", Codec = "eac3"),
                    ),
                ),
            ),
        )

        val hero = feed(api).hero.single()

        assertEquals("PG-13", hero.officialRating)
        assertEquals(listOf("动作", "科幻"), hero.genres)
        assertEquals("HEVC", hero.videoCodec)
        assertEquals("4K", hero.resolution)
        assertEquals("EAC3", hero.audioFormat)
        assertEquals(listOf("HDR10"), hero.videoFormats)
        val request = api.itemsCalls.single()
        assertEquals("source-one", request.ids)
        assertEquals(1, request.limit)
        assertTrue(request.fields.split(',').containsAll(listOf("MediaStreams", "OfficialRating")))
    }

    @Test
    fun enrichmentCannotInjectOtherLibraryItemsOrRemoveTheSourceBackground() = runTest(dispatcher) {
        val api = FeedApi(
            sourceItems = listOf(candidate("source-one")),
            enrichedItems = listOf(
                candidate("other-injected"),
                candidate("source-one", "Enriched title").copy(
                    OfficialRating = "PG-13",
                    BackdropImageTags = emptyList(),
                ),
            ),
        )

        val hero = feed(api).hero.single()

        assertEquals("source-one", hero.id)
        assertEquals("Enriched title", hero.title)
        assertEquals("PG-13", hero.officialRating)
        assertTrue(hero.backdropUrl.orEmpty().contains("source-one"))
        assertTrue(hero.backdropUrl.orEmpty().contains("tag=source-backdrop"))
    }

    @Test
    fun enrichmentFailureKeepsSourceDtosAndOtherRows() = runTest(dispatcher) {
        val api = FeedApi(sourceItems = listOf(candidate("source-one", "Source title")), failEnrichment = true)

        val feed = feed(api)

        assertEquals("Source title", feed.hero.single().title)
        assertEquals(listOf(SOURCE_LIBRARY_ID, MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertEquals("ep-9", feed.resume!!.items.single().id)
    }

    @Test
    fun automaticSourceUsesTheFirstRemainingLibraryWhenTheFormerNamedSourceDisappears() = runTest(dispatcher) {
        val api = FeedApi(libraryItems = defaultLibraries().filterNot { it.Id == SOURCE_LIBRARY_ID })

        val feed = feed(api)

        assertEquals(listOf("other-movie"), feed.hero.map { it.id })
        assertEquals(listOf(MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertEquals("other-movie", api.itemsCalls.single().ids)
        assertFalse(api.latestCalls.any { it.parentId == SOURCE_LIBRARY_ID })
    }

    @Test
    fun failedSourceLeavesHeroEmptyAndDoesNotHideOtherRowsOrResume() = runTest(dispatcher) {
        val api = FeedApi(failedLatest = setOf(SOURCE_LIBRARY_ID))

        val feed = feed(api)

        assertTrue(feed.hero.isEmpty())
        assertEquals(listOf(MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertEquals("ep-9", feed.resume!!.items.single().id)
        assertTrue(api.itemsCalls.isEmpty())
    }

    @Test
    fun unsuitableSourceLeavesHeroEmptyButKeepsItsContentRow() = runTest(dispatcher) {
        val api = FeedApi(sourceItems = listOf(candidate("no-background").copy(BackdropImageTags = emptyList())))

        val feed = feed(api)

        assertTrue(feed.hero.isEmpty())
        assertEquals(SOURCE_LIBRARY_ID, feed.latest.first().libraryId)
        assertEquals("🔥 全库追新 🎬", feed.latest.first().libraryName)
        assertTrue(api.itemsCalls.isEmpty())
    }

    @Test
    fun emptySourceRowIsHiddenWithoutFallingBackToOtherLibraryHeroCandidates() = runTest(dispatcher) {
        val api = FeedApi(sourceItems = emptyList())

        val feed = feed(api)

        assertTrue(feed.hero.isEmpty())
        assertEquals(listOf(MOVIE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
        assertTrue(api.itemsCalls.isEmpty())
    }

    @Test
    fun anotherLibraryFailureDoesNotHideTheSourceRowOrHero() = runTest(dispatcher) {
        val feed = feed(FeedApi(failedLatest = setOf(MOVIE_LIBRARY_ID)))

        assertEquals(setOf("source-one", "source-two"), feed.hero.map { it.id }.toSet())
        assertEquals(listOf(SOURCE_LIBRARY_ID, TV_LIBRARY_ID), feed.latest.map { it.libraryId })
    }

    @Test
    fun emptyServerProducesEmptyFeed() = runTest(dispatcher) {
        val feed = feed(FeedApi(libraryItems = emptyList(), resumeItems = emptyList()))

        assertTrue(feed.isEmpty)
        assertNull(feed.resume)
        assertNull(feed.nextUp)
    }

    @Test
    fun sparseResumeCardsUseMatchingLogoTagsBeforeFallingBackToTheImageEndpoint() = runTest(dispatcher) {
        val server = fixtureSession().server
        for (service in listOf(ServiceKind.Emby, ServiceKind.Jellyfin)) {
            val holder = SessionHolder().apply { update(fixtureSession().copy(serviceKind = service)) }
            val api = FeedApi(
                sourceItems = listOf(
                    candidate("movie").copy(ImageTags = mapOf("Logo" to "movie-v2")),
                    candidate("show").copy(Type = "Series", ImageTags = mapOf("Logo" to "series-v1")),
                ),
                resumeItems = listOf(
                    candidate("movie"), episode("ep1", "show", 1), candidate("untagged"),
                    episode("ep2", "other", 2),
                ),
                nextUpItems = listOf(episode("ep3", "other", 3).copy(
                    ParentLogoItemId = "other", ParentLogoImageTag = "next-tag")),
            )
            val feed = (repository(api, holder).feed() as NovumResult.Success).value
            assertEquals(listOf(
                EmbyImages.logo(server, "movie", "movie-v2"),
                EmbyImages.logo(server, "show", "series-v1"),
                EmbyImages.logo(server, "untagged", null),
                EmbyImages.logo(server, "other", "next-tag"),
            ), feed.resume!!.items.map { it.logoUrl })
            assertEquals(1, api.itemsCalls.size)
        }
    }

    @Test
    fun resumeRowAbsorbsNextUpEntriesWithoutDuplicatesOrFinishedEntries() = runTest(dispatcher) {
        val api = FeedApi(
            nextUpItems = listOf(
                resumeEpisode(),
                resumeEpisode().copy(Id = "ep-10", IndexNumber = 10),
                episode("ep-8-1", "series-8", 1),
                episode("ep-8-2", "series-8", 2),
                episode("finished", "series-finished", 1).copy(UserData = UserDataDto(Played = true)),
                episode("complete", "series-complete", 1).copy(UserData = UserDataDto(PlayedPercentage = 100.0)),
            ),
        )

        val feed = feed(api)

        val resume = feed.resume!!
        assertEquals(listOf("ep-9", "ep-8-1"), resume.items.map { it.id })
        assertEquals(listOf(false, true), resume.items.map { it.isNextUp })
        assertNull(feed.nextUp)
    }

    @Test
    fun resumeRowKeepsOnlyTheMostRecentEpisodeOfEachSeries() = runTest(dispatcher) {
        val api = FeedApi(
            resumeItems = listOf(
                episode("recent-episode", "series-one", 2),
                episode("older-episode", "series-one", 1),
                candidate("movie-one"),
                episode("other-episode", "series-two", 1),
            ),
        )

        val feed = feed(api)

        assertEquals(
            listOf("recent-episode", "movie-one", "other-episode"),
            feed.resume!!.items.map { it.id },
        )
    }

    @Test
    fun staleCompletedResumeEntriesDoNotHideTheNextEpisode() = runTest(dispatcher) {
        val api = FeedApi(
            resumeItems = listOf(
                episode("watched", "series-one", 1).copy(UserData = UserDataDto(Played = true)),
                episode("complete", "series-two", 1).copy(UserData = UserDataDto(PlayedPercentage = 100.0)),
            ),
            nextUpItems = listOf(
                episode("next-one", "series-one", 2),
                episode("next-two", "series-two", 2),
            ),
        )

        val entries = feed(api).resume!!.items

        assertEquals(listOf("next-one", "next-two"), entries.map { it.id })
        assertTrue(entries.all { it.isNextUp })
    }

    @Test
    fun feedFromThePreviousAccountIsDiscardedWhenSourceLatestFinishesAfterASwitch() = runTest(dispatcher) {
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val holder = activeHolder()
        val api = FeedApi(beforeLatest = { libraryId ->
            if (libraryId == SOURCE_LIBRARY_ID) {
                entered.complete(Unit)
                released.await()
            }
        })
        val repository = repository(api, holder)
        val pending = async { repository.feedWithPreview { throw AssertionError("previous account preview") } }
        entered.await()

        holder.update(fixtureSession().copy(userId = "other-user", token = "other-fixture-token"))
        released.complete(Unit)

        val result = pending.await()
        assertTrue(result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    private suspend fun feed(api: EmbyApi): HomeFeed =
        (repository(api).feed() as NovumResult.Success).value

    private fun repository(api: EmbyApi, holder: SessionHolder = activeHolder(), settings: SettingsRepository = FakeSettingsRepository()): DefaultMediaRepository {
        val clients = object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = api
        }
        return DefaultMediaRepository(
            clients = clients,
            sessionHolder = holder,
            dispatchers = dispatchers,
            strings = FakeMediaStrings,
            logger = NoopNovumLogger,
            settings = settings,
        ).apply { heroSeedProvider = { 42L } }
    }
}

private const val SOURCE_LIBRARY_ID = "source-library"
private const val MOVIE_LIBRARY_ID = "movie-library"
private const val TV_LIBRARY_ID = "tv-library"
private const val EMPTY_LIBRARY_ID = "empty-library"
private const val MUSIC_LIBRARY_ID = "music-library"

private fun defaultLibraries(): List<ItemDto> = listOf(
    ItemDto(Id = SOURCE_LIBRARY_ID, Name = "🔥 全库追新 🎬", CollectionType = null),
    ItemDto(Id = MOVIE_LIBRARY_ID, Name = "电影库", CollectionType = "movies"),
    ItemDto(Id = TV_LIBRARY_ID, Name = "剧集库", CollectionType = "tvshows"),
    ItemDto(Id = EMPTY_LIBRARY_ID, Name = "空库", CollectionType = "movies"),
    ItemDto(Id = MUSIC_LIBRARY_ID, Name = "音乐库", CollectionType = "music"),
)

private fun candidate(id: String?, title: String = id.orEmpty()): ItemDto = ItemDto(
    Id = id,
    Name = title,
    Type = "Movie",
    BackdropImageTags = listOf("source-backdrop"),
)

private fun episode(id: String, seriesId: String, index: Int): ItemDto = ItemDto(
    Id = id,
    Name = "第 $index 集",
    Type = "Episode",
    SeriesId = seriesId,
    SeriesName = "续播剧集",
    ParentIndexNumber = 1,
    IndexNumber = index,
    RunTimeTicks = 1_000L,
    BackdropImageTags = listOf("episode-backdrop"),
)

private fun resumeEpisode(): ItemDto =
    episode("ep-9", "series-9", 9).copy(UserData = UserDataDto(PlaybackPositionTicks = 500L))

private fun fixtureSession() = Session(
    server = "https://media.example",
    token = "fixture-token",
    userId = "fixture-user",
    userName = "Fixture",
    serverName = "Fixture server",
    deviceId = "fixture-device",
)

private fun activeHolder(): SessionHolder = SessionHolder().apply { update(fixtureSession()) }

/** In-memory fixtures record queries so obsolete cross-library ranking cannot hide behind fallback. */
private class FeedApi(
    private val libraryItems: List<ItemDto> = defaultLibraries(),
    private val sourceItems: List<ItemDto> = listOf(
        candidate("source-one"),
        candidate("source-two").copy(Type = "Series"),
    ),
    private val resumeItems: List<ItemDto> = listOf(resumeEpisode()),
    private val nextUpItems: List<ItemDto> = emptyList(),
    private val failedLatest: Set<String> = emptySet(),
    private val enrichedItems: List<ItemDto> = emptyList(),
    private val failEnrichment: Boolean = false,
    private val beforeHomeRequest: suspend (String) -> Unit = {},
    private val beforeLatest: suspend (String) -> Unit = {},
    private val beforeEnrichment: suspend () -> Unit = {},
) : EmbyApiStub() {
    data class LatestCall(val parentId: String, val limit: Int)
    data class ItemsCall(
        val ids: String?,
        val limit: Int,
        val includeItemTypes: String?,
        val minPremiereDate: String?,
        val minDateCreated: String?,
        val fields: String,
    )

    val latestCalls = mutableListOf<LatestCall>()
    val itemsCalls = mutableListOf<ItemsCall>()

    override suspend fun views(uid: String, fields: String): QueryResultDto<ItemDto> {
        beforeHomeRequest("views")
        return QueryResultDto(Items = libraryItems, TotalRecordCount = libraryItems.size)
    }

    override suspend fun resume(uid: String, limit: Int, parentId: String?, mediaTypes: String, fields: String): QueryResultDto<ItemDto> {
        beforeHomeRequest("resume")
        return QueryResultDto(Items = resumeItems, TotalRecordCount = resumeItems.size)
    }

    override suspend fun nextUp(uid: String, limit: Int, fields: String, seriesId: String?): QueryResultDto<ItemDto> {
        beforeHomeRequest("nextUp")
        return QueryResultDto(Items = nextUpItems, TotalRecordCount = nextUpItems.size)
    }

    override suspend fun latest(uid: String, parentId: String, limit: Int, fields: String): List<ItemDto> {
        latestCalls += LatestCall(parentId, limit)
        beforeLatest(parentId)
        if (parentId in failedLatest) error("Fixture library request failed")
        return when (parentId) {
            SOURCE_LIBRARY_ID -> sourceItems
            MOVIE_LIBRARY_ID -> listOf(candidate("other-movie").copy(CommunityRating = 10f))
            TV_LIBRARY_ID -> listOf(candidate("other-series").copy(Type = "Series"))
            else -> emptyList()
        }.take(limit)
    }

    override suspend fun items(
        uid: String,
        parentId: String?,
        ids: String?,
        personIds: String?,
        recursive: Boolean,
        includeItemTypes: String?,
        searchTerm: String?,
        sortBy: String,
        sortOrder: String,
        startIndex: Int,
        limit: Int,
        maxOfficialRating: String?,
        genres: String?,
        filters: String?,
        minPremiereDate: String?,
        minDateCreated: String?,
        fields: String,
    ): QueryResultDto<ItemDto> {
        itemsCalls += ItemsCall(ids, limit, includeItemTypes, minPremiereDate, minDateCreated, fields)
        beforeEnrichment()
        if (failEnrichment) error("Fixture enrichment failed")
        return QueryResultDto(Items = enrichedItems, TotalRecordCount = enrichedItems.size)
    }
}
