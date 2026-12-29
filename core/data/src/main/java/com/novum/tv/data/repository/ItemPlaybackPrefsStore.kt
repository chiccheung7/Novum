package com.novum.tv.data.repository

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * 条目级播放偏好：用户在播放器抽屉里**手动**改过的
 * 字幕/音轨，以及详情页选定的版本，按条目记忆——下次播放同一作品直接
 * 恢复，优先级高于语言偏好（那只决定「从没改过」时的默认轨）。
 *
 * 轨道用「标题 + 语言」双字段定位而非索引：MediaStreams 顺序在会话间
 * 稳定（同一媒体文件），但跨版本/换线后索引不可靠，展示名才是稳定锚。
 *
 * 存储：单 JSON 文件 + Mutex 串行读改写；
 * 写失败静默（记忆丢了不伤功能，下次再记即可）。
 */
class ItemPlaybackPrefsStore(
    private val storeFile: File,
    /** 文件 IO 调度器；测试可注入测试调度器以便统一控制协程执行。 */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** 生产实例必须注入会话命名空间；null 仅保留独立存储的旧构造方式。 */
    private val namespaceProvider: (() -> String?)? = null,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {

    @Serializable
    data class TrackRef(
        val label: String,
        val language: String? = null,
        /**
         * 容器内原始 `Format.label`（空串 = 容器没给标题）；null = 旧版记录（只有展示名）。
         * 记忆恢复按它比对：展示名可能带「· 5.1」后缀或回退成语言本地名，与 Format.label 对不上。
         */
        val rawLabel: String? = null,
        /** 音轨声道数：区分同语言的「立体声 / 5.1」两条轨；字幕/未知为 null。 */
        val channels: Int? = null,
        /** Media3 format id distinguishes equal-language, unlabelled tracks in the same media source. */
        val formatId: String? = null,
        /** 详情页预选只适用于对应版本，播放器手动选择及旧记录保持条目级记忆。 */
        val sourceId: String? = null,
    )

    @Serializable
    data class ItemPrefs(
        val itemId: String,
        /** 手动选定的版本（MediaSource.Id）；null = 从未手动选过。 */
        val mediaSourceId: String? = null,
        /** 手动选定的字幕轨；null = 未手动改过（走语言偏好）。 */
        val subtitleTrack: TrackRef? = null,
        /** 手动选定的音轨；null = 未手动改过。 */
        val audioTrack: TrackRef? = null,
        /** 手动关闭过字幕（抽屉「关闭字幕」项）。 */
        val subtitleDisabled: Boolean = false,
        /** 手动选定的弹幕分集（dandanplay episodeId）；null = 走自动匹配。 */
        val danmuEpisodeId: String? = null,
        /** 弹幕时间偏移（毫秒，正=延后）；只记用户改过的值，0 不写。 */
        val danmuOffsetMs: Long = 0L,
        /** 本条目的片头结束位置（毫秒）；null = 未标记。 */
        val introEndMs: Long? = null,
        /** 本条目的片尾开始位置（毫秒）；null = 未标记。 */
        val outroStartMs: Long? = null,
        /** 仅按季存储用户选定的弹幕来源。不保存分集列表或弹幕内容。 */
        val danmuBangumiId: String? = null,
    )

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val stagingFile = File(storeFile.path + ".new")
    private var cache: MutableMap<String, ItemPrefs>? = null
    private var cacheIsAuthoritative = false
    private var cacheNeedsPersistence = false

    /** Capture before launching asynchronous work, so an old player cannot write to a new account. */
    class MarkerOwner internal constructor(internal val namespace: String?)

    class MarkerScope internal constructor(
        internal val legacyItemKey: String,
        internal val itemMarkerKey: String,
        internal val key: String,
        internal val id: String,
    )

    data class PlaybackMarkers(val introEndMs: Long? = null, val outroStartMs: Long? = null)

    fun markerOwner(): MarkerOwner? {
        val provider = namespaceProvider ?: return MarkerOwner(null)
        return provider()?.takeIf { it.isNotBlank() }?.let(::MarkerOwner)
    }

    /** Episodes share their series record; films and episodes without a series keep an item record. */
    fun markerScope(itemId: String, seriesId: String?, owner: MarkerOwner? = markerOwner()): MarkerScope? {
        owner ?: return null
        val series = seriesId?.takeIf { it.isNotBlank() }
        val id = series ?: itemId
        val account = owner.namespace?.let { "${it.length}:$it" } ?: "local"
        val legacyKey = owner.namespace?.let { "v2:$it:$itemId" } ?: itemId
        val key = "v3:markers:$account:${if (series != null) "series" else "item"}:${id.length}:$id"
        val itemKey = "v3:markers:$account:item:${itemId.length}:$itemId"
        return MarkerScope(legacyKey, itemKey, key, id)
    }

    /**
     * Migrate only the current item's old markers, and only before this scope has a record.
     * An explicitly cleared record remains present, preventing another episode's old marker
     * from restoring a value that the user already removed from the whole series.
     */
    suspend fun getMarkers(scope: MarkerScope): PlaybackMarkers? = mutex.withLock {
        val map = loadLocked() ?: return@withLock null
        val stored = map[scope.key]
        if (stored != null) return@withLock PlaybackMarkers(stored.introEndMs, stored.outroStartMs)
        val legacy = map[scope.itemMarkerKey] ?: map[scope.legacyItemKey]
            ?.takeIf { it.introEndMs != null || it.outroStartMs != null }
            ?: return@withLock null
        val migrated = ItemPrefs(itemId = scope.id, introEndMs = legacy.introEndMs, outroStartMs = legacy.outroStartMs)
        map[scope.key] = migrated
        cacheNeedsPersistence = true
        persistLocked(map)
        PlaybackMarkers(migrated.introEndMs, migrated.outroStartMs)
    }

    /** Merge one marker atomically; subtitle, audio and version preferences remain item scoped. */
    suspend fun updateMarker(scope: MarkerScope, positionMs: Long?, intro: Boolean) {
        mutex.withLock {
            val map = loadLocked() ?: return@withLock
            val old = map[scope.key] ?: (map[scope.itemMarkerKey] ?: map[scope.legacyItemKey])?.let {
                ItemPrefs(itemId = scope.id, introEndMs = it.introEndMs, outroStartMs = it.outroStartMs)
            } ?: ItemPrefs(itemId = scope.id)
            val value = positionMs?.coerceAtLeast(0L)
            val next = if (intro) old.copy(introEndMs = value) else old.copy(outroStartMs = value)
            if (map[scope.key] == next && cacheIsAuthoritative && !cacheNeedsPersistence) return@withLock
            map[scope.key] = next
            cacheNeedsPersistence = true
            persistLocked(map)
        }
    }

    class DanmuSeason internal constructor(internal val key: String, internal val seriesId: String)

    fun danmuSeason(seriesId: String?, season: Int?, owner: MarkerOwner?): DanmuSeason? {
        if (owner == null || seriesId.isNullOrBlank() || season == null || season <= 0) return null
        val account = owner.namespace?.let { "${it.length}:$it" } ?: "local"
        return DanmuSeason("v3:danmu:$account:${seriesId.length}:$seriesId:$season", seriesId)
    }

    suspend fun danmuSource(season: DanmuSeason): String? = mutex.withLock {
        loadLocked()?.get(season.key)?.danmuBangumiId
    }

    /** 同一笔写入同时记住本集选择和可复用的同季来源。恢复自动匹配时一并清除。 */
    suspend fun saveDanmuSelection(
        itemId: String, episodeId: String?, season: DanmuSeason?, bangumiId: String?, owner: MarkerOwner?,
    ) {
        owner ?: return
        val key = owner.namespace?.let { "v2:$it:$itemId" } ?: itemId
        mutex.withLock {
            val map = loadLocked() ?: return@withLock
            map[key] = (map[key] ?: ItemPrefs(itemId)).copy(danmuEpisodeId = episodeId)
            if (season != null) {
                if (bangumiId == null) map.remove(season.key)
                else map[season.key] = ItemPrefs(season.seriesId, danmuBangumiId = bangumiId)
            }
            cacheNeedsPersistence = true
            persistLocked(map)
        }
    }

    /** 读取指定账号的条目偏好。调用方可绑定原账号，无记录或读盘失败返回 null。 */
    suspend fun get(itemId: String, owner: MarkerOwner? = markerOwner()): ItemPrefs? {
        owner ?: return null
        val key = owner.namespace?.let { "v2:$it:$itemId" } ?: itemId
        return mutex.withLock { loadLocked()?.get(key) }
    }

    /** 自动更改字幕前须确认记忆可读；损坏恢复出的空表不等于用户从未选过字幕。 */
    suspend fun getForAutomaticSelection(itemId: String): Result<ItemPrefs?> {
        val key = storageKey(itemId) ?: return Result.failure(IOException("Playback preferences unavailable"))
        return mutex.withLock {
            val values = loadLocked()
            if (values == null || !cacheIsAuthoritative) {
                Result.failure(IOException("Playback preferences unavailable"))
            } else Result.success(values[key])
        }
    }

    /**
     * 合并写入：只改传入的字段，其余保持（版本/字幕/音轨互不覆盖）。
     *
     * 注意：null 表示「本次不改」，因此要**清空**某个已记忆字段必须显式置
     * `clearXxx = true`——否则「关闭字幕」后旧的字幕轨仍留在记忆里，
     * 下次开字幕会莫名跳回上次那条轨。
     */
    suspend fun update(
        itemId: String,
        mediaSourceId: String? = null,
        subtitleTrack: TrackRef? = null,
        audioTrack: TrackRef? = null,
        subtitleDisabled: Boolean? = null,
        danmuEpisodeId: String? = null,
        danmuOffsetMs: Long? = null,
        clearMediaSourceId: Boolean = false,
        clearSubtitleTrack: Boolean = false,
        clearAudioTrack: Boolean = false,
        clearDanmuEpisodeId: Boolean = false,
        introEndMs: Long? = null,
        outroStartMs: Long? = null,
        clearIntroEndMs: Boolean = false,
        clearOutroStartMs: Boolean = false,
        owner: MarkerOwner? = markerOwner(),
    ) {
        // 挂起等待锁或 IO 前固定账号，切会话不能把旧操作写进新账号。
        owner ?: return
        val key = owner.namespace?.let { "v2:$it:$itemId" } ?: itemId
        mutex.withLock {
            // 读盘失败就放弃本次写入：拿空表落盘会把文件里**其它条目**的记忆整片抹掉，
            // 用户下次播放会发现所有手动轨/版本记忆都没了。宁可这次不记。
            val map = loadLocked() ?: return@withLock
            val old = map[key] ?: ItemPrefs(itemId = itemId)
            val next = old.copy(
                mediaSourceId = if (clearMediaSourceId) null else mediaSourceId ?: old.mediaSourceId,
                subtitleTrack = if (clearSubtitleTrack) null else subtitleTrack ?: old.subtitleTrack,
                audioTrack = if (clearAudioTrack) null else audioTrack ?: old.audioTrack,
                subtitleDisabled = subtitleDisabled ?: old.subtitleDisabled,
                danmuEpisodeId = if (clearDanmuEpisodeId) null else danmuEpisodeId ?: old.danmuEpisodeId,
                danmuOffsetMs = danmuOffsetMs ?: old.danmuOffsetMs,
                introEndMs = if (clearIntroEndMs) null else introEndMs ?: old.introEndMs,
                outroStartMs = if (clearOutroStartMs) null else outroStartMs ?: old.outroStartMs,
            )
            if (map[key] == next && cacheIsAuthoritative && !cacheNeedsPersistence) return@withLock
            map[key] = next
            cacheNeedsPersistence = true
            persistLocked(map)
        }
    }

    private fun storageKey(itemId: String): String? {
        val provider = namespaceProvider ?: return itemId
        val namespace = provider()?.takeIf { it.isNotBlank() } ?: return null
        // 旧裸 itemId 无服务器/用户归属，保留但不向任何账号兜底或自动迁移。
        return "v2:$namespace:$itemId"
    }

    /**
     * 读取记忆表；**null = 本次读盘失败**（IO 异常）。
     *
     * 三种「读不出内容」要分开处理：
     * - 文件不存在 / 内容为空 → 正常空表（还没写过，或上次写被截断成空）；
     * - 内容损坏（JSON 解不开）→ 先把原文件另存为 `.corrupt`，再当空表继续：
     *   既留下现场，也不会让记忆永久失效写不进去；
     * - 真正读失败 → 返回 null，调用方放弃写入：拿空表落盘会把磁盘上**其它
     *   条目**的记忆整片抹掉，宁可这次不记（下次访问会重试读盘）。
     */
    private suspend fun loadLocked(): MutableMap<String, ItemPrefs>? {
        cache?.let { return it }
        var authoritative = true
        val loaded: Map<String, ItemPrefs> = withContext(ioDispatcher) {
            runCatching {
                // Only the atomically committed base is authoritative after process death.
                // A partial sibling must never replace it, including on the first write.
                stagingFile.delete()
                val text = try {
                    storeFile.readText(Charsets.UTF_8)
                } catch (missing: FileNotFoundException) {
                    if (storeFile.exists()) throw missing
                    return@runCatching emptyMap<String, ItemPrefs>()
                }
                if (text.isBlank()) {
                    authoritative = false
                    return@runCatching emptyMap<String, ItemPrefs>()
                }
                runCatching { json.decodeFromString<Map<String, ItemPrefs>>(text) }
                    .getOrElse {
                        authoritative = false
                        try {
                            storeFile.copyTo(File(storeFile.path + CORRUPT_SUFFIX), overwrite = true)
                        } catch (_: Exception) {
                            // The backup is best-effort; recovery still starts from an empty table.
                        }
                        emptyMap<String, ItemPrefs>()
                    }
            }.getOrNull()
        } ?: return null
        cacheIsAuthoritative = authoritative
        return loaded.toMutableMap().also { cache = it }
    }

    private suspend fun persistLocked(map: Map<String, ItemPrefs>) {
        val persisted = withContext(ioDispatcher) {
            runCatching {
                storeFile.parentFile?.mkdirs()
                val bytes = json.encodeToString(map).toByteArray(Charsets.UTF_8)
                try {
                    stagingFile.outputStream().use { output ->
                        output.write(bytes)
                        output.flush()
                        output.fd.sync()
                    }
                    // Same-directory atomic replacement; failures throw rather than merely log.
                    // Okio uses NIO where present and POSIX rename on Android API 24/25.
                    fileSystem.atomicMove(stagingFile.toOkioPath(), storeFile.toOkioPath())
                } finally {
                    stagingFile.delete()
                }
            }.isSuccess
        }
        if (persisted) {
            cacheIsAuthoritative = true
            cacheNeedsPersistence = false
        }
    }
}

/** 损坏文件的另存后缀（只留证据，不参与读取）。 */
private const val CORRUPT_SUFFIX = ".corrupt"
