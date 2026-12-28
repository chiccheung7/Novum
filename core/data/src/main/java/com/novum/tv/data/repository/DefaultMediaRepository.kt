package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.failureOf
import com.novum.tv.core.result.successOf
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.emby.UserDataUpdateDto
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.homeHeroSourceIdFor
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.MediaPage
import com.novum.tv.model.Season
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

/**
 * 媒体库浏览仓储默认实现。
 *
 * 依赖 [SessionHolder] 提供服务器与用户 id：未登录时直接返回 `Unauthorized`，
 * 不发起任何网络请求。
 *
 * @param clients Emby API 提供者。
 * @param sessionHolder 当前会话（服务器、用户、Token）。
 * @param dispatchers 调度器，网络与映射统一切到 IO。
 */
class DefaultMediaRepository @Inject constructor(
    private val clients: EmbyApiProvider,
    private val sessionHolder: SessionHolder,
    private val dispatchers: DispatcherProvider,
    private val strings: MediaStrings,
    private val logger: NovumLogger,
    private val playbackSync: PlaybackProgressSync = PlaybackProgressSync(sessionHolder),
    private val settings: SettingsRepository = object : SettingsRepository {
        override val settings = flowOf(AppSettings())
        override suspend fun update(transform: (AppSettings) -> AppSettings) = Unit
    },
) : ProgressiveHomeFeed {
    internal val heroPool = HomeHeroPool(sessionHolder)
    private class MutationGate(val mutex: Mutex = Mutex(), var callers: Int = 0)
    private val mutationGates = mutableMapOf<String, MutationGate>()
    private var mutationOwner: SessionSnapshot? = null

    override suspend fun libraries(): NovumResult<List<MediaLibrary>> = withSession(waitForPlayback = false) { owner ->
        val server = owner.server
        val userId = owner.userId
        if (server.isBlank() || userId.isBlank()) {
            return@withSession failureOf(NovumError.Unauthorized())
        }
        safeCall {
            clients.api(server, owner)
                .views(uid = userId)
                .Items
                .mapNotNull { dto -> dto.toLibrary(server) }
                .distinctBy { it.id }
        }
    }

    override suspend fun items(
        parentId: String?,
        startIndex: Int,
        limit: Int,
        sortBy: String,
        ascending: Boolean,
        filters: String?,
        searchTerm: String?,
        includeItemTypes: String?,
    ): NovumResult<MediaPage> = withSession(
        // MediaItem has no watch state, but a server-side filter or sort can depend on it.
        waitForPlayback = sortBy !in CATALOG_SORTS || (filters != null && filters != "IsFavorite"),
    ) { owner ->
        if (parentId?.startsWith("uhd.") == true) return@withSession failureOf(NovumError.Unauthorized())
        val server = owner.server
        val userId = owner.userId
        if (server.isBlank() || userId.isBlank()) {
            return@withSession failureOf(NovumError.Unauthorized())
        }
        safeCall {
            val response = clients.api(server, owner).items(
                uid = userId,
                parentId = parentId,
                startIndex = startIndex,
                limit = limit,
                sortBy = sortBy,
                sortOrder = if (ascending) "Ascending" else "Descending",
                filters = filters,
                searchTerm = searchTerm,
                includeItemTypes = includeItemTypes,
                fields = GRID_FIELDS,
            )
            // 兼容服务可能忽略 Limit。先截断原始行，再过滤无效条目，避免越过收藏待重试的位置。
            val rows = if (response.Items.size > limit) response.Items.take(limit) else response.Items
            MediaPage(
                items = rows.mapNotNull { dto -> dto.toMediaItem(server, strings) },
                total = response.TotalRecordCount,
                receivedCount = rows.size,
            )
        }
    }

    override suspend fun detail(itemId: String): NovumResult<MediaDetail> = withSession { owner ->
        if (isNativeId(itemId)) return@withSession failureOf(NovumError.Unauthorized())
        val server = owner.server
        val userId = owner.userId
        if (server.isBlank() || userId.isBlank()) {
            return@withSession failureOf(NovumError.Unauthorized())
        }
        safeCall {
            val detail = clients.api(server, owner)
                .detail(uid = userId, itemId = itemId)
                .toDetail(server = server, fallbackId = itemId, strings = strings)
            detail
        }
    }

    /** 人物全部作品：按 PersonIds 过滤，并按首播日期和年份倒序。 */
    override suspend fun personWorks(personId: String): NovumResult<List<MediaItem>> =
        withSession(waitForPlayback = false) { owner ->
            if (isNativeId(personId)) return@withSession failureOf(NovumError.Unauthorized())
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withSession failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val api = clients.api(server, owner)
                val works = LinkedHashMap<String, MediaItem>()
                val seenPages = HashSet<List<Pair<String?, String?>>>()
                var startIndex = 0
                while (true) {
                    val page = api.items(
                        uid = userId,
                        personIds = personId,
                        recursive = true,
                        includeItemTypes = "Movie,Series",
                        sortBy = "PremiereDate,ProductionYear",
                        sortOrder = "Descending",
                        startIndex = startIndex,
                        limit = PERSON_WORKS_PAGE_SIZE,
                        fields = GRID_FIELDS,
                    )
                    if (page.Items.isEmpty()) break
                    // Detect a gateway ignoring StartIndex from the raw response. A page
                    // whose entries lack IDs is not the end: later pages may be valid.
                    // Keep ordered identities only. Optional metadata can vary between replays
                    // and retaining whole result pages keeps all DTOs alive until the last page.
                    if (!seenPages.add(page.Items.map { dto -> dto.Id to dto.Name.takeIf { dto.Id == null } })) break
                    for (dto in page.Items) {
                        val id = dto.Id ?: continue
                        if (id in works) continue
                        val item = dto.toMediaItem(server, strings) ?: continue
                        works[item.id] = item
                    }
                    startIndex += page.Items.size
                    if (page.TotalRecordCount > 0 && startIndex >= page.TotalRecordCount) break
                    if (page.TotalRecordCount <= 0 && page.Items.size < PERSON_WORKS_PAGE_SIZE) break
                }
                works.values.toList()
            }
        }

    /** 人物搜索只映射服务器 `/Persons` 响应，不查询本地索引或派生本地候选。 */
    override suspend fun searchPersons(query: String, limit: Int): List<PersonRef> {
        val owner = sessionHolder.capture()
        if (owner.serviceKind !in setOf(ServiceKind.Emby, ServiceKind.Jellyfin)) return emptyList()
        val people = withContext(dispatchers.io) {
            val server = owner.server
            val userId = owner.userId
            val keyword = query.trim()
            if (sessionHolder.capture() !== owner || server.isBlank() || userId.isBlank() || keyword.isEmpty()) {
                return@withContext emptyList()
            }
            safeCall {
                clients.api(server, owner)
                    .persons(userId = userId, searchTerm = keyword, limit = limit)
                    .Items
                    // 有的网关把 /Persons 路由到了普通条目搜索：按 Type 过滤，
                    // 只有确凿是 Person 的才采纳（缺 Type 的按惯例视为人物）
                    .mapNotNull { dto ->
                        val type = dto.Type?.trim()
                        if (type != null && !type.equals("Person", ignoreCase = true)) {
                            null
                        } else {
                            dto.toPersonRef(server)
                        }
                    }
            }.let { result ->
                when (result) {
                    is NovumResult.Success -> result.value.take(limit)
                    is NovumResult.Failure -> {
                        logger.w(TAG, "服务器人物搜索失败")
                        emptyList()
                    }
                }
            }
        }
        return if (sessionHolder.capture() === owner) people else emptyList()
    }

    override suspend fun seasons(seriesId: String): NovumResult<List<Season>> =
        withSession { owner ->
            if (isNativeId(seriesId)) return@withSession failureOf(NovumError.Unauthorized())
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withSession failureOf(NovumError.Unauthorized())
            }
            safeCall {
                clients.api(server, owner)
                    .seasons(seriesId = seriesId, userId = userId)
                    .Items
                    .mapIndexedNotNull { index, dto -> dto.toSeason(index, strings) }
                    .sortedBy { it.index }
            }
        }

    override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> =
        withSession { owner ->
            if (isNativeId(seriesId) || isNativeId(seasonId)) return@withSession failureOf(NovumError.Unauthorized())
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withSession failureOf(NovumError.Unauthorized())
            }
            safeCall {
                clients.api(server, owner)
                    .episodes(seriesId = seriesId, userId = userId, seasonId = seasonId)
                    .Items
                    .filter { it.canBelongToSeries(seriesId) }
                    .mapIndexedNotNull { index, dto -> dto.toEpisode(server, index, strings) }
                    // 服务端偶尔把同一集下发两次（多版本/虚拟集）：不去重会让
                    // 选集列表出现重复 key（LazyRow 直接崩溃），也会让集号跳号
                    .distinctBy { it.id }
                    // 全季口径（seasonId = null）时先按季再按集：只按集号会把各季同号集交错
                    .sortedWith(compareBy({ it.seasonIndex }, { it.index }))
            }
        }

    /**
     * 季级演职员：取该季分集的 `People[]` 合并。
     *
     * 剧集条目只挂全剧演职员，季级换角/客串只能从分集拿。按出现集数排序，
     * 主角（每集都在）在前、客串在后；请求失败由页面回落剧集级演职员。
     */
    override suspend fun seasonCast(seriesId: String, seasonId: String): NovumResult<List<CastMember>> =
        withSession(waitForPlayback = false) { owner ->
            if (isNativeId(seriesId) || isNativeId(seasonId)) return@withSession failureOf(NovumError.Unauthorized())
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withSession failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val cast = clients.api(server, owner)
                    .episodes(
                        seriesId = seriesId,
                        userId = userId,
                        seasonId = seasonId,
                        // 长剧集不必整季拉取：前若干集已覆盖常驻主创与主要客串
                        limit = CAST_SAMPLE_EPISODES,
                        fields = "${EmbyApi.EPISODE_FIELDS},People",
                    )
                    .Items
                    .toSeasonCast(server, strings)
                cast
            }
        }

    override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> =
        withSession { owner ->
            if (isNativeId(seriesId)) return@withSession failureOf(NovumError.Unauthorized())
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withSession failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val api = clients.api(server, owner)
                // 单剧集 NextUp——详情页默认定位的「当前集」。字段用
                // 分集口径（带 MediaSources），让焦点集的多版本信息开箱即用；
                // 全部看完且无上新时服务端返回空列表 → null（页面回落剧集级）。
                //
                // 部分 Emby 兼容网关会忽略 SeriesId，直接返回全库 NextUp。
                // 必须在客户端按 SeriesId 再过滤，否则详情页会拿别的剧集的分集当
                // 定位锚点，默认季随之错到第一季（提示集不在本剧任何一季里）。
                // 取一批而不是 1 条：网关忽略 SeriesId 时，本剧的那条会排在这批
                // 里面，limit=1 就只能拿到别剧的分集然后整体失败。
                val candidates = api.nextUp(
                    uid = userId,
                    limit = NEXTUP_HINT_LIMIT,
                    fields = EmbyApi.EPISODE_FIELDS,
                    seriesId = seriesId,
                ).Items.filter { it.canBelongToSeries(seriesId) && !it.isPlaybackComplete() }
                val next = candidates.firstOrNull { it.SeriesId == seriesId }
                    ?: api.confirmNextUp(seriesId, userId, candidates)
                // NextUp 被网关忽略/为空时，回落到该剧最近的续播分集（同样按
                // SeriesId 过滤，防止 ParentId 也被忽略）。仍无进度则返回 null。
                val hint = next ?: api.resume(
                    uid = userId,
                    limit = RESUME_HINT_LIMIT,
                    parentId = seriesId,
                ).Items.firstOrNull {
                    it.SeriesId == seriesId && it.canBelongToSeries(seriesId) && !it.isPlaybackComplete()
                }
                hint?.let { dto -> dto.toEpisode(server, index = 0, strings = strings) }
            }
        }

    // NextUp 可能既忽略 SeriesId 参数又省略响应中的 SeriesId。即使只有一条，
    // 也要在本剧分集目录确认其 id 后才能直接起播。整批只查一次，不拉片源和简介。
    private suspend fun EmbyApi.confirmNextUp(
        seriesId: String,
        userId: String,
        candidates: List<ItemDto>,
    ): ItemDto? {
        if (candidates.isEmpty()) return null
        // 候选季也可能属于别的剧，不能把它当作目录查询的过滤条件。
        val directory = try {
            episodes(seriesId, userId, fields = "SeriesId,SeasonId,ParentIndexNumber,UserData").Items
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error.toNovumError() is NovumError.Unauthorized) throw error
            return null // 目录暂不可用时仍可尝试有明确剧集归属的 Resume。
        }
        for (hint in candidates) {
            val match = directory.firstOrNull {
                it.Id == hint.Id && it.canBelongToSeries(seriesId) && !it.isPlaybackComplete()
            } ?: continue
            return hint.copy(
                SeriesId = seriesId,
                SeasonId = match.SeasonId ?: hint.SeasonId,
                ParentIndexNumber = match.ParentIndexNumber ?: hint.ParentIndexNumber,
            )
        }
        return null
    }

    override suspend fun setFavorite(itemId: String, favorite: Boolean): NovumResult<Boolean> =
        withItemMutation(itemId) { owner ->
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withItemMutation failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val api = clients.api(server, owner)
                val data = if (favorite) {
                    api.addFavorite(uid = userId, itemId = itemId)
                } else {
                    api.removeFavorite(uid = userId, itemId = itemId)
                }
                data.IsFavorite ?: favorite
            }
        }

    override suspend fun setPlayed(itemId: String, played: Boolean): NovumResult<Boolean> =
        withItemMutation(itemId) { owner ->
            val server = owner.server
            val userId = owner.userId
            if (server.isBlank() || userId.isBlank()) {
                return@withItemMutation failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val api = clients.api(server, owner)
                val data = if (played) {
                    api.markPlayed(uid = userId, itemId = itemId)
                } else {
                    api.markUnplayed(uid = userId, itemId = itemId)
                }
                data.Played
            }
        }

    override suspend fun setPlayedAndResetProgress(itemId: String, played: Boolean): NovumResult<Boolean> =
        withItemMutation(itemId) { owner ->
            if (owner.server.isBlank() || owner.userId.isBlank()) {
                return@withItemMutation failureOf(NovumError.Unauthorized())
            }
            safeCall {
                val api = clients.api(owner.server, owner)
                val data = if (played) api.markPlayed(owner.userId, itemId) else api.markUnplayed(owner.userId, itemId)
                // The reset endpoint requires a concrete favorite flag. Some mark responses
                // contain only progress. Never send a guessed false over an existing favorite.
                val favorite = data.IsFavorite ?: run {
                    check(sessionHolder.capture() === owner)
                    val detail = api.detail(owner.userId, itemId, fields = "UserData")
                    check(detail.Id == null || detail.Id == itemId)
                    checkNotNull(detail.UserData?.IsFavorite)
                }
                check(sessionHolder.capture() === owner)
                api.updateUserData(
                    uid = owner.userId,
                    itemId = itemId,
                    body = UserDataUpdateDto(
                        PlaybackPositionTicks = 0L,
                        Played = data.Played,
                        PlayedPercentage = if (data.Played) 100.0 else 0.0,
                        IsFavorite = favorite,
                        PlayCount = data.PlayCount,
                        UnplayedItemCount = data.UnplayedItemCount,
                        Rating = data.Rating,
                        LastPlayedDate = data.LastPlayedDate,
                        Key = data.Key,
                        ItemId = data.ItemId,
                        ServerId = data.ServerId,
                    ),
                )
                data.Played
            }
        }

    override suspend fun feed(): NovumResult<HomeFeed> = feed(forceHero = false)

    override suspend fun refreshHero(): NovumResult<HomeFeed> = feed(forceHero = true)

    override suspend fun feedWithPreview(onPreview: suspend (HomeFeed) -> Unit): NovumResult<HomeFeed> =
        feed(forceHero = false, onPreview = onPreview)

    private data class LatestBlock(val items: List<ItemDto>, val row: HomeLatestRow?)

    private suspend fun feed(
        forceHero: Boolean,
        onPreview: (suspend (HomeFeed) -> Unit)? = null,
    ): NovumResult<HomeFeed> = withSession { owner ->
        val server = owner.server
        val userId = owner.userId
        if (server.isBlank() || userId.isBlank()) {
            return@withSession failureOf(NovumError.Unauthorized())
        }
        safeCall {
            val api = clients.api(server, owner)
            coroutineScope {
                // 续播与下一集只依赖当前账号，在播放上报完成后与目录、偏好并行读取。
                val resumeItems = asyncOrNull { api.resume(uid = userId).Items }
                val nextUpItems = asyncOrNull { api.nextUp(uid = userId).Items }
                val preferences = async { settings.settings.first() }
                val allLibraries = api.views(uid = userId).Items.mapNotNull { dto -> dto.toLibrary(server) }
                    .distinctBy { it.id }
                // Use the server's first supported library unless this account has an explicit source.
                val sourceId = preferences.await().homeHeroSourceIdFor(owner.playbackPrefsNamespace())
                    ?: allLibraries.firstOrNull {
                        it.kind == "movies" || it.kind == "tvshows" ||
                            it.kind.isNullOrBlank() || it.kind == "mixed" || it.isRecentUpdatesSource
                    }?.id
                val libraries = allLibraries.filter {
                    it.kind == "movies" || it.kind == "tvshows" || it.isRecentUpdatesSource || it.id == sourceId
                }
                val recentLibraryId = libraries.firstOrNull { it.isRecentUpdatesSource }?.id
                var sourceLatestFailure: Throwable? = null
                // 给推荐详情和续播留出请求位置，避免它们排在大量慢库之后。
                val otherLibraries = Semaphore(3)
                suspend fun loadLatest(library: MediaLibrary): LatestBlock {
                    val items = api.latest(
                        uid = userId,
                        parentId = library.id,
                        limit = if (library.id == sourceId) HERO_CANDIDATE_LIMIT else HOME_LATEST_ROW_LIMIT,
                    )
                    // Hero 的原始候选可达 96 条。行内只为前 18 条有效且唯一的卡片构造图片地址。
                    val entries = items.asSequence()
                        .distinctBy { it.Id }
                        .mapNotNull { dto -> dto.toHomeEntry(server, strings) }
                        .take(HOME_LATEST_ROW_LIMIT)
                        .toList()
                    val row = if (entries.isEmpty()) {
                        null
                    } else {
                        HomeLatestRow(
                            libraryId = library.id,
                            libraryName = library.name,
                            items = entries,
                        )
                    }
                    return LatestBlock(items, row)
                }
                val latestPerLibrary = libraries.sortedBy { it.id != sourceId }.associate { library ->
                    library.id to asyncOrNull {
                        if (library.id != sourceId) return@asyncOrNull otherLibraries.withPermit { loadLatest(library) }
                        try {
                            loadLatest(library)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (throwable: Throwable) {
                            sourceLatestFailure = throwable
                            throw throwable
                        }
                    }
                }
                val sourceRequest = sourceId?.let { latestPerLibrary[it] }
                val source = sourceRequest?.await()
                if (forceHero) sourceLatestFailure?.let { throw it }

                // Some gateways return stale completed entries from Resume. Remove them
                // before series deduplication, otherwise they hide a valid NextUp episode.
                val resumeDtoItems = resumeItems.await().orEmpty().filterNot { it.isPlaybackComplete() }
                // 正在续播的条目不占用 Hero 推荐位，避免重复展示。
                val resumeIds = resumeDtoItems.mapNotNull { dto -> dto.Id }.toSet()
                // 继续观看行合并 NextUp：播放中的集保留在行内，看完或追平的剧集由 NextUp 递补。
                // 同一剧集只保留一张卡：
                // 在看的优先，NextUp 条目按分集 id + 剧集 id 双重去重后追加行尾。
                val resumeSeriesIds = resumeDtoItems.mapNotNull { dto -> dto.SeriesId }.toSet()
                val nextUpDtoItems = nextUpItems.await().orEmpty().filterNot { it.isPlaybackComplete() }
                val nextUpEntries = nextUpDtoItems
                    .filter { dto -> dto.Id !in resumeIds && dto.SeriesId !in resumeSeriesIds }
                    // 同剧集的多个 NextUp 只留首个；SeriesId 缺失时按分集 id 去重，
                    // 不能把所有无剧集归属的条目折叠成一张卡。
                    .distinctBy { dto -> dto.SeriesId ?: dto.Id }
                val mergedResume = (resumeDtoItems.map { it to false } + nextUpEntries.map { it to true })
                    .distinctBy { (dto, _) -> dto.SeriesId ?: dto.Id }
                    .take(HOME_ROW_RESUME_LIMIT)
                // Reserve the full movie/series identity, including episodes that
                // NextUp adds outside the visible continue-watching row limit.
                val reserved = (resumeDtoItems + nextUpDtoItems).mapNotNull { it.heroIdentity() }.toSet()
                val sourceItems = if (sourceRequest == null) emptyList() else source?.items
                val hero = if (sourceId == null) emptyList() else heroPool.select(
                    owner = owner,
                    sourceId = sourceId,
                    force = forceHero,
                    sourceItems = sourceItems,
                    reserved = reserved,
                    enrich = { ids ->
                        asyncOrNull {
                            api.items(uid = userId, ids = ids.joinToString(","), limit = ids.size).Items
                        }.await()
                    },
                ).mapNotNull { it.toHomeEntry(server, strings) }

                fun assemble(blocks: List<LatestBlock>): HomeFeed {
                    // Sparse Resume/NextUp responses can omit artwork that another row supplies.
                    // Keep version tags by their actual owner, never by title or episode number.
                    val resumeLogoTags = buildMap<String, String> {
                        fun rememberLogo(dto: ItemDto) {
                            val itemId = dto.Id
                            val ownTag = dto.ImageTags["Logo"]
                            if (!itemId.isNullOrBlank() && !ownTag.isNullOrBlank()) put(itemId, ownTag)
                            val parentId = dto.ParentLogoItemId
                            val parentTag = dto.ParentLogoImageTag
                            if (!parentId.isNullOrBlank() && !parentTag.isNullOrBlank()) put(parentId, parentTag)
                        }
                        blocks.forEach { it.items.forEach(::rememberLogo) }
                        nextUpDtoItems.forEach(::rememberLogo)
                        resumeDtoItems.forEach(::rememberLogo)
                    }
                    return HomeFeed(
                        hero = hero,
                        resume = mergedResume
                            .mapNotNull { (dto, isNextUp) ->
                                dto.toHomeEntry(server, strings, resumeLogoTags)?.copy(isNextUp = isNextUp)
                            }
                            .toRow(HOME_ROW_RESUME),
                        // 首页按媒体库目录构建分库内容行。
                        libraries = libraries,
                        nextUp = null,
                        latest = blocks.mapNotNull { it.row }.sortedBy { it.libraryId != recentLibraryId },
                    )
                }

                if (onPreview != null && latestPerLibrary.values.any { !it.isCompleted }) {
                    // Only append rows below the preview. A different recent-updates row must stay first.
                    val firstId = recentLibraryId ?: libraries.firstOrNull()?.id
                    val preview = assemble(listOfNotNull(source?.takeIf { sourceId == firstId }))
                    if (!preview.isEmpty) withContext(dispatchers.main) {
                        if (sessionHolder.capture() === owner) onPreview(preview)
                    }
                }
                assemble(libraries.mapNotNull { latestPerLibrary.getValue(it.id).await() })
            }
        }
    }

    /**
     * 同一条目的收藏和观看写入按顺序完成。清零进度会回传完整 UserData 快照，
     * 不能让旧快照覆盖期间完成的收藏操作；不同集仍可并行批量标记。
     */
    private suspend fun <T> withItemMutation(
        itemId: String,
        block: suspend (SessionSnapshot) -> NovumResult<T>,
    ): NovumResult<T> {
        if (isNativeId(itemId)) return failureOf(NovumError.Unauthorized())
        return withSession { owner ->
        val gate = synchronized(mutationGates) {
            if (sessionHolder.capture() !== owner) {
                null
            } else {
                if (mutationOwner !== owner) {
                    mutationGates.clear()
                    mutationOwner = owner
                }
                mutationGates.getOrPut(itemId) { MutationGate() }.also { it.callers++ }
            }
        } ?: return@withSession failureOf(NovumError.Unauthorized())
        try {
            gate.mutex.withLock {
                if (sessionHolder.capture() !== owner) failureOf(NovumError.Unauthorized())
                else block(owner)
            }
        } finally {
            synchronized(mutationGates) {
                gate.callers--
                if (gate.callers == 0 && mutationOwner === owner && mutationGates[itemId] === gate) {
                    mutationGates.remove(itemId)
                }
            }
        }
        }
    }

    /** Capture before IO dispatch so a queued action cannot silently move to a different account. */
    private suspend fun <T> withSession(
        waitForPlayback: Boolean = true,
        block: suspend (SessionSnapshot) -> NovumResult<T>,
    ): NovumResult<T> {
        val owner = sessionHolder.capture()
        if (owner.serviceKind !in setOf(ServiceKind.Emby, ServiceKind.Jellyfin)) return failureOf(NovumError.Unauthorized())
        // Home, details, season counts and mutations need the last reported position.
        // Catalog-only reads still use both account checks around the IO dispatch.
        if (waitForPlayback) playbackSync.awaitReports(owner)
        val result = withContext(dispatchers.io) {
            if (sessionHolder.capture() !== owner) {
                failureOf(NovumError.Unauthorized())
            } else {
                block(owner)
            }
        }
        return if (sessionHolder.capture() === owner) result else failureOf(NovumError.Unauthorized())
    }

    /** 统一异常映射，保证仓储不向 UI 抛异常。 */
    private suspend fun <T> safeCall(block: suspend () -> T): NovumResult<T> = try {
        successOf(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        failureOf(throwable.toNovumError())
    }
}

private fun isNativeId(value: String?): Boolean = value?.startsWith("uhd.") == true

private fun ItemDto.canBelongToSeries(seriesId: String): Boolean =
    !Id.isNullOrBlank() && Id != seriesId && (SeriesId.isNullOrBlank() || SeriesId == seriesId) &&
        (Type.isNullOrBlank() || Type.equals("Episode", ignoreCase = true))

/** 日志标签。 */
private const val TAG = "MediaRepo"

/** 季级演职员取样集数：足够覆盖常驻主创与主要客串，又不至于整季大请求。 */
private const val CAST_SAMPLE_EPISODES = 24

private const val PERSON_WORKS_PAGE_SIZE = 60

private val CATALOG_SORTS = setOf("DateCreated", "PremiereDate", "CommunityRating", "SortName")

/** 网格、搜索与人物作品页只映射 MediaItem，省去逐条传输音视频流、简介和题材。 */
private const val GRID_FIELDS = "PrimaryImageAspectRatio,ProductionYear,CommunityRating,ImageTags,SeriesName"

/** NextUp 为空时回查续播列表的条数上限。 */
private const val RESUME_HINT_LIMIT = 12

/**
 * 单剧集 NextUp 的取样条数：网关忽略 `SeriesId` 时用来在客户端捞出本剧那条，
 * 太小会漏、太大浪费，8 条足够覆盖若干在追剧集。
 */
private const val NEXTUP_HINT_LIMIT = 8
