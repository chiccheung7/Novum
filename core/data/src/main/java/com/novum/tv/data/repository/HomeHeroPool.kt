package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One bounded recommendation catalog per login; network state never crosses account changes. */
internal class HomeHeroPool(private val sessions: SessionHolder) {
    private data class Snapshot(
        val owner: SessionSnapshot,
        val sourceId: String,
        val createdAt: Long,
        val candidates: List<ItemDto>,
    )
    private val mutex = Mutex()
    private var snapshot: Snapshot? = null
    private var exposureOwner: SessionSnapshot? = null
    private val exposures = LinkedHashMap<String, Long>()
    internal var nowMs: () -> Long = System::currentTimeMillis

    suspend fun select(
        owner: SessionSnapshot,
        sourceId: String,
        force: Boolean,
        sourceItems: List<ItemDto>?,
        reserved: Set<String>,
        enrich: suspend (List<String>) -> List<ItemDto>?,
    ): List<ItemDto> = mutex.withLock {
        if (sessions.capture() !== owner) return@withLock emptyList()
        if (exposureOwner !== owner) {
            snapshot = null
            exposures.clear()
            exposureOwner = owner
        }
        val previous = snapshot?.takeIf {
            it.owner === owner && it.sourceId == sourceId
        }
        if (sourceItems == null && previous == null) return@withLock emptyList()
        val now = nowMs()
        // A transient source outage keeps the last known catalog even after TTL.
        // A successful empty source is authoritative and clears it.
        val stable = previous != null && (sourceItems == null || !force && now - previous.createdAt in 0 until HERO_POOL_TTL_MS)
        val rawFresh = sourceItems.orEmpty().take(HERO_CANDIDATE_LIMIT)
        val fresh = heroCandidates(rawFresh)
        val freshById = rawFresh.associateBy { it.Id }
        val catalog = if (stable && sourceItems?.isEmpty() != true) {
            // A successful source response defines current membership. Retaining
            // vanished items ahead of fresh ones would fill all 96 catalog slots
            // and prevent newly added items from entering the candidate catalog.
            previous.candidates
                .filter { old -> sourceItems == null || old.Id in freshById }
                .map { old -> freshById[old.Id]?.let { mergeHeroMetadata(old, it) } ?: old } + fresh
        } else fresh
        val bounded = heroCandidates(catalog).take(HERO_CANDIDATE_LIMIT)
        val ids = bounded.mapNotNull { it.Id }
        val full = if (ids.isEmpty()) null else enrich(ids)?.associateBy { it.Id }
        if (sessions.capture() !== owner) return@withLock emptyList()
        val enriched = heroCandidates(bounded.map { dto -> full?.get(dto.Id)?.let { mergeHeroMetadata(dto, it) } ?: dto })
            .map { it.forHeroCache() }
        val ordered = if (stable) {
            val previousIds = previous.candidates.mapNotNull { it.Id }.toSet()
            enriched.filter { it.Id in previousIds } + weightedHeroOrder(enriched.filterNot { it.Id in previousIds }, now, exposures)
        } else weightedHeroOrder(enriched, now, exposures)
        val selected = ordered.filter { it.heroIdentity() !in reserved }.take(HERO_LIMIT)
        snapshot = Snapshot(owner, sourceId, if (stable) previous.createdAt else now, ordered)
        // Count pool inclusion once per replacement, not every progress refresh.
        if (!stable) selected.mapNotNull { it.Id }.forEach { exposures[it] = now }
        while (exposures.size > HERO_EXPOSURE_LIMIT) exposures.remove(exposures.keys.first())
        selected
    }
}

/** 推荐池可能保留 96 个条目。格式角标只读取首条视频和音频，不保留详情页的片源与字幕列表。 */
private fun ItemDto.forHeroCache(): ItemDto = copy(
    MediaStreams = listOfNotNull(
        MediaStreams.firstOrNull { it.Type == "Video" },
        MediaStreams.firstOrNull { it.Type == "Audio" },
    ),
    MediaSources = emptyList(),
    People = emptyList(),
    Studios = emptyList(),
    Taglines = emptyList(),
)

/** Missing enrichment fields cannot erase useful source metadata or explicit exclusion labels. */
private fun mergeHeroMetadata(source: ItemDto, full: ItemDto): ItemDto = full.copy(
    Id = source.Id,
    Name = full.Name?.takeIf { it.isNotBlank() } ?: source.Name,
    Type = full.Type ?: source.Type,
    BackdropImageTags = full.BackdropImageTags.takeIf { it.firstOrNull()?.isNotBlank() == true } ?: source.BackdropImageTags,
    ImageTags = source.ImageTags + full.ImageTags,
    Genres = (source.Genres + full.Genres).distinct(),
    Tags = (source.Tags + full.Tags).distinct(),
    UserData = full.UserData ?: source.UserData,
    Overview = full.Overview?.takeIf { it.isNotBlank() } ?: source.Overview,
    ProductionYear = full.ProductionYear ?: source.ProductionYear,
    CommunityRating = full.CommunityRating ?: source.CommunityRating,
    OfficialRating = full.OfficialRating ?: source.OfficialRating,
    DateCreated = full.DateCreated ?: source.DateCreated,
    DateLastMediaAdded = full.DateLastMediaAdded ?: source.DateLastMediaAdded,
    PremiereDate = full.PremiereDate ?: source.PremiereDate,
    MediaStreams = full.MediaStreams.ifEmpty { source.MediaStreams },
)

internal const val HERO_POOL_TTL_MS = 30 * 60 * 1_000L
private const val HERO_EXPOSURE_LIMIT = 512
