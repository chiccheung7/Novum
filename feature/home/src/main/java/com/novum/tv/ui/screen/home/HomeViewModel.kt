package com.novum.tv.ui.screen.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.ProgressiveHomeFeed
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import com.novum.tv.model.defaultPlaybackEpisode
import com.novum.tv.model.defaultPlaybackSeason
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 首页 ViewModel。
 *
 * 首次加载优先显示首屏，静默刷新先更新续播行，分库到齐后再替换完整首页。
 * 成功但整页无内容时展示空态，失败时展示错误与重试入口。
 *
 * 首页收藏以服务器确认结果为准。
 *
 * @param repository 媒体库仓储。
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: MediaRepository,
    private val authRepository: AuthRepository,
) : ViewModel() {
    private val _feed = MutableStateFlow<UiState<HomeFeed>>(UiState.Loading)
    val feed: StateFlow<UiState<HomeFeed>> = _feed.asStateFlow()

    /**
     * 首焦重锚版本号（刷新后首焦副作用重跑，把焦点拽回 Hero）：
     * 首次加载或显式重试成功后递增；静默刷新不移动用户焦点。
     */
    private val _focusEpoch = MutableStateFlow(0)
    val focusEpoch: StateFlow<Int> = _focusEpoch.asStateFlow()

    private val _reauthenticating = MutableStateFlow(false)
    val reauthenticating: StateFlow<Boolean> = _reauthenticating.asStateFlow()

    private val _reauthenticationError = MutableStateFlow<NovumError?>(null)
    val reauthenticationError: StateFlow<NovumError?> = _reauthenticationError.asStateFlow()

    private var feedJob: Job? = null
    private var feedRequest = 0
    private var hasResumed = false
    private enum class PreviewState { NONE, VISIBLE, REFRESH_PENDING }
    private var previewState = PreviewState.NONE
    private val pendingFavorites = mutableSetOf<String>()
    private val favoritesDuringRefresh = mutableMapOf<String, Boolean>()
    private val favoriteResults = Channel<NovumResult<Boolean>>(Channel.BUFFERED)
    val favoriteFeedback = favoriteResults.receiveAsFlow()
    private var heroPlaybackJob: Job? = null
    private var heroPlaybackEntryId: String? = null

    private val _heroPlaybackError = MutableStateFlow<NovumError?>(null)
    val heroPlaybackError: StateFlow<NovumError?> = _heroPlaybackError.asStateFlow()

    init {
        load()
    }

    /** 首次加载或错误态重试。 */
    fun load() {
        requestFeed(silent = false)
    }

    /** 初次进入已有初始化请求。从详情页重新创建组合时，仍由原首页 ViewModel 识别返回。 */
    fun onResumed() {
        if (hasResumed) refresh() else hasResumed = true
    }

    /**
     * 回到首页时的静默刷新：向服务器确认「继续观看」
     * 列等区块的现况——在详情页标为已看/收藏后，回到首页要立刻反映。
     *
     * 刷新期间不进 Loading 态。预览先更新续播，后续请求失败时保留已更新的续播与上次完整目录。
     * 会话失效时清除受保护内容并显示重新登录入口。
     * 仅在已有成功数据时执行——首载与错误态重试走 [load]。
     *
     * 静默刷新不递增 [focusEpoch]，避免网络请求完成时把焦点从用户当前所在位置移走。
     * 回到首页时由页面重新组合触发初始焦点逻辑，和数据刷新解耦。
     */
    fun refresh() {
        if (_feed.value !is UiState.Success) return
        // 首屏已经可以进详情，分库请求却可能还在进行。等完整结果落地后只刷新一次。
        if (previewState != PreviewState.NONE) {
            previewState = PreviewState.REFRESH_PENDING
            return
        }
        requestFeed(silent = true)
    }

    suspend fun resumeLogo(entry: HomeEntry): String? =
        runCatchingSuspend { repository.resumeLogo(entry) }.getOrNull()?.takeIf(String::isNotBlank)

    /** A repeated D-pad confirmation must not submit a second change while the first is pending. */
    fun toggleFavorite(entry: HomeEntry, onConfirmed: (Boolean) -> Unit = {}) {
        val feed = (_feed.value as? UiState.Success)?.data ?: return
        // A quiet refresh may have replaced the pool while the focused button still owns this title.
        val current = feed.hero.find { it.id == entry.id } ?: entry
        if (entry.isFavorite != current.isFavorite || !pendingFavorites.add(entry.id)) return
        viewModelScope.launch {
            try {
                val result = repository.setFavorite(entry.id, !current.isFavorite)
                if (result is NovumResult.Success) {
                    if (feedJob?.isActive == true) favoritesDuringRefresh[entry.id] = result.value
                    _feed.update { state ->
                        if (state is UiState.Success) UiState.Success(state.data.withFavorites(mapOf(entry.id to result.value)))
                        else state
                    }
                    onConfirmed(result.value)
                }
                favoriteResults.send(result)
            } finally {
                pendingFavorites.remove(entry.id)
            }
        }
    }

    private fun HomeFeed.withFavorites(changes: Map<String, Boolean>): HomeFeed {
        if (changes.isEmpty()) return this
        fun HomeEntry.updated() = changes[id]?.let { copy(isFavorite = it) } ?: this
        return copy(
            hero = hero.map { it.updated() },
            resume = resume?.let { row -> row.copy(items = row.items.map { it.updated() }) },
            nextUp = nextUp?.let { row -> row.copy(items = row.items.map { it.updated() }) },
            latest = latest.map { row -> row.copy(items = row.items.map { it.updated() }) },
        )
    }

    /** 部分标志由分库结果补齐。同一张卡的预览先沿用已显示的标志，完整结果再统一替换。 */
    private fun HomeRow.keepVisibleLogos(previous: HomeRow?): HomeRow {
        if (previous == null || this == previous) return this
        val displayed = previous.items.associateBy { it.id }
        return copy(items = items.map { item ->
            val old = displayed[item.id]
            if (item.logoUrl == null && old?.logoUrl != null && old.seriesId == item.seriesId &&
                old.imageUrl == item.imageUrl && old.posterUrl == item.posterUrl
            ) item.copy(logoUrl = old.logoUrl) else item
        })
    }

    /** 播放 CTA 始终起播；整剧先按详情页同样的 NextUp / 默认季规则定位具体分集。 */
    fun playHero(entry: HomeEntry, onPlay: (String) -> Unit) {
        if (heroPlaybackJob?.isActive == true && heroPlaybackEntryId == entry.id) return
        heroPlaybackJob?.cancel()
        heroPlaybackEntryId = entry.id
        _heroPlaybackError.value = null
        if (entry.type != "Series") {
            onPlay(entry.id)
            return
        }
        heroPlaybackJob = viewModelScope.launch {
            val result = seriesPlaybackTarget(entry.id)
            currentCoroutineContext().ensureActive()
            when (result) {
                is NovumResult.Success -> onPlay(result.value)
                is NovumResult.Failure -> _heroPlaybackError.value = result.error
            }
        }
    }

    /** 离开首页后，慢响应不能再把用户从详情/其他页签带到播放器。 */
    fun cancelHeroPlayback() {
        heroPlaybackJob?.cancel()
        heroPlaybackJob = null
        heroPlaybackEntryId = null
    }

    fun consumeHeroPlaybackError() {
        _heroPlaybackError.value = null
    }

    private suspend fun seriesPlaybackTarget(seriesId: String): NovumResult<String> {
        val nextUp = repository.seriesNextUp(seriesId)
        currentCoroutineContext().ensureActive()
        if (nextUp is NovumResult.Failure && nextUp.error is NovumError.Unauthorized) return nextUp
        nextUp.valueOrNull()?.let { return NovumResult.Success(it.id) }

        val seasons = repository.seasons(seriesId)
        currentCoroutineContext().ensureActive()
        if (seasons is NovumResult.Failure) return seasons
        val defaultSeason = seasons.valueOrNull().orEmpty().defaultPlaybackSeason()
        val episodes = repository.episodes(seriesId, defaultSeason?.id)
        currentCoroutineContext().ensureActive()
        if (episodes is NovumResult.Failure) return episodes
        val target = episodes.valueOrNull().orEmpty().defaultPlaybackEpisode()
        return target?.let { NovumResult.Success(it.id) }
            ?: NovumResult.Failure(NovumError.PlaybackUnavailable(NovumError.PlaybackFailure.SourceUnavailable))
    }

    /** Only an explicit action on a rejected session clears it; network failures keep the session. */
    fun reauthenticate(onDone: () -> Unit) {
        val state = _feed.value
        if (state !is UiState.Error || state.error !is NovumError.Unauthorized || _reauthenticating.value) return
        _reauthenticating.value = true
        _reauthenticationError.value = null
        // An in-flight feed must not restore protected content after the session is cleared.
        feedRequest += 1
        feedJob?.cancel()
        viewModelScope.launch {
            val result = runCatchingSuspend { authRepository.logout() }
            _reauthenticating.value = false
            result.onSuccess { onDone() }
                .onFailure { _reauthenticationError.value = NovumError.Unknown(it) }
        }
    }

    /** 页面反复恢复或重试时，仅最新请求可以提交状态。 */
    private fun requestFeed(silent: Boolean) {
        val request = ++feedRequest
        previewState = PreviewState.NONE
        favoritesDuringRefresh.clear()
        feedJob?.cancel()
        if (!silent) _feed.update { UiState.Loading }
        feedJob = viewModelScope.launch {
            val result = if (repository is ProgressiveHomeFeed) {
                repository.feedWithPreview { preview ->
                    if (request != feedRequest || preview.isEmpty) return@feedWithPreview
                    if (silent) {
                        // 续播已合并下一集，分库仍可能在加载。保留原有推荐、焦点和下方各行。
                        val current = (_feed.value as? UiState.Success)?.data ?: return@feedWithPreview
                        val resume = preview.withFavorites(favoritesDuringRefresh).resume ?: return@feedWithPreview
                        _feed.value = UiState.Success(current.copy(resume = resume.keepVisibleLogos(current.resume)))
                    } else {
                        val firstPreview = previewState == PreviewState.NONE
                        if (firstPreview) previewState = PreviewState.VISIBLE
                        val previous = (_feed.value as? UiState.Success)?.data
                        val updated = preview.withFavorites(favoritesDuringRefresh)
                        _feed.value = UiState.Success(updated.copy(
                            resume = updated.resume?.keepVisibleLogos(previous?.resume),
                        ))
                        if (firstPreview) _focusEpoch.value += 1
                    }
                }
            } else {
                repository.feed()
            }
            if (request != feedRequest) return@launch
            val preview = previewState
            previewState = PreviewState.NONE
            feedJob = null
            when (result) {
                is NovumResult.Success -> {
                    _feed.update {
                        // 空池也通过原组合交接焦点；静默刷新不能销毁正聚焦的 Hero CTA。
                        if (!silent && result.value.isEmpty) UiState.Empty() else UiState.Success(result.value.withFavorites(favoritesDuringRefresh))
                    }
                    if (!silent && preview == PreviewState.NONE) _focusEpoch.value += 1
                }

                is NovumResult.Failure -> {
                    // A revoked token must expose recovery even on a quiet return-to-home refresh.
                    if ((!silent && preview == PreviewState.NONE) || result.error is NovumError.Unauthorized) {
                        _feed.update { UiState.Error(result.error) }
                    } else {
                        _feed.update { state ->
                            if (state is UiState.Success) UiState.Success(state.data.copy(heroPending = false)) else state
                        }
                    }
                }
            }
            if (preview == PreviewState.REFRESH_PENDING && request == feedRequest) refresh()
        }
    }
}
