package com.novum.tv.data.repository.uhd

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdIdentity
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.repository.HomePreview
import com.novum.tv.data.repository.PlaybackProgressSync
import com.novum.tv.data.repository.ProgressiveHomeFeed
import com.novum.tv.data.repository.UhdLibraryModeStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.homeHeroSourceIdFor
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.MediaPage
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.model.WatchState
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The native provider reuses UI domain models, never the Emby ID or response format. */
class UhdMediaRepository @Inject constructor(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
    private val libraryModes: UhdLibraryModeStore,
    private val dispatchers: DispatcherProvider,
    private val strings: MediaStrings,
    private val settings: SettingsRepository,
    private val playbackSync: PlaybackProgressSync = PlaybackProgressSync(sessions),
) : ProgressiveHomeFeed {
    private data class CursorSource(val path: String, val queries: Map<String, String?>)
    private data class Checkpoint(val source: Int, val cursor: String?)
    private class CursorState {
        val mutex = Mutex()
        val checkpoints = sortedMapOf(0 to Checkpoint(0, null))
        var end: Int? = null
    }
    private val cursorStates = object : LinkedHashMap<String, CursorState>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CursorState>?): Boolean = size > 16
    }
    private var cursorOwner: SessionSnapshot? = null
    private data class SearchKey(val query: String, val type: String?, val mode: String)
    private class SearchState {
        val mutex = Mutex()
        var response: JsonObject? = null
    }
    private val searches = object : LinkedHashMap<SearchKey, SearchState>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchKey, SearchState>?): Boolean = size > 4
    }
    private var searchOwner: SessionSnapshot? = null
    private val heroOverviews = UhdHeroOverviews(client, sessions)
    override fun supportsFavoriteSorting(): Boolean = false
    override suspend fun libraries(): NovumResult<List<MediaLibrary>> = operation(waitForPlayback = false) { identity ->
        collections(identity, libraryModes.mode(identity)).map { it.library(identity.server) }
    }

    override suspend fun items(parentId: String?, startIndex: Int, limit: Int, sortBy: String, ascending: Boolean,
        filters: String?, searchTerm: String?, includeItemTypes: String?): NovumResult<MediaPage> = operation(
        waitForPlayback = false, // Native grid queries only support catalog sorting and favorites.
    ) { identity ->
        require(startIndex >= 0 && limit in 1..100)
        val type = when (includeItemTypes) { "Movie" -> "movie"; "Series" -> "tv"; else -> null }
        if (!searchTerm.isNullOrBlank()) {
            val mode = libraryModes.mode(identity)
            val key = SearchKey(searchTerm, type, mode)
            val snapshot = synchronized(searches) {
                if (sessions.capture() !== identity.owner) throw UhdHttpException(401)
                if (searchOwner !== identity.owner) { searches.clear(); searchOwner = identity.owner }
                // A new submission owns a fresh result snapshot; later local pages
                // must slice that same response instead of re-running the search.
                if (startIndex == 0) searches.remove(key)
                searches.getOrPut(key) { SearchState() }
            }
            val response = snapshot.mutex.withLock {
                snapshot.response ?: client.get("library/search", mapOf("q" to searchTerm, "type" to type,
                    "limit" to "100", "mode" to mode), identity).asObject().also { snapshot.response = it }
            }
            val rows = response.rows("items")
            // Keyword results have an explicit truncation flag, never an estimated total.
            val page = rows.drop(startIndex).take(limit)
            return@operation MediaPage(page.map { it.mediaItem(identity.server) }, rows.size, page.size,
                hasMore = startIndex.toLong() + page.size < rows.size, totalIsExact = !response.flag("truncated"))
        }
        val queries = mapOf("type" to type, "sort_by" to sortName(sortBy), "sort_order" to if (ascending) "asc" else "desc")
        val sources = if (filters == "IsFavorite") {
            (type?.let(::listOf) ?: listOf("movie", "tv")).map { favoriteType ->
                CursorSource("me/favorites", mapOf("type" to favoriteType))
            }
        } else if (parentId != null) {
            val ref = uhdRef(parentId, "collection")
            listOf(CursorSource(nativePath("library", "collections", ref.rawId, "items"), queries))
        } else {
            collections(identity, libraryModes.mode(identity)).map { collection ->
                CursorSource(nativePath("library", "collections", collection.requiredText("id"), "items"), queries)
            }
        }
        cursorPage(sources, startIndex, limit, identity)
    }

    override suspend fun watchState(itemId: String): NovumResult<WatchState> = operation { identity ->
        val ref = uhdRef(itemId, "movie", "tv", "episode")
        val data = client.get(nativePath(endpoint(ref.kind), ref.rawId), identity = identity).asObject()
        val media = if (ref.kind == "episode") data.obj("episode") else data
        val state = media.obj("user_state")
        WatchState(state.flagOrNull("favorite"), state.flag("played"), state.resumePositionMs())
    }

    override suspend fun detail(itemId: String): NovumResult<MediaDetail> = operation { identity ->
        val ref = uhdRef(itemId, "movie", "tv", "episode")
        val data = client.get(nativePath(endpoint(ref.kind), ref.rawId), identity = identity).asObject()
        val media = if (ref.kind == "episode") data.obj("episode") else data
        val series = if (ref.kind == "episode") data.obj("series") else null
        val state = media.obj("user_state")
        val parentMediaId = series?.requiredText("id") ?: ref.rawId
        // Once the item exists, its versions and credits can load independently.
        val (assets, credits) = coroutineScope {
            val files = async {
                if (ref.kind == "tv") JsonObject(emptyMap()) else optionalAssets(ref, identity)
            }
            val people = readAllCursor(nativePath("media", parentMediaId, "credits"), emptyMap(), identity)
            files.await() to people
        }
        val videos = assets.videosFor(ref)
        val first = videos.firstOrNull()
        val external = assets.externalSubtitleTracks(ref, identity.server)
        val versions = videos.map { it.version(external) }
        MediaDetail(
            id = itemId, title = media.text("title") ?: strings.episodeLabel(media.int("episode_number") ?: 0),
            type = when (ref.kind) { "tv" -> "Series"; "episode" -> "Episode"; else -> "Movie" },
            year = (media.int("release_year") ?: series?.int("release_year"))?.takeIf { it > 0 },
            rating = media.rating() ?: series?.rating(), officialRating = null,
            runtimeMinutes = media.minutes(), overview = media.text("description"),
            genres = media.genres().ifEmpty { series?.genres().orEmpty() },
            posterUrl = media.resource(identity.server, "poster_url") ?: series?.resource(identity.server, "poster_url"),
            backdropUrl = media.resource(identity.server, "fanart_url") ?: series?.resource(identity.server, "fanart_url"),
            logoUrl = media.resource(identity.server, "logo_url") ?: series?.resource(identity.server, "logo_url"),
            videoFormats = listOfNotNull(first?.text("video_range")), videoCodec = first?.text("encoding"),
            resolution = versions.firstOrNull()?.resolution,
            audioFormat = first?.rows("audio_tracks")?.firstOrNull()?.text("codec_name"),
            isFavorite = state.flagOrNull("favorite"), played = state.flag("played"),
            resumePositionMs = state.resumePositionMs(), childCount = null,
            premiereDate = media.text("release_date") ?: media.text("air_date"), status = media.text("status"),
            cast = credits.map { credit -> CastMember(credit.requiredText("name"), credit.text("character") ?:
                if (credit.text("role") == "director") strings.roleDirector() else strings.roleActor(),
                credit.resource(identity.server, "image_url"), UhdMediaId.encode("person", credit.requiredText("person_id"))) },
            studios = emptyList(), seriesId = series?.let { UhdMediaId.encode("tv", it.requiredText("id")) },
            seasonIndex = if (ref.kind == "episode") data.obj("season").int("season_number") else null,
            index = media.int("episode_number"), versions = versions, seriesTitle = series?.text("title"),
            audioTracks = versions.firstOrNull()?.audioTracks.orEmpty(),
            subtitleTracks = versions.firstOrNull()?.subtitleTracks.orEmpty(),
        )
    }

    override suspend fun episodeVersions(episodeId: String): NovumResult<List<MediaVersionOption>> =
        operation(waitForPlayback = false) { identity ->
            val ref = uhdRef(episodeId, "episode")
            val assets = optionalAssets(ref, identity)
            val external = assets.externalSubtitleTracks(ref, identity.server)
            assets.videosFor(ref).map { it.version(external) }
        }

    // Native seasons only expose total episodes, unlike Emby's unplayed count.
    override suspend fun seasons(seriesId: String): NovumResult<List<Season>> = operation(waitForPlayback = false) { identity ->
        seasonRows(uhdRef(seriesId, "tv").rawId, identity).map { row ->
            val index = row.int("season_number") ?: throw SerializationException("UHD season number missing")
            Season(UhdMediaId.encode("season", row.requiredText("id")), row.text("title") ?: strings.seasonLabel(index), index,
                row.int("total_episodes"))
        }
    }

    override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> = operation { identity ->
        val series = uhdRef(seriesId, "tv")
        val selected = seasonId?.let { uhdRef(it, "season").rawId }
        val episodes = LinkedHashMap<String, Episode>()
        seasonRows(series.rawId, identity).filter { selected == null || it.text("id") == selected }.forEach { season ->
            val sid = season.requiredText("id")
            val number = season.int("season_number") ?: throw SerializationException("UHD season number missing")
            var received = 0L
            val seenPages = HashSet<List<String>>()
            var page = 1
            do {
                val result = client.get(nativePath("tv", series.rawId, "seasons", sid, "episodes"),
                    mapOf("page" to page.toString(), "page_size" to "100"), identity).asObject()
                val rows = result.rows("items")
                // Some servers cap page sizes below 100 or replay a page. Count raw rows for
                // paging, keeping only one entry per episode ID for the focusable list.
                if (rows.isEmpty() || !seenPages.add(rows.map { it.requiredText("id") })) break
                rows.forEach { row ->
                    val episode = row.episode(identity.server, number, sid)
                    episodes.putIfAbsent(episode.id, episode)
                }
                received += rows.size
                if (received >= (result.long("total") ?: throw SerializationException("UHD episode total missing"))) break
                page++
                check(page <= 10000) { "UHD episode pagination exceeded limit" }
            } while (true)
        }
        episodes.values.toList()
    }

    override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> = operation { identity ->
        val series = uhdRef(seriesId, "tv")
        val state = client.get(nativePath("tv", series.rawId, "playback-state"), identity = identity).asObject()
        val row = (state["resume"] as? JsonObject) ?: (state["next_up"] as? JsonObject) ?: return@operation null
        Episode(UhdMediaId.encode("episode", row.requiredText("episode_id")), row.text("title") ?: strings.episodeLabel(row.int("episode_number") ?: 0),
            row.int("season_number") ?: 0, row.int("episode_number") ?: 0, false, row.long("position_ms") ?: 0,
            row.minutes(), row.resource(identity.server, "thumb_url"), overview = null,
            seasonId = UhdMediaId.encode("season", row.requiredText("season_id")))
    }

    override suspend fun personWorks(personId: String): NovumResult<List<MediaItem>> = operation(waitForPlayback = false) { identity ->
        val ref = uhdRef(personId, "person")
        readAllCursor(nativePath("library", "persons", ref.rawId, "works"), emptyMap(), identity).map { it.mediaItem(identity.server) }
    }

    override suspend fun setFavorite(itemId: String, favorite: Boolean): NovumResult<Boolean> = operation { identity ->
        val ref = uhdRef(itemId, "movie", "tv", "person")
        val result = if (favorite) client.post("me/favorites", stateInput(ref), identity)
            else client.delete(nativePath("me", "favorites", ref.kind, ref.rawId), identity)
        result.asObject().flagOrNull("favorite") ?: favorite
    }

    override suspend fun setPlayed(itemId: String, played: Boolean): NovumResult<Boolean> = operation { identity ->
        val ref = uhdRef(itemId, "movie", "tv", "season", "episode")
        val result = if (played) client.post("me/played", stateInput(ref), identity)
            else client.delete(nativePath("me", "played", ref.kind, ref.rawId), identity)
        result.asObject().flag("played")
    }

    override suspend fun resumeLogo(item: HomeEntry): String? {
        if (!item.logoUrl.isNullOrBlank()) return item.logoUrl
        val mediaId = item.seriesId ?: item.id
        return operation(waitForPlayback = false) { identity -> heroOverviews.logo(mediaId, identity) }.valueOrNull()
    }

    override suspend fun feed(): NovumResult<HomeFeed> = loadFeed(null)

    override suspend fun feedWithPreview(onPreview: suspend (HomeFeed) -> Unit): NovumResult<HomeFeed> =
        loadFeed(onPreview)

    private suspend fun loadFeed(onPreview: (suspend (HomeFeed) -> Unit)?): NovumResult<HomeFeed> = operation { identity ->
        coroutineScope {
            // Playback states do not depend on library mode or the collection directory.
            val playback = async {
                val states = optionalHomeBlock { client.get("me/playback-states", mapOf("limit" to "20"), identity).asObject() }
                    ?: JsonObject(emptyMap())
                // A malformed playback record must not discard its siblings or the directory.
                states.rows("resume").mapNotNull { row ->
                    optionalHomeBlock { row.playbackEntry(identity.server, nextUp = false) }
                } + states.rows("next_up").mapNotNull { row ->
                    optionalHomeBlock { row.playbackEntry(identity.server, nextUp = true) }
                }
            }
            val preview = onPreview?.let { show ->
                HomePreview(this, publish = { feed ->
                    withContext(dispatchers.main) {
                        if (sessions.capture() !== identity.owner) throw UhdHttpException(401)
                        show(feed)
                    }
                }) { homeFeed(emptyList(), playback.await(), emptyList(), emptyList()) }
            }
            val preferences = async { settings.settings.first() }
            val rawLibraries = collections(identity, libraryModes.mode(identity))
            val libraries = rawLibraries.map { it.library(identity.server) }
            // The server controls visibility and order. Never substitute another hidden or missing source.
            val heroSourceId = preferences.await().homeHeroSourceIdFor(identity.owner?.playbackPrefsNamespace())
                ?: libraries.firstOrNull()?.id
            // Queue the selected source first without reordering the directory or the other rows.
            val sourceIndex = libraries.indexOfFirst { it.id == heroSourceId }
            val ordered = if (sourceIndex <= 0) rawLibraries else rawLibraries.toMutableList().apply {
                add(0, removeAt(sourceIndex))
            }
            val permits = Semaphore(4)
            val rows = ordered.map { library ->
                // Claim permits in source order, even on a multithreaded IO dispatcher.
                async(start = CoroutineStart.UNDISPATCHED) {
                    permits.withPermit { optionalHomeBlock { latestRow(library, identity) } }
                }
            }
            val source = if (sourceIndex >= 0) rows.first().await() else null
            val hero = source?.items.orEmpty().filter { it.backdropUrl != null }.take(12)
            val candidates = playback.await()
            preview?.show { homeFeed(libraries, candidates, listOfNotNull(source), hero) }
            // 已选库就绪后即可补简介，与其余分库并行。
            val enriched = async { heroOverviews.enrich(hero, identity) }
            val latest = rows.awaitAll().filterNotNull()
            homeFeed(libraries, candidates, latest, enriched.await())
        }
    }

    private suspend fun latestRow(library: JsonObject, identity: UhdIdentity): HomeLatestRow? {
        val id = library.requiredText("id")
        val result = client.get(nativePath("library", "collections", id, "items"),
            mapOf("sort_by" to "asset_updated_at", "sort_order" to "desc", "limit" to "18"), identity).asObject()
        val entries = result.rows("items").map { it.homeEntry(identity.server) }.distinctBy { it.id }
        if (entries.isEmpty()) return null
        return HomeLatestRow(UhdMediaId.encode("collection", id), library.requiredText("name"), entries)
    }

    private fun homeFeed(
        libraries: List<MediaLibrary>,
        candidates: List<HomeEntry>,
        latest: List<HomeLatestRow>,
        hero: List<HomeEntry>,
    ): HomeFeed {
        // Save artwork before merging episodes. A NextUp duplicate can carry the only series logo.
        val logos = buildMap {
            latest.forEach { row -> row.items.forEach { item -> item.logoUrl?.let { put(item.id, it) } } }
            hero.forEach { item -> item.logoUrl?.let { put(item.id, it) } }
            candidates.forEach { item -> item.logoUrl?.let { put(item.seriesId ?: item.id, it) } }
        }
        val resume = candidates.distinctBy { it.seriesId ?: it.id }
            .map { entry ->
                val logo = logos[entry.seriesId ?: entry.id]
                if (entry.logoUrl == null && logo != null) entry.copy(logoUrl = logo) else entry
            }
        return HomeFeed(hero = hero,
            resume = resume.takeIf { it.isNotEmpty() }?.let { HomeRow(HOME_ROW_RESUME, it) }, libraries = libraries,
            nextUp = null, latest = latest)
    }

    private suspend fun optionalAssets(ref: UhdMediaId.Ref, identity: UhdIdentity): JsonObject = try {
        client.get(nativePath(endpoint(ref.kind), ref.rawId, "assets"), identity = identity).asObject()
    } catch (error: UhdHttpException) {
        if (error.status != 404) throw error
        JsonObject(emptyMap())
    }

    private suspend fun collections(identity: UhdIdentity, mode: String) =
        client.get("library/collections", mapOf("mode" to mode), identity).asObject().rows("items")
            .distinctBy { it.requiredText("id") }
    private suspend fun seasonRows(seriesRawId: String, identity: UhdIdentity) =
        client.get(nativePath("tv", seriesRawId, "seasons"), identity = identity).asObject().rows("items")
            .distinctBy { it.requiredText("id") }

    private suspend fun <T> optionalHomeBlock(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (error is UhdHttpException && error.status == 401) throw error
        null
    }

    /** Translate the existing offset UI into real opaque cursors, retaining only bounded checkpoints. */
    private suspend fun cursorPage(sources: List<CursorSource>, start: Int, limit: Int, identity: UhdIdentity): MediaPage {
        if (sources.isEmpty()) return MediaPage(emptyList(), 0, 0, hasMore = false)
        val key = sources.joinToString("|") { it.path + it.queries.toSortedMap().toString() }
        val state = synchronized(cursorStates) {
            if (cursorOwner !== identity.owner) { cursorStates.clear(); cursorOwner = identity.owner }
            if (start == 0) cursorStates.remove(key)
            cursorStates.getOrPut(key) { CursorState() }
        }
        return state.mutex.withLock {
            state.end?.takeIf { start >= it }?.let { return@withLock MediaPage(emptyList(), it, 0, hasMore = false) }
            val nearest = state.checkpoints.entries.lastOrNull { it.key <= start } ?: state.checkpoints.entries.first()
            var offset = nearest.key
            var point = nearest.value
            val out = mutableListOf<JsonObject>()
            val seen = mutableSetOf<Checkpoint>()
            while (point.source < sources.size && out.size < limit) {
                if (!seen.add(point)) throw SerializationException("UHD cursor did not advance")
                val source = sources[point.source]
                val requested = (start.toLong() + limit - offset).coerceIn(1, 100).toInt()
                val result = client.get(source.path, source.queries + mapOf("limit" to requested.toString(), "cursor" to point.cursor), identity).asObject()
                val rows = result.rows("items")
                out += rows.drop((start - offset).coerceAtLeast(0)).take(limit - out.size)
                val next = result.text("next_cursor")
                point = if (next != null) Checkpoint(point.source, next) else Checkpoint(point.source + 1, null)
                // A full page ends this call immediately. Check its continuation before saving
                // it so a replay (including A -> B -> A across calls) cannot drive endless loads.
                if (next != null && (point in seen || state.checkpoints.any { (at, saved) -> at <= offset && saved == point })) {
                    throw SerializationException("UHD cursor did not advance")
                }
                offset += rows.size
                state.checkpoints[offset] = point
                while (state.checkpoints.size > 200) state.checkpoints.keys.firstOrNull { it != 0 }?.let(state.checkpoints::remove)
                if (seen.size > 10000) throw SerializationException("UHD pagination exceeded limit")
            }
            val atEnd = point.source >= sources.size
            if (atEnd) state.end = offset
            // If the last response exceeded the requested limit, the local slice still has a tail.
            val more = !atEnd || start.toLong() + out.size < offset
            MediaPage(out.map { it.mediaItem(identity.server) }, offset, out.size, hasMore = more, totalIsExact = atEnd)
        }
    }

    // Credits/person works are complete-list domain contracts and are collected without an invented count.
    private suspend fun readAllCursor(path: String, queries: Map<String, String?>, identity: UhdIdentity): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val result = client.get(path, queries + mapOf("limit" to "100", "cursor" to cursor), identity).asObject()
            out += result.rows("items")
            cursor = result.text("next_cursor")
            if (cursor != null && (!seen.add(cursor) || seen.size > 10000)) throw SerializationException("UHD cursor did not advance")
        } while (cursor != null)
        return out
    }

    private fun JsonObject.library(server: String) = MediaLibrary(UhdMediaId.encode("collection", requiredText("id")), requiredText("name"),
        when (text("media_type")) { "movie" -> "movies"; "tv" -> "tvshows"; else -> null },
        long("item_count")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt(), resource(server, "poster_url"))
    private fun stateInput(ref: UhdMediaId.Ref) = buildJsonObject { put("item_type", ref.kind); put("item_id", ref.rawId) }
    private fun sortName(raw: String) = when (raw) { "SortName", "Name" -> "title"; "CommunityRating" -> "rating"; "DateCreated" -> "asset_updated_at"; else -> "release_date" }
    private fun endpoint(kind: String) = when (kind) { "movie" -> "movies"; "episode" -> "episodes"; else -> "tv" }

    private suspend fun <T> operation(
        waitForPlayback: Boolean = true,
        block: suspend (UhdIdentity) -> T,
    ): NovumResult<T> {
        // Capture before dispatching. A queued action must remain bound to the account
        // that initiated it; otherwise an account switch while waiting for the IO
        // dispatcher could make the action borrow the new token.
        val owner: SessionSnapshot = sessions.capture()
        if (owner.serviceKind != ServiceKind.UhdNow || owner.token.isBlank() || owner.server.isBlank()) {
            return NovumResult.Failure(NovumError.Unauthorized())
        }
        // Watch-state reads and mutations still follow the previous player's final report.
        if (waitForPlayback) playbackSync.awaitReports(owner)
        return withContext(dispatchers.io) {
            try {
                if (sessions.capture() !== owner) throw UhdHttpException(401)
                val result = block(client.capture(owner))
                if (sessions.capture() !== owner) throw UhdHttpException(401)
                NovumResult.Success(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NovumResult.Failure(error.toUhdError())
            }
        }
    }
}
