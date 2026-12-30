package com.novum.tv.ui.screen.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import android.content.Context
import com.novum.tv.core.common.feedback.ToastSink
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.TrackSelectionMatcher
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.model.defaultPlaybackEpisode
import com.novum.tv.model.defaultPlaybackSeason
import com.novum.tv.model.preferredVersion
import com.novum.tv.navigation.DetailRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 详情页 UI 状态。
 *
 * @param detail 条目详情三态。
 * @param seasons 剧集的季列表；电影为空。
 * @param episodes 当前选中季的分集；电影为空。
 * @param selectedSeasonId 当前选中的季 id。
 * @param favoriteBusy 收藏请求进行中，用于禁用按钮防连点。
 * @param favoriteFailed 收藏失败需要页内提示一次（范式：错误不用 Toast，用内联提示）。
 * @param playedBusy 标为已看请求进行中。
 * @param playedFailed 标为已看失败需要页内提示一次。
 * @param episodesFailed 季/分集加载失败：剧集区给出内联重试入口，否则播放按钮会永久禁用且无处恢复。
 * @param episodesLoading 季/分集请求尚未完成，不能提前显示空季提示。
 */
data class DetailUiState(
    val detail: UiState<MediaDetail> = UiState.Loading,
    val seasons: List<Season> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val selectedSeasonId: String? = null,
    val favoriteBusy: Boolean = false,
    val favoriteFailed: Boolean = false,
    val playedBusy: Boolean = false,
    val playedFailed: Boolean = false,
    val episodesFailed: Boolean = false,
    val episodesLoading: Boolean = false,

    /**
     * 当前播放目标上次播放时的手动选择。
     *
     * 记忆键必须与播放层一致：播放器按**分集 id** 读取条目级偏好，详情页若
     * 写剧集 id，选过的版本在起播时永远不会生效。
     */
    val rememberedPrefs: ItemPlaybackPrefsStore.ItemPrefs? = null,
    /** 详情页只暂存本次改动，按播放时再合并到条目记忆。 */
    val preselection: DetailPreselection? = null,
    /**
     * 优先视频质量策略（设置页 `AppSettings.versionStrategy`，加
     * 「每次询问」档）：`ask` = 播放按钮 OK 时先弹版本选择；其余档由播放层按
     * 策略挑版本。空串 = 默认档。
     */
    val versionStrategy: String = "",
    val audioLanguage: String = defaultSettings.audioLanguage,
    val subtitleLanguage: String = defaultSettings.subtitleLanguage,
    val subtitleEnabledByDefault: Boolean = defaultSettings.subtitleEnabledByDefault,

    /**
     * 「当前集」id（默认定位）：ViewModel 按服务端 NextUp 给出——没看过
     * →第一集；看到一半→该集；追平后上新→新集。页面据此初始化信息块显示并
     * 把选集行滚动到该集。用户手动切季后清空（定位只服务进场），null = 无提示
     * （全部看完且无上新 / NextUp 失败），信息块回落剧集级。
     */
    val currentEpisodeId: String? = null,

    /**
     * 选集卡选中集 id（「点卡只切当前集」）：非 null 时播放/
     * 从头播放/已看三个图标与页面背景跟随该集。**不再切换标题与简介**——
     * 剧集详情页信息块恒为剧集内容，分集标题与简介在选集卡下方。
     * null = 未手动选中（图标按默认播放目标集渲染）。进入路径：分集卡获得焦点
     * （[DetailViewModel.focusEpisode]）或继续观看入口直达（路由 focusCurrentEpisode + NextUp
     * 锚点）；切季/整页重载清空。返回键直接退出详情页，不重置选中集。
     */
    val episodeContextId: String? = null,

    /**
     * 集级语境是否来自进场直达（继续观看入口）：true 时页面把首焦交给播放
     * 按钮；用户浏览到分集卡时（[DetailViewModel.focusEpisode]）后置 false——焦点留在卡上，
     * 焦点保持在分集卡上不被抢走。
     */
    val episodeContextFromEntry: Boolean = false,

    /**
     * 当前季的演职员；null = 未加载/该季无演职员数据，页面回落到剧集条目级
     * [MediaDetail.cast]。
     *
     * 剧集条目级 People 是全剧口径，分季换角/客串体现不出来；切季后按新季
     * 重新聚合，加载期间先回落剧集级，避免演职员行闪烁消失。
     */
    val seasonCast: List<CastMember>? = null,
    /** Wait for the selected season's credits before restoring a person-page return target. */
    val seasonCastLoading: Boolean = false,
) {

    /** 详情数据，非成功态为 null。 */
    val data: MediaDetail? get() = (detail as? UiState.Success)?.data

    /**
     * 播放目标条目 id。
     *
     * 电影直接播自身；剧集优先播「未看完且未开始」的第一集，其次第一集。
     * 没有可播内容时返回 null，界面禁用播放按钮。
     */
    val playTargetId: String?
        get() {
            val item = data ?: return null
            if (!item.isSeries) return item.id
            return episodes.defaultPlaybackEpisode()?.id
        }

    /** 默认播放目标分集（剧集时：第一个未看完的，其次第一集）；电影为 null。 */
    val playTargetEpisode: Episode?
        get() {
            val item = data ?: return null
            if (!item.isSeries) return null
            return episodes.defaultPlaybackEpisode()
        }

    /**
     * 「当前集」：手动选中的集优先 → 进场 NextUp 锚点 → 默认播放目标集。
     *
     * 锚点优先是已看标记稳定性的关键：剧级态把当前集标为已看后，若仍从
     * `episodes.firstOrNull { !it.played }` 实时推算，当前集会立刻跳到下一集，
     * 造成操作行图标/信息区"跳集"。锚点（[currentEpisodeId]）由进场 NextUp
     * 一次性确定、切季才清空，标记已看不会改它，故当前集保持稳定。
     * 每个状态快照只解析一次，copy 使用新分集与定位重新解析。
     */
    val currentEpisode: Episode? =
        episodeContextId?.let { id -> episodes.firstOrNull { it.id == id } }
            ?: currentEpisodeId?.let { id -> episodes.firstOrNull { it.id == id } }
            ?: playTargetEpisode

    /**
     * 全剧已看聚合（"已看 x/y 集"）。
     *
     * 采用「按有数据的季聚合」：只要至少一季同时给出 `episodeCount` 与
     * `unplayedCount`，就用这些季计数，已看 = 总 − 未看之和。缺字段的季
     * 不计入（既不编造分母，也不因个别季缺字段让整行消失）。
     *
     * 特别地：当所有季都缺 `unplayedCount`（Emby 常见——季列表默认不下发
     * 未看计数）但剧集条目自身给了 `UserData.UnplayedItemCount` 时，用条目的
     * 未看集数配合总集数兜底，保证这一行能显示真实进度。
     */
    val watchedEpisodeCount: Int?
        get() {
            val complete = seasons.filter { it.episodeCount != null && it.unplayedCount != null }
            if (complete.isNotEmpty()) {
                return complete.sumOf { (it.episodeCount ?: 0) - (it.unplayedCount ?: 0) }
                    .coerceAtLeast(0)
            }
            val total = totalEpisodeCount ?: return null
            val seriesUnplayed = data?.unplayedCount?.coerceAtMost(total) ?: return null
            return (total - seriesUnplayed).coerceAtLeast(0)
        }

    /**
     * 全剧总集数：与 [watchedEpisodeCount] 同源——只统计「计数完整」的季
     * （同时有 episodeCount 与 unplayedCount），保证分子分母口径一致；
     * 没有任何完整季时回落到剧集条目自身的 `childCount`。
     */
    val totalEpisodeCount: Int?
        get() {
            val complete = seasons.filter { it.episodeCount != null && it.unplayedCount != null }
            val fromSeasons = complete.mapNotNull { it.episodeCount }.sum()
            if (fromSeasons > 0) return fromSeasons
            return data?.childCount?.takeIf { it > 0 }
        }

    /** 当前分集的版本选项；电影则使用条目级选项。 */
    val currentVersions: List<MediaVersionOption>
        get() {
            val item = data ?: return emptyList()
            return if (item.isSeries) currentEpisode?.versions.orEmpty() else item.versions
        }

    private val currentPrefs: ItemPlaybackPrefsStore.ItemPrefs?
        get() = rememberedPrefs?.takeIf { it.itemId == (currentEpisode?.id ?: data?.id) }

    private val currentPreselection: DetailPreselection?
        get() = preselection?.takeIf { it.itemId == (currentEpisode?.id ?: data?.id) }

    val rememberedMediaSourceId: String?
        get() = currentPreselection?.mediaSourceId ?: currentPrefs?.mediaSourceId

    val currentVersion: MediaVersionOption?
        get() = currentVersions.preferredVersion(versionStrategy, rememberedMediaSourceId)

    /** 只在当前版本存在唯一匹配时恢复手选，失效的记录不妨碍使用最新设置。 */
    internal fun selectedTrackIndex(subtitle: Boolean): Int {
        val version = currentVersion ?: return if (subtitle) SUBTITLES_OFF else 0
        val pending = currentPreselection?.forVersion(version.sourceId)
        val prefs = currentPrefs
        val disabled = pending?.subtitleDisabled == true || (pending?.subtitleTrack == null && prefs?.subtitleDisabled == true)
        if (subtitle && disabled) return SUBTITLES_OFF
        val tracks = if (subtitle) version.subtitleTracks else version.audioTracks
        val ref = if (subtitle) pending?.subtitleTrack ?: prefs?.subtitleTrack
            else pending?.audioTrack ?: prefs?.audioTrack
        if (ref != null && (ref.sourceId == null || ref.sourceId == version.sourceId)) {
            TrackSelectionMatcher.uniqueIndex(tracks, ref)?.let { return it }
        }
        if (subtitle && !subtitleEnabledByDefault) return SUBTITLES_OFF
        val language = if (subtitle) subtitleLanguage else audioLanguage
        return TrackSelectionMatcher.preferredIndex(tracks, language, subtitle) ?: if (subtitle) SUBTITLES_OFF else 0
    }
}

private val defaultSettings = AppSettings()

/** 尚未播放的改动。关闭字幕和具体轨道都只在确认播放对应版本时才生效。 */
data class DetailPreselection(
    val itemId: String,
    val mediaSourceId: String? = null,
    val audioTrack: ItemPlaybackPrefsStore.TrackRef? = null,
    val subtitleTrack: ItemPlaybackPrefsStore.TrackRef? = null,
    val subtitleOffSourceId: String? = null,
) {
    fun forVersion(versionId: String?) = ItemPlaybackPrefsStore.ItemPrefs(
        itemId = itemId,
        mediaSourceId = mediaSourceId?.takeIf { it == versionId },
        audioTrack = audioTrack?.takeIf { it.sourceId == versionId },
        subtitleTrack = subtitleTrack?.takeIf { it.sourceId == versionId },
        subtitleDisabled = subtitleOffSourceId != null && subtitleOffSourceId == versionId,
    )
}

/**
 * 详情页 ViewModel。
 *
 * 加载策略：
 * 1. 先取条目详情并展示
 * 2. 若是剧集，再取季列表与 NextUp：默认季跟随正在看的那一集（季 id 优先、
 *    季序号兜底），加载该季分集与季级演职员
 * 3. 任一失败只影响对应区域，详情已展示时不会整页回退到错误态。
 *
 * @param repository 媒体库仓储。
 * @param toast 全局提示队列，收藏结果经它反馈。
 * @param settings 设置仓储：读「优先视频质量」策略（`ask` = 播放前弹版本选择）。
 * @param logger 日志门面（设置流失败留痕）。
 * @param appContext 应用上下文，仅用于取字符串资源。
 * @param savedStateHandle 路由参数载体，用于取 [DetailRoute.itemId]。
 */
@HiltViewModel
class DetailViewModel @Inject constructor(
    private val repository: MediaRepository,
    private val toast: ToastSink,
    private val settings: SettingsRepository,
    private val playbackPrefs: ItemPlaybackPrefsStore,
    private val logger: NovumLogger,
    @ApplicationContext private val appContext: Context,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /** 当前详情条目 id。 */
    val itemId: String = savedStateHandle.toRoute<DetailRoute>().itemId

    /** 继续观看入口直达集级语境（路由参数，仅进场定位用，见 [loadEpisodes]）。 */
    private val entryFocusCurrentEpisode: Boolean =
        savedStateHandle.toRoute<DetailRoute>().focusCurrentEpisode

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var seasonsJob: Job? = null
    private var refreshJob: Job? = null
    private var hasResumed = false
    private var confirmedFavoriteRevision = 0

    /** 分集加载任务：连续切季时取消旧请求，避免旧季结果覆盖新季。 */
    private var episodesJob: Job? = null
    private var episodesEpoch = 0
    /** A watch refresh can overtake an already pending request for the same season. */
    private var episodesRefreshEpoch = 0

    /** 季级演职员任务：与分集同步切换，旧季演员不能覆盖新季。 */
    private var seasonCastJob: Job? = null

    /** 版本记忆读取任务：播放目标变化时只保留最后一次结果。 */
    private var versionJob: Job? = null
    private var playbackPrefsRevision = 0
    private var episodeVersionsJob: Job? = null
    private var episodeVersionsId: String? = null
    private var episodeVersionsRevision = 0
    private var episodeFocusJob: Job? = null

    // 只在详情页存在期间保留，浏览其他版本后直接离开不会覆盖上次播放记录。
    private val pendingSelections = mutableMapOf<String, DetailPreselection>()

    init {
        load()
        // 设置变化只影响自动预选，不写入条目级播放记忆。
        viewModelScope.launch {
            // 设置流异常通过 catch 记录，失败时继续使用默认策略。
            settings.settings
                .catch { logger.w(TAG, "设置流读取失败，保留当前播放偏好", it) }
                .collect { snapshot ->
                    _state.update {
                        it.copy(
                            versionStrategy = snapshot.versionStrategy,
                            audioLanguage = snapshot.audioLanguage,
                            subtitleLanguage = snapshot.subtitleLanguage,
                            subtitleEnabledByDefault = snapshot.subtitleEnabledByDefault,
                        )
                    }
                }
        }
    }

    /** 与播放器共用电影或分集 id。读盘期间的新预选始终优先。 */
    private fun refreshPlaybackPrefs() {
        cancelEpisodeFocusWait()
        refreshEpisodeVersions()
        val targetId = _state.value.currentEpisode?.id ?: itemId
        val revision = ++playbackPrefsRevision
        versionJob?.cancel()
        _state.update { state ->
            state.copy(
                rememberedPrefs = state.rememberedPrefs?.takeIf { it.itemId == targetId },
                preselection = pendingSelections[targetId],
            )
        }
        versionJob = viewModelScope.launch {
            val stored = runCatchingSuspend { playbackPrefs.get(targetId) }.getOrNull()
            if (isActive && playbackPrefsRevision == revision) _state.update { state ->
                if ((state.currentEpisode?.id ?: itemId) == targetId) state.copy(rememberedPrefs = stored) else state
            }
        }
    }

    /** 部分服务端的分集列表不带资源。只补查停留的那一集，切集时丢弃旧请求。 */
    private fun refreshEpisodeVersions(): Job? {
        if (episodeFocusJob?.isActive == true) return null
        val episode = _state.value.currentEpisode?.takeIf { it.versions.isEmpty() }
        if (episode?.id == episodeVersionsId && episodeVersionsJob?.isActive == true) return episodeVersionsJob
        if (episode == null && episodeVersionsJob?.isActive != true) {
            episodeVersionsId = null
            episodeVersionsJob = null
            return null
        }
        val revision = ++episodeVersionsRevision
        episodeVersionsJob?.cancel()
        episodeVersionsId = episode?.id
        episodeVersionsJob = null
        if (episode == null) return null
        episodeVersionsJob = viewModelScope.launch {
            val options = runCatchingSuspend { repository.episodeVersions(episode.id).valueOrNull() }
                .onFailure { logger.w(TAG, "分集版本读取失败", it) }.getOrNull().orEmpty()
            if (!isActive || episodeVersionsRevision != revision || options.isEmpty()) return@launch
            _state.update { state ->
                if (state.currentEpisode?.id != episode.id || state.currentVersions.isNotEmpty()) state
                else state.copy(episodes = state.episodes.map {
                    if (it.id == episode.id) it.copy(versions = options) else it
                })
            }
        }
        return episodeVersionsJob
    }

    private fun cancelEpisodeFocusWait() {
        episodeFocusJob?.cancel()
        episodeFocusJob = null
    }

    private fun cancelEpisodeMetadataRequests() {
        cancelEpisodeFocusWait()
        playbackPrefsRevision++
        versionJob?.cancel()
        versionJob = null
        episodeVersionsRevision++
        episodeVersionsJob?.cancel()
        episodeVersionsJob = null
        episodeVersionsId = null
    }

    /** 确认当前集时立即补查，复用同集在途请求。null 表示确认目标已经失效。 */
    suspend fun awaitEpisodeVersions(episodeId: String): List<MediaVersionOption>? {
        if (_state.value.currentEpisode?.id != episodeId) return null
        val seasonRequest = episodesEpoch
        refreshPlaybackPrefs()
        val request = episodeVersionsJob
        val revision = episodeVersionsRevision
        request?.join()
        if (seasonRequest != episodesEpoch || revision != episodeVersionsRevision) return null
        return _state.value.currentEpisode?.takeIf { it.id == episodeId }?.versions
    }

    /** 浮层打开后默认分集可能变化，预选始终属于打开浮层时的目标。 */
    fun preselectVersion(targetId: String, sourceId: String) {
        changeSelection(targetId) { it.copy(mediaSourceId = sourceId) }
    }

    private fun changeSelection(
        targetId: String,
        change: (DetailPreselection) -> DetailPreselection,
    ) {
        val selection = change(pendingSelections[targetId] ?: DetailPreselection(targetId))
        pendingSelections[targetId] = selection
        if (targetId == (_state.value.currentEpisode?.id ?: itemId)) _state.update { it.copy(preselection = selection) }
    }

    fun preselectTrack(targetId: String, sourceId: String, subtitle: Boolean, option: MediaTrackOption?, disabled: Boolean) {
        val state = _state.value
        if (targetId != (state.currentEpisode?.id ?: itemId)) return
        val version = state.currentVersion?.takeIf { it.sourceId == sourceId } ?: return
        val tracks = if (subtitle) version.subtitleTracks else version.audioTracks
        if (disabled) {
            if (!subtitle || option != null) return
        } else if (option == null || option !in tracks) return
        val ref = option?.let {
            ItemPlaybackPrefsStore.TrackRef(it.label, it.language, it.rawLabel, it.channels, sourceId = sourceId)
        }
        if (ref != null && TrackSelectionMatcher.uniqueIndex(tracks, ref) == null) {
            toast.show(appContext.getString(R.string.detail_track_ambiguous))
            return
        }
        changeSelection(targetId) {
            if (subtitle) it.copy(subtitleTrack = ref, subtitleOffSourceId = sourceId.takeIf { disabled })
            else it.copy(audioTrack = ref)
        }
    }

    /** 点击播放时一次合并本次手选。先进入存储锁队列，播放器随后读取的就是这次选择。 */
    fun commitPlaybackSelection(targetId: String): String? {
        val pending = pendingSelections.remove(targetId) ?: return null
        val state = _state.value
        val isCurrent = targetId == (state.currentEpisode?.id ?: itemId)
        val sourceId = if (isCurrent && state.currentVersions.isNotEmpty()) state.currentVersion?.sourceId else pending.mediaSourceId
        val selection = pending.forVersion(sourceId)
        val chosenVersion = selection.mediaSourceId
        val disabled = when {
            selection.subtitleDisabled -> true
            selection.subtitleTrack != null -> false
            else -> null
        }
        if (chosenVersion == null && selection.audioTrack == null && disabled == null) return null
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingSuspend {
                playbackPrefs.update(
                    itemId = targetId,
                    mediaSourceId = chosenVersion,
                    audioTrack = selection.audioTrack,
                    subtitleTrack = selection.subtitleTrack,
                    subtitleDisabled = disabled,
                    clearSubtitleTrack = selection.subtitleDisabled,
                )
            }.onFailure { logger.w(TAG, "播放选择写入失败", it) }
        }
        return chosenVersion
    }

    /** 首次加载或错误态重试。 */
    fun load() {
        loadJob?.cancel()
        seasonsJob?.cancel()
        refreshJob?.cancel()
        episodesJob?.cancel()
        seasonCastJob?.cancel()
        cancelEpisodeMetadataRequests()
        loadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    detail = UiState.Loading,
                    seasons = emptyList(),
                    episodes = emptyList(),
                    selectedSeasonId = null,
                    currentEpisodeId = null,
                    seasonCast = null,
                    seasonCastLoading = false,
                    rememberedPrefs = null,
                    preselection = null,
                    episodesFailed = false,
                    episodesLoading = false,
                    // 整页重载回剧级态：集级语境指向的分集随重载失效
                    episodeContextId = null,
                    episodeContextFromEntry = false,
                )
            }
            val result = repository.detail(itemId)
            if (!isActive) return@launch
            when (result) {
                is NovumResult.Success -> {
                    _state.update { it.copy(detail = UiState.Success(result.value)) }
                    if (result.value.isSeries) {
                        launchSeasons()
                    } else {
                        // 电影没有分集链路，详情到达即可按条目 id 读版本记忆
                        refreshPlaybackPrefs()
                    }
                }

                is NovumResult.Failure -> {
                    _state.update { it.copy(detail = UiState.Error(result.error)) }
                }
            }
        }
    }

    /** 首次 RESUME 已由 init 加载，离开详情再返回时静默同步观看和收藏状态。 */
    fun onResume() {
        if (hasResumed) {
            // 播放中可能换过版本或轨道，无需等待远端进度刷新。
            refreshPlaybackPrefs()
            refreshWatchState()
        }
        hasResumed = true
    }

    /** 保留页面与选季、选集，返回时也同步从演职员作品页等入口修改的收藏。 */
    fun refreshWatchState(syncFavorite: Boolean = true) {
        val snapshot = _state.value
        val data = snapshot.data ?: return
        if (snapshot.playedBusy) return
        val seasonId = snapshot.selectedSeasonId
        val episodeRequest = episodesEpoch
        val favoriteRevision = confirmedFavoriteRevision
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            // 三个响应独立合并。分集进度不必等剧集或季统计，慢响应也不能写回已切走的季。
            if (data.isSeries) {
                launch summary@{
                    val seasons = repository.seasons(itemId).valueOrNull() ?: return@summary
                    ensureActive()
                    _state.update { it.copy(seasons = seasons) }
                }
                if (seasonId != null) launch { refreshEpisodes(seasonId, episodeRequest) }
            }
            val watch = repository.watchState(itemId).valueOrNull() ?: return@launch
            ensureActive()
            _state.update { current ->
                val currentData = current.data ?: return@update current
                val keepFavorite = !syncFavorite || current.favoriteBusy || favoriteRevision != confirmedFavoriteRevision
                current.copy(detail = UiState.Success(currentData.copy(
                    isFavorite = if (keepFavorite) currentData.isFavorite else watch.isFavorite ?: currentData.isFavorite,
                    played = watch.played,
                    resumePositionMs = watch.resumePositionMs,
                    unplayedCount = watch.unplayedCount,
                    childCount = watch.childCount,
                )))
            }
        }
    }

    private suspend fun refreshEpisodes(seasonId: String, episodeRequest: Int) {
        val episodes = repository.episodes(itemId, seasonId).valueOrNull() ?: return
        currentCoroutineContext().ensureActive()
        val before = _state.value
        if (before.selectedSeasonId != seasonId || episodesEpoch != episodeRequest) return
        episodesRefreshEpoch++
        // 长季只索引一次已补查的版本，避免每集逐一遍历旧列表。
        val cached = before.episodes.associateBy { it.id }
        val merged = episodes.map { episode ->
            val versions = cached[episode.id]?.versions
            if (episode.versions.isEmpty() && !versions.isNullOrEmpty()) episode.copy(versions = versions) else episode
        }
        _state.update { it.copy(episodes = merged, episodesFailed = false, episodesLoading = false) }
        if (before.currentEpisode?.id != _state.value.currentEpisode?.id) refreshPlaybackPrefs() else refreshEpisodeVersions()
    }

    private fun launchSeasons() {
        seasonsJob?.cancel()
        _state.update { it.copy(episodesLoading = true) }
        seasonsJob = viewModelScope.launch { loadSeasons() }
    }

    /** 取消旧分集请求后再加载：连续切季只保留最后一次的结果。 */
    private fun launchEpisodes(seasonId: String, nextUpHint: Episode? = null) {
        episodesEpoch++
        cancelEpisodeMetadataRequests()
        episodesJob?.cancel()
        _state.update { it.copy(episodesLoading = true) }
        episodesJob = viewModelScope.launch { loadEpisodes(seasonId, nextUpHint) }
    }

    /**
     * 加载某季演职员并写回。
     *
     * 失败或空结果保持 null（页面回落剧集级演职员）；只在目标季仍是当前
     * 选中季时写回，避免已取消请求的迟到结果覆盖新季。
     */
    private fun launchSeasonCast(seasonId: String) {
        seasonCastJob?.cancel()
        _state.update { it.copy(seasonCastLoading = true) }
        seasonCastJob = viewModelScope.launch {
            val cast = when (val result = repository.seasonCast(itemId, seasonId)) {
                is NovumResult.Success -> result.value.ifEmpty { null }
                is NovumResult.Failure -> null
            }
            if (isActive && _state.value.selectedSeasonId == seasonId) {
                _state.update { it.copy(seasonCast = cast, seasonCastLoading = false) }
            }
        }
    }

    /**
     * 切换季。
     *
     * @param seasonId 目标季 id。
     */
    fun selectSeason(seasonId: String) {
        if (_state.value.selectedSeasonId == seasonId) return
        cancelEpisodeMetadataRequests()
        savedStateHandle[SELECTED_SEASON_KEY] = seasonId
        // 手动切季清空当前集定位——它只服务进场，换季后由切季首焦
        // （第一未看集）接管，旧季的集 id 留着会让信息块指向已不存在的卡
        _state.update {
            it.copy(
                selectedSeasonId = seasonId,
                rememberedPrefs = null,
                preselection = null,
                episodes = emptyList(),
                // 先回落剧集级演职员，季级数据到达后再替换，避免出现空行
                seasonCast = null,
                episodesFailed = false,
                currentEpisodeId = null,
                // 集级语境只可能指向旧季分集，一并清空回剧级态
                episodeContextId = null,
                episodeContextFromEntry = false,
            )
        }
        launchEpisodes(seasonId)
        launchSeasonCast(seasonId)
    }

    /** 方向键浏览立即更新操作目标，停稳后才读取该集的偏好和缺失版本。 */
    fun focusEpisode(episodeId: String) {
        val state = _state.value
        if (state.episodes.none { it.id == episodeId }) return
        if (state.episodeContextId == episodeId && !state.episodeContextFromEntry) return
        cancelEpisodeMetadataRequests()
        _state.update {
            it.copy(episodeContextId = episodeId, episodeContextFromEntry = false,
                rememberedPrefs = it.rememberedPrefs?.takeIf { prefs -> prefs.itemId == episodeId },
                preselection = pendingSelections[episodeId])
        }
        episodeFocusJob = viewModelScope.launch {
            delay(EPISODE_FOCUS_SETTLE_MS)
            if (_state.value.currentEpisode?.id != episodeId) return@launch
            episodeFocusJob = null
            refreshPlaybackPrefs()
        }
    }

    /** 用户确认立即选择并加载，快速 OK 不等待焦点预览计时。 */
    fun selectEpisode(episodeId: String) {
        if (_state.value.episodes.none { it.id == episodeId }) return
        if (_state.value.currentEpisode?.id != episodeId) cancelEpisodeMetadataRequests()
        _state.update {
            it.copy(episodeContextId = episodeId, episodeContextFromEntry = false)
        }
        // 播放目标换成这一集：版本高亮要跟着换（每集可各自记忆不同版本）
        refreshPlaybackPrefs()
    }

    /** 显式清空当前集选中，操作目标回落默认播放集；页面返回不调用此操作。 */
    fun clearEpisodeContext() {
        _state.update {
            it.copy(episodeContextId = null, episodeContextFromEntry = false)
        }
        refreshPlaybackPrefs()
    }

    /**
     * 剧集区内联重试：季列表失败重拉整条链，仅分集失败只重拉当前季。
     */
    fun retryEpisodes() {
        val snapshot = _state.value
        if (snapshot.data?.isSeries != true || snapshot.episodesLoading) return
        _state.update { it.copy(episodesFailed = false, episodesLoading = true) }
        val seasonId = snapshot.selectedSeasonId
        // A background watch refresh may have repopulated seasons without resolving the
        // original failed season selection. Retry the selection as well in that case.
        if (seasonId == null || snapshot.seasons.none { it.id == seasonId }) {
            launchSeasons()
        } else {
            launchEpisodes(seasonId)
            // 分集重试顺带重拉季级演职员：上次静默失败时这里可恢复
            launchSeasonCast(seasonId)
        }
    }

    /** 收藏失败提示已被消费，避免重组后重复显示。 */
    fun consumeFavoriteFailure() {
        _state.update { it.copy(favoriteFailed = false) }
    }

    /** 标为已看失败提示已被消费，避免重组后重复显示。 */
    fun consumePlayedFailure() {
        _state.update { it.copy(playedFailed = false) }
    }

    /**
     * 整季批量标记：对本季各集分别发起请求，遇错误时报告部分失败。
     *
     * 只打**本季的分集**，绝不打剧集（series）本身——`PlayedItems` 对 series 会
     * 服务端级联全部季。剧集本身的已看/续播
     * 态标记完成后重拉详情，由服务端按全部季聚合（标完本季全剧看完时 series.Played
     * 自然翻 true），失败保持本季乐观态、下次进页刷新。
     *
     * @param played true 整季标为已看，false 整季标为未看。
     */
    fun markSeasonPlayed(played: Boolean) {
        val episodes = _state.value.episodes
        if (episodes.isEmpty() || _state.value.playedBusy) return
        // Episode season numbers can be absent (and mapped to 1) by a gateway.
        // Bind the operation to the selected season before the user can switch it.
        val seasonId = _state.value.selectedSeasonId ?: episodes.firstOrNull()?.seasonId
        refreshJob?.cancel()
        viewModelScope.launch {
            _state.update { it.copy(playedBusy = true, playedFailed = false) }
            val failed = mutableSetOf<String>()
            val succeeded = mutableSetOf<String>()
            var unauthorized = false
            // 最多只创建六个协程。取下一集和合并结果都在 Main 上，仓储内部切到 IO。
            val pending = episodes.iterator()
            coroutineScope {
                repeat(minOf(6, episodes.size)) {
                    launch {
                        while (!unauthorized && pending.hasNext()) {
                            val episode = pending.next()
                            if (episode.played == played && episode.progressMs == 0L) continue
                            when (val result = repository.setPlayedAndResetProgress(episode.id, played)) {
                                is NovumResult.Success -> succeeded += episode.id
                                is NovumResult.Failure -> {
                                    failed += episode.id
                                    if (result.error is NovumError.Unauthorized) unauthorized = true
                                }
                            }
                        }
                    }
                }
            }
            if (unauthorized) {
                _state.update { it.copy(playedBusy = false, playedFailed = true) }
                return@launch
            }
            // 标记和清零是两次写入。整季只补查一次，仅核对失败项，保留已确认的成功项。
            val verified = if (failed.isNotEmpty() && seasonId != null) {
                repository.episodes(itemId, seasonId).valueOrNull().orEmpty()
                    .filter { it.id in failed }.associateBy { it.id }
            } else {
                emptyMap()
            }
            fun reconcile(ep: Episode): Episode {
                if (ep.id in succeeded) return ep.copy(played = played, progressMs = 0L)
                val fresh = verified[ep.id] ?: return ep
                return ep.copy(played = fresh.played, progressMs = fresh.progressMs)
            }
            val newUnplayed = episodes.count { ep ->
                if (ep.id in succeeded) !played else !(verified[ep.id]?.played ?: ep.played)
            }
            fun applyResult(current: DetailUiState, detail: UiState<MediaDetail>): DetailUiState {
                val seasonIndex = episodes.firstOrNull()?.seasonIndex
                val seasons = if (seasonId == null && seasonIndex == null) {
                    current.seasons
                } else {
                    current.seasons.map { s ->
                        val matches = if (seasonId != null) s.id == seasonId else s.index == seasonIndex
                        if (matches) s.copy(unplayedCount = newUnplayed) else s
                    }
                }
                return current.copy(
                    playedBusy = false,
                    episodes = current.episodes.map(::reconcile),
                    seasons = seasons,
                    detail = detail,
                )
            }
            // 剧集级态不本地猜（只标了本季）：获取服务端聚合的观看状态
            when (val fresh = repository.watchState(itemId)) {
                is NovumResult.Success -> _state.update { current ->
                    val data = current.data
                    if (data == null) {
                        current.copy(playedBusy = false)
                    } else {
                        // 只合并观看字段：请求期间可能已经完成收藏操作，不能用旧快照覆盖。
                        applyResult(
                            current,
                            UiState.Success(
                                data.copy(
                                    played = fresh.value.played,
                                    unplayedCount = fresh.value.unplayedCount,
                                    resumePositionMs = fresh.value.resumePositionMs,
                                ),
                            ),
                        )
                    }
                }

                else -> _state.update { current ->
                    // 拉取失败：保持本季乐观态与既有剧集级态（下次进页自然刷新）
                    applyResult(current, current.detail)
                }
            }
            toast.show(
                appContext.getString(
                    when {
                        failed.isNotEmpty() -> R.string.toast_mark_season_partial
                        played -> R.string.toast_mark_season_watched
                        else -> R.string.toast_mark_season_unwatched
                    },
                    failed.size,
                ),
            )
        }
    }

    /** 收藏 / 取消收藏，成功经全局 Toast 反馈，失败走页内联。 */
    fun toggleFavorite() {
        val item = _state.value.data ?: return
        if (_state.value.favoriteBusy) return
        val target = item.isFavorite != true
        _state.update { it.copy(favoriteBusy = true, favoriteFailed = false) }
        viewModelScope.launch {
            when (val result = repository.setFavorite(item.id, target)) {
                is NovumResult.Success -> {
                    confirmedFavoriteRevision++
                    _state.update { current ->
                        val data = current.data
                        current.copy(
                            favoriteBusy = false,
                            detail = if (data == null) {
                                current.detail
                            } else {
                                UiState.Success(data.copy(isFavorite = result.value))
                            },
                        )
                    }
                    toast.show(
                        appContext.getString(
                            if (result.value) R.string.toast_favorite_added else R.string.toast_favorite_removed,
                        ),
                    )
                }

                is NovumResult.Failure -> {
                    // 错误走页内联提示，不占用 Toast
                    _state.update { it.copy(favoriteBusy = false, favoriteFailed = true) }
                }
            }
        }
    }

    /**
     * 切换已看/未看（支持单集）。
     *
     * @param episodeId 非空 = 标记该集（焦点在选集卡时）；null = 标记整个条目
     *   （电影或焦点不在分集上）。
     */
    fun togglePlayed(episodeId: String? = null) {
        val item = _state.value.data ?: return
        if (_state.value.playedBusy) return
        // 剧集没有「整个条目」级标记，避免更新整部剧的所有季；选集未加载完时不动作。
        if (episodeId == null && item.isSeries) return
        // 目标集不存在（剧集分集尚未到达/已失效）时静默不动作，避免打错 id。
        val targetEpisode = episodeId?.let { id ->
            _state.value.episodes.firstOrNull { it.id == id } ?: return
        }
        val targetSeasonId = _state.value.selectedSeasonId ?: targetEpisode?.seasonId
        // 目标状态：单集看该集当前状态，否则看条目状态
        val currentPlayed = targetEpisode?.played ?: item.played
        val targetId = episodeId ?: item.id
        val target = !currentPlayed
        refreshJob?.cancel()
        viewModelScope.launch {
            _state.update { it.copy(playedBusy = true, playedFailed = false) }
            when (val result = repository.setPlayedAndResetProgress(targetId, target)) {
                is NovumResult.Success -> {
                    _state.update { current ->
                        if (targetEpisode != null) {
                            // 单集：更新该集，并同步其所在季的未看计数——
                            // 否则「已看 x/y 集」在标记后不变（剧集已看标记的核心 bug）。
                            current.copy(
                                // 剧集聚合也属于本次标记，完成前不能放行新标记。
                                playedBusy = item.isSeries,
                                episodes = current.episodes.map { ep ->
                                    if (ep.id == episodeId) {
                                        ep.copy(
                                            played = result.value,
                                            // 手动已看/未看都清除续播点，与服务端和整季操作一致。
                                            progressMs = 0L,
                                        )
                                    } else {
                                        ep
                                    }
                                },
                                seasons = if (result.value != targetEpisode.played) {
                                    adjustSeasonUnplayed(
                                        current.seasons,
                                        targetSeasonId,
                                        targetEpisode.seasonIndex,
                                        if (result.value) -1 else 1,
                                    )
                                } else {
                                    current.seasons
                                },
                            )
                        } else {
                            val data = current.data
                            current.copy(
                                playedBusy = false,
                                detail = if (data == null) {
                                    current.detail
                                } else {
                                    UiState.Success(
                                        data.copy(
                                            played = result.value,
                                            // 已看 = 进度清零：播放按钮切「播放」，从头播放消失
                                            resumePositionMs = 0L,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    // 剧集单集标记：同步服务端聚合的已看态与未看计数，保留其它本地状态。
                    if (item.isSeries && targetEpisode != null) {
                        refreshSeriesWatchState()
                        _state.update { it.copy(playedBusy = false) }
                    }
                    toast.show(
                        appContext.getString(
                            if (result.value) R.string.detail_played_toast else R.string.detail_unplayed_toast,
                        ),
                    )
                }

                is NovumResult.Failure -> {
                    _state.update { it.copy(playedBusy = false, playedFailed = true) }
                    // 即使进度清零失败，服务器也可能已接受观看标记。
                    if (result.error !is NovumError.Unauthorized) refreshWatchState(syncFavorite = false)
                }
            }
        }
    }

    /**
     * 把服务端聚合的剧集级观看状态写回当前详情。
     *
     * 单集标记后 series.Played 由服务端按全部季聚合（本季全看完不一定翻
     * true，要看所有季），客户端不本地猜；拉取失败则保持现状，下次进页刷新。
     */
    private suspend fun refreshSeriesWatchState() {
        when (val fresh = repository.watchState(itemId)) {
            is NovumResult.Success -> _state.update { current ->
                val data = current.data
                if (data == null) {
                    current
                } else {
                    current.copy(
                        detail = UiState.Success(
                            data.copy(
                                played = fresh.value.played,
                                unplayedCount = fresh.value.unplayedCount,
                                resumePositionMs = fresh.value.resumePositionMs,
                            ),
                        ),
                    )
                }
            }
            else -> Unit
        }
    }

    /**
     * 增量调整某季的未看计数（单集标记用），clamp 到 [0, episodeCount]。
     *
     * 服务端不在标记响应里回传季计数，重拉季列表又太重；本地按 ±1 维护，
     * 与「本季未看」角标、"已看 x/y 集"聚合保持即时一致。缺字段的季不动。
     */
    private fun adjustSeasonUnplayed(
        seasons: List<Season>,
        seasonId: String?,
        seasonIndex: Int,
        delta: Int,
    ): List<Season> =
        seasons.map { season ->
            val unplayed = season.unplayedCount
            val matches = if (seasonId != null) season.id == seasonId else season.index == seasonIndex
            if (matches && unplayed != null) {
                val max = season.episodeCount ?: Int.MAX_VALUE
                season.copy(unplayedCount = (unplayed + delta).coerceIn(0, max))
            } else {
                season
            }
        }

    private suspend fun loadSeasons() {
        // 与季列表并行取该剧集的 NextUp 提示——它天然覆盖三种默认定位
        // （没看过→第一集；看到一半→该集；追平后上新→新集）。失败/为空按无
        // 提示处理，默认季与页面回落到原有逻辑，不因单点查询失败而变样。
        coroutineScope {
            val hintDeferred = async { repository.seriesNextUp(itemId) }
            val result = repository.seasons(itemId)
            ensureActive()
            when (result) {
                is NovumResult.Success -> {
                    val hint = when (val r = hintDeferred.await()) {
                        is NovumResult.Success -> r.value
                        is NovumResult.Failure -> null
                    }
                    ensureActive()
                    val seasons = result.value
                    // 默认季：优先 NextUp 集所在季（用户需求「进入
                    // 详情页显示当前集/新一集的状态」）。先按 **季 id** 匹配——
                    // 部分网关不下发分集季序号（ParentIndexNumber 缺失时会被
                    // 兜底成 1），按序号会错误落到第一季；再按序号，最后按
                    // 「还有未看的季」/第一常规季（特别篇 index 0 不当默认）
                    val restoredSeason = savedStateHandle.get<String>(SELECTED_SEASON_KEY)
                        ?.let { id -> seasons.firstOrNull { it.id == id } }
                    val default = restoredSeason ?: hint?.let { h ->
                        seasons.firstOrNull { it.id == h.seasonId }
                            ?: seasons.firstOrNull { it.index == h.seasonIndex }
                    }
                        ?: seasons.defaultPlaybackSeason()
                    if (restoredSeason == null) savedStateHandle.remove<String>(SELECTED_SEASON_KEY)
                    _state.update {
                        it.copy(seasons = seasons, selectedSeasonId = default?.id, episodesLoading = default != null)
                    }
                    if (default != null) {
                        launchEpisodes(default.id, nextUpHint = hint)
                        launchSeasonCast(default.id)
                    }
                }

                is NovumResult.Failure -> {
                    hintDeferred.cancel()
                    // 季列表失败不覆盖详情，但必须标记失败：episodes 为空会让播放按钮禁用，
                    // 界面靠 episodesFailed 提供内联重试，否则用户只能退出重进
                    _state.update { it.copy(seasons = emptyList(), episodesFailed = true, episodesLoading = false) }
                }
            }
        }
    }

    private suspend fun loadEpisodes(seasonId: String, nextUpHint: Episode? = null) {
        val refreshEpoch = episodesRefreshEpoch
        val response = repository.episodes(seriesId = itemId, seasonId = seasonId)
        currentCoroutineContext().ensureActive()
        if (_state.value.selectedSeasonId != seasonId) return
        // Keep a newer resume refresh, but still apply this request's NextUp
        // anchor against its episodes. Both success and failure can arrive late.
        val result = if (refreshEpoch != episodesRefreshEpoch) {
            NovumResult.Success(_state.value.episodes)
        } else response
        when (result) {
            is NovumResult.Success -> {
                val previousTargetId = _state.value.currentEpisode?.id ?: itemId
                _state.update {
                    // 提示集就在本季 → 记为「当前集」，页面据此初始化信息块
                    // 并把选集行滚动到该集；提示集不在（NextUp 陈旧/跨季竞态）则不设。
                    // 无提示的重试路径保留既有定位不动。
                    val anchor = nextUpHint
                        ?.takeIf { h -> result.value.any { it.id == h.id } }
                        ?.id
                    val keepCurrent = nextUpHint == null
                    // 继续观看入口直达：进场有锚点即直接落集级
                    // 语境，fromEntry 标记让页面把首焦交给播放按钮；无锚点静默
                    // 回落剧级态
                    // 首次请求晚于静默刷新时，用户可能已经手动选集。
                    val entryContext = if (entryFocusCurrentEpisode && it.episodeContextId == null) anchor else null
                    it.copy(
                        episodes = result.value,
                        episodesFailed = false,
                        episodesLoading = false,
                        currentEpisodeId = if (keepCurrent) it.currentEpisodeId else anchor,
                        episodeContextId = entryContext ?: it.episodeContextId,
                        episodeContextFromEntry = entryContext != null,
                    )
                }
                // A late initial list can follow a watch refresh that already enabled
                // browsing. Preserve that card's pending focus wait when it is still current.
                val targetId = _state.value.currentEpisode?.id ?: itemId
                if (episodeFocusJob?.isActive != true || previousTargetId != targetId) {
                    refreshPlaybackPrefs()
                }
            }

            is NovumResult.Failure -> _state.update {
                it.copy(episodes = emptyList(), episodesFailed = true, episodesLoading = false)
            }
        }
    }
}

/** 日志标签（设置流失败留痕）。 */
private const val TAG = "DetailVM"
private const val SELECTED_SEASON_KEY = "detailSelectedSeason"
internal const val EPISODE_FOCUS_SETTLE_MS = 450L
