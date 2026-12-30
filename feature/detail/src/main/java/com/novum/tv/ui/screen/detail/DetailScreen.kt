package com.novum.tv.ui.screen.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.preferredVersion
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.defaultPlaybackEpisode
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumScrollableInfoDialog
import com.novum.tv.ui.component.NovumSkeletonDetail
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 电影和剧集详情；播放与版本选择以当前条目或分集为目标。
 *
 * @param onPlay 条目 id、起播位置（null 续播，0 从头）与版本 id（null 按默认策略）。
 */
@Composable
fun DetailScreen(
    onBack: () -> Unit,
    onPlay: (itemId: String, startPositionMs: Long?, mediaSourceId: String?) -> Unit,
    onOpenPerson: (personId: String, personName: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Keep these above the loading branch: restored navigation state must survive
    // the asynchronous detail load after activity/process recreation.
    val listState = rememberLazyListState()
    val castListState = rememberLazyListState()
    val playbackCard = rememberSaveable(viewModel.itemId) { mutableStateOf<String?>(null) }
    val castReturn = rememberSaveable(viewModel.itemId, saver = DetailCastReturnState.Saver) {
        DetailCastReturnState()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 详情页返回直接交给导航层回主页，不先清空当前集选择。
    BackHandler(onBack = onBack)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DETAIL_BACKGROUND),
    ) {
        when (val detailState = state.detail) {
            UiState.Loading -> NovumSkeletonDetail()

            is UiState.Error -> NovumStateView(
                state = detailState,
                onRetry = viewModel::load,
                modifier = Modifier.align(Alignment.Center),
                onReturn = onBack,
            )

            else -> {
                val data = state.data
                if (data != null) {
                    DetailBody(
                        data = data,
                        state = state,
                        onPlay = { id, startMs, sourceId ->
                            val preselectedId = viewModel.commitPlaybackSelection(id)
                            onPlay(id, startMs, sourceId ?: preselectedId)
                        },
                        onSelectEpisode = viewModel::selectEpisode,
                        onFocusEpisode = viewModel::focusEpisode,
                        onOpenPerson = onOpenPerson,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onConsumeFavoriteFailure = viewModel::consumeFavoriteFailure,
                        onTogglePlayed = viewModel::togglePlayed,
                        onConsumePlayedFailure = viewModel::consumePlayedFailure,
                        onMarkSeasonPlayed = viewModel::markSeasonPlayed,
                        onSelectSeason = viewModel::selectSeason,
                        onRetryEpisodes = viewModel::retryEpisodes,
                        onPreselectVersion = viewModel::preselectVersion,
                        onPreselectTrack = viewModel::preselectTrack,
                        onAwaitVersions = viewModel::awaitEpisodeVersions,
                        listState = listState,
                        castListState = castListState,
                        playbackCard = playbackCard,
                        castReturn = castReturn,
                    )
                }
            }
        }
    }
}

/**
 * 官方内容详情布局：左侧标题、元信息、短简介与操作，右侧主视觉。
 * Hero、选集和演职员共享一个纵向列表；向下进入内容行，向上回到主操作。
 * 播放、收藏、已看、版本与进度仍作用于当前选中集或电影条目。
 */
@Composable
private fun DetailBody(
    data: MediaDetail,
    state: DetailUiState,
    onPlay: (itemId: String, startPositionMs: Long?, mediaSourceId: String?) -> Unit,
    onSelectEpisode: (String) -> Unit,
    onFocusEpisode: (String) -> Unit,
    onOpenPerson: (personId: String, personName: String) -> Unit,
    onToggleFavorite: () -> Unit,
    onConsumeFavoriteFailure: () -> Unit,
    /** 参数 = 单集 id（剧集标记当前集）；null = 整个条目（电影）。 */
    onTogglePlayed: (String?) -> Unit,
    onConsumePlayedFailure: () -> Unit,
    onMarkSeasonPlayed: (Boolean) -> Unit,
    onSelectSeason: (String) -> Unit,
    onRetryEpisodes: () -> Unit,
    onPreselectVersion: (targetId: String, sourceId: String) -> Unit,
    onPreselectTrack: (String, String, Boolean, MediaTrackOption?, Boolean) -> Unit,
    onAwaitVersions: suspend (String) -> List<MediaVersionOption>?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    castListState: androidx.compose.foundation.lazy.LazyListState,
    playbackCard: MutableState<String?>,
    castReturn: DetailCastReturnState,
) {
    // 首焦落播放按钮；抓焦交给骨架内的 [NovumInitialFocus]，等待焦点目标挂载。
    val playFocus = remember { FocusRequester() }

    // 当前集：手动选中的集优先，否则使用默认播放目标集。
    // 操作行图标、版本候选与页面背景都跟着它；电影为 null
    val currentEpisode = state.currentEpisode
    // 当前选中卡的焦点索取器。
    val contextEpisodeFocus = remember { FocusRequester() }
    val seasonFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val castFocus = remember { FocusRequester() }
    val returnedCastFocus = remember { FocusRequester() }
    val inputModeManager = LocalInputModeManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Observe the destination itself, including its outgoing transition. Collecting
    // this flow through the same lifecycle can leave a stale RESUMED value while
    // ON_PAUSE is arming the return request.
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    // A newly composed return destination restores immediately when RESUMED.
    // An outgoing destination waits until it has actually paused and returned.
    var playbackCardId by playbackCard
    var restoreCardOnResume by remember { mutableStateOf(playbackCardId != null) }
    var restoreCastOnResume by remember { mutableStateOf(castReturn.pendingReturn) }
    var restoringCast by remember { mutableStateOf(false) }
    val enteredWithReturnTarget = remember { castReturn.pendingReturn || playbackCardId != null }
    DisposableEffect(lifecycleOwner, castReturn) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                restoreCastOnResume = castReturn.pendingReturn
                restoreCardOnResume = playbackCardId != null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var castHasFocus by remember { mutableStateOf(false) }
    var restoreEpisodeFocus by remember { mutableStateOf(false) }
    var episodePreviewActive by remember(data.id) {
        mutableStateOf(state.episodeContextFromEntry)
    }
    val previewEpisode = currentEpisode.takeIf { episodePreviewActive }
    val artworkScope = rememberCoroutineScope()
    val artworkLoading = remember(data.id) { DetailArtworkLoadState(artworkScope) }
    DisposableEffect(artworkLoading) {
        onDispose { artworkLoading.cancel() }
    }
    var informationHasFocus by remember { mutableStateOf(false) }
    var episodeSectionHasFocus by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var informationHeight by remember(data.id, density) { mutableStateOf(184.dp) }

    // 从继续观看入口直达当前集时，将首焦交给播放按钮；等待一帧让按钮进入焦点树。
    // 用户在页面内选集时 fromEntry=false，焦点保持在选集卡上。
    LaunchedEffect(state.episodeContextId, state.episodeContextFromEntry) {
        if (castReturn.creditKey == null && playbackCardId == null && !restoreEpisodeFocus &&
            state.episodeContextId != null && state.episodeContextFromEntry) {
            withFrameNanos { }
            runCatching { playFocus.requestFocus() }
        }
    }

    // 选季后将焦点落到新季第一未看集。
    // 只在**用户主动切季**时武装，首次加载的分集不能抢走播放按钮的首焦
    var focusEpisodeAfterSeasonSwitch by remember { mutableStateOf(false) }
    val seasonSwitched = { seasonId: String ->
        if (seasonId != state.selectedSeasonId) {
            artworkLoading.onNavigation()
            restoreEpisodeFocus = false
            focusEpisodeAfterSeasonSwitch = true
            onSelectSeason(seasonId)
        }
    }
    val episodeFocus = remember { FocusRequester() }
    // 选季浮层状态。
    var seasonMenuOpen by remember { mutableStateOf(false) }
    val selectedSeason = state.seasons.firstOrNull { it.id == state.selectedSeasonId }
    val hasSeasonSelector = selectedSeason != null && state.seasons.size > 1
    // The screen can be recreated before its episodes arrive. Keep the saved id until the
    // row accepts focus, even if the server moved the card or NextUp changed.
    val returningToCard = restoreCardOnResume && lifecycleState == Lifecycle.State.RESUMED && !state.episodesLoading
    val returnTarget = if (returningToCard) state.episodes.firstOrNull { it.id == playbackCardId } else null
    fun consumeEpisodeFocus() {
        restoreEpisodeFocus = false
        restoreCardOnResume = false
        playbackCardId = null
    }
    val needsFallback = restoreEpisodeFocus && !state.episodesLoading && currentEpisode == null
    LaunchedEffect(returningToCard, needsFallback, state.episodesFailed, hasSeasonSelector, currentEpisode?.id) {
        if (!returningToCard && !needsFallback) return@LaunchedEffect
        // A layout change while playing can leave the episode section outside the lazy viewport.
        withFrameNanos { }
        val section = if (currentEpisode != null || hasSeasonSelector || state.episodesFailed) 1 else 0
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == section }) listState.scrollToItem(section)
        if (currentEpisode != null) return@LaunchedEffect // EpisodeStrip owns horizontal scrolling and focus.
        val fallback = when {
            state.episodesFailed -> retryFocus
            hasSeasonSelector -> seasonFocus
            else -> playFocus
        }
        repeat(4) {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            withFrameNanos { }
            if (runCatching { fallback.requestFocus() }.getOrDefault(false)) {
                consumeEpisodeFocus()
                return@LaunchedEffect
            }
        }
    }
    val cast = state.seasonCast?.takeIf { it.isNotEmpty() } ?: data.cast
    val creditKeys = remember(cast) { castCreditKeys(cast) }
    val restoredIndex = restoredCastIndex(cast, creditKeys, castReturn)
    val restoredCreditKey = restoredIndex?.let(creditKeys::get)
    LaunchedEffect(restoreCastOnResume, lifecycleState, castReturn.request, creditKeys,
        state.episodesLoading, state.seasonCastLoading) {
        if (!restoreCastOnResume || castReturn.creditKey == null ||
            lifecycleState != Lifecycle.State.RESUMED ||
            lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED ||
            state.episodesLoading || state.seasonCastLoading) return@LaunchedEffect
        restoringCast = true
        try {
            if (restoredIndex != null) {
                val castSection = if (data.isSeries) 2 else 1
                listState.scrollToItem(castReturn.columnIndex.coerceIn(0, castSection), castReturn.columnOffset)
                castListState.scrollToItem(castReturn.rowIndex.coerceIn(cast.indices), castReturn.rowOffset)
                // With a refreshed cast the original viewport may no longer contain
                // the replacement card. Only move that viewport when necessary.
                withFrameNanos { }
                if (lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
                if (listState.layoutInfo.visibleItemsInfo.none { it.key == "cast" }) listState.scrollToItem(castSection)
                if (castListState.layoutInfo.visibleItemsInfo.none { it.index == restoredIndex }) {
                    castListState.scrollToItem(restoredIndex)
                }
                repeat(20) {
                    inputModeManager.requestInputMode(InputMode.Keyboard)
                    withFrameNanos { }
                    if (lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
                    if (runCatching { returnedCastFocus.requestFocus() }.getOrDefault(false)) {
                        // Consume the round trip without detaching the focused card's
                        // requester. Later background/resume must not replay this target.
                        castReturn.pendingReturn = false
                        restoreCastOnResume = false
                        return@LaunchedEffect
                    }
                    delay(100)
                }
            }
            // No linked people remain (or a focus target disappeared while loading).
            listState.scrollToItem(0)
            repeat(20) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
                withFrameNanos { }
                if (lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
                if (runCatching { playFocus.requestFocus() }.getOrDefault(false)) {
                    castReturn.creditKey = null
                    castReturn.pendingReturn = false
                    restoreCastOnResume = false
                    return@LaunchedEffect
                }
                delay(100)
            }
        } finally {
            restoringCast = false
        }
    }
    // 整季标记菜单由已看/未看图标的菜单键或长按 OK 呼出。长按进入时吞掉松手事件，
    // 避免直接触发首行「标记整季为已看」。
    var seasonMarkMenuOpen by remember { mutableStateOf(false) }
    var seasonMarkByLongPress by remember { mutableStateOf(false) }
    var overviewText by remember(data.id) { mutableStateOf("") }
    var overviewOpen by remember(data.id, data.overview) { mutableStateOf(false) }
    var overviewOverflows by remember(data.id, data.overview) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val targetId = currentEpisode?.id ?: data.id
    val version = state.currentVersion
    var versionPick by remember(data.id) { mutableStateOf<VersionPick?>(null) }
    var trackPickIsSubtitle by remember(targetId, version?.sourceId) { mutableStateOf<Boolean?>(null) }
    var waitingForVersions by remember { mutableStateOf<Job?>(null) }
    var waitingForVersionsTargetId by remember { mutableStateOf<String?>(null) }
    DisposableEffect(targetId, lifecycleState) {
        if (waitingForVersionsTargetId != null &&
            (waitingForVersionsTargetId != targetId || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED))) {
            waitingForVersions?.cancel()
        }
        onDispose {
            // Confirmation can select a new card before this composition observes it.
            // The outgoing target must only cancel its own waiting operation.
            if (waitingForVersionsTargetId == targetId) waitingForVersions?.cancel()
        }
    }
    fun openVersionPick(episode: Episode?, byLongPress: Boolean, startMs: Long?, preselect: Boolean = false) {
        val prefix = episode?.let { ep ->
            "${data.title} · S%02dE%02d".format(ep.seasonIndex, ep.index)
        } ?: data.title
        versionPick = VersionPick(
            targetId = episode?.id ?: data.id, options = episode?.versions ?: data.versions,
            titlePrefix = prefix, startMs = startMs, byLongPress = byLongPress, preselect = preselect,
        )
    }
    // 普通播放无需等待元数据。「每次询问」遇到仍在加载的分集时复用该请求。
    fun requestPlay(episode: Episode?, startMs: Long?, byLongPress: Boolean) {
        waitingForVersions?.cancel()
        waitingForVersionsTargetId = null
        // Confirmation belongs to the focused card even before its preview has settled.
        episode?.let { onSelectEpisode(it.id) }
        val ask = byLongPress || state.versionStrategy.equals(ASK_STRATEGY, ignoreCase = true)
        val candidates = episode?.versions ?: data.versions
        when {
            ask && candidates.size > 1 -> openVersionPick(episode, byLongPress, startMs)
            ask && episode != null && candidates.isEmpty() -> {
                waitingForVersionsTargetId = episode.id
                waitingForVersions = scope.launch {
                    val loaded = onAwaitVersions(episode.id) ?: return@launch
                    if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                    if (loaded.size > 1) openVersionPick(episode.copy(versions = loaded), byLongPress, startMs)
                    else onPlay(episode.id, startMs, null)
                }
            }
            else -> onPlay(episode?.id ?: data.id, startMs, null)
        }
    }
    val actionRequestPlay: (Long?) -> Unit = { startMs -> requestPlay(currentEpisode, startMs, false) }
    val longPressPick: ((Long?) -> Unit)? = if (state.currentVersions.size > 1) {
        { startMs -> requestPlay(currentEpisode, startMs, true) }
    } else null

    // 电影页翻页前的焦点探测
    val focusManager = LocalFocusManager.current
    var navigationJob by remember { mutableStateOf<Job?>(null) }
    var navigationDirection by remember { mutableStateOf<Key?>(null) }
    fun navigate(direction: Key, action: suspend () -> Unit) {
        if (navigationJob?.isActive == true && navigationDirection == direction) return
        navigationJob?.cancel()
        navigationDirection = direction
        navigationJob = scope.launch { action() }
    }
    // 分集双列行：切季后焦点要落到第一未看集（无则第一集）
    val firstUnplayedId = remember(state.episodes) {
        state.episodes.defaultPlaybackEpisode()?.id
    }
    val scrollStepPx = with(LocalDensity.current) { DETAIL_SCROLL_STEP.roundToPx() }
    // 翻页配速摘除（全站无配速统一），repeat 逐发放行即时位移
    // 「简介/演职员」本身不可聚焦。方向键语义（焦点优先 + 死路兜底）：
    // 先问焦点系统能否移动，能移就交给它（不消费）——电影页下方无焦点目标
    // 上下键实际走翻页滚动；剧集页行间移动由焦点系统完成。
    // 探测失败 ≠ 死路——焦点在页面下方时，上方行（操作行/分集行）可能
    // 已被 LazyColumn 释放，此时 moveFocus 与系统兜底是同一套几何搜索、双双失败
    // = 按键无反应。改为落入翻页滚动，把目标行重新组合出来，下一按探测即可命中。

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                if (event.key == Key.DirectionUp || event.key == Key.DirectionDown ||
                    event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
                    if (episodeSectionHasFocus) artworkLoading.onNavigation()
                    if (event.nativeKeyEvent.repeatCount == 0) NovumFastNav.onNavKeyDown()
                    else NovumFastNav.poke()
                }
                if ((event.key == Key.DirectionUp || event.key == Key.DirectionDown) &&
                    navigationJob?.isActive == true && navigationDirection != event.key) {
                    navigationJob?.cancel()
                    restoreEpisodeFocus = false
                }
                when (event.key) {
                    // 焦点优先：先 moveFocus 探测；成功则消费（防双动作）。
                    // 失败时统一翻页滚动兜底。
                    Key.DirectionDown -> {
                        if (data.isSeries && informationHasFocus && (hasSeasonSelector || currentEpisode != null || state.episodesFailed)) {
                            val target = when {
                                hasSeasonSelector -> seasonFocus
                                state.episodesFailed -> retryFocus
                                else -> contextEpisodeFocus
                            }
                            navigate(Key.DirectionDown) {
                                // Information and episodes share the first viewport.
                                // Focusing the strip must not push the information away.
                                repeat(4) {
                                    withFrameNanos { }
                                    if (runCatching { target.requestFocus() }.getOrDefault(false)) return@navigate
                                }
                                // A very tall information block can leave the lazy
                                // strip uncomposed. Reveal it only after focus failed.
                                listState.animateScrollToItem(1)
                                repeat(4) {
                                    withFrameNanos { }
                                    if (runCatching { target.requestFocus() }.getOrDefault(false)) return@navigate
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        if ((data.isSeries && episodeSectionHasFocus && episodePreviewActive ||
                                !data.isSeries && informationHasFocus) &&
                            cast.any { it.id != null }) {
                            navigate(Key.DirectionDown) {
                                listState.animateScrollToItem(if (data.isSeries) 2 else 1)
                                repeat(3) {
                                    withFrameNanos { }
                                    if (runCatching { castFocus.requestFocus() }.getOrDefault(false)) return@navigate
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        // moveFocus 返回 Boolean、不抛——去掉无效 runCatching
                        val moved = focusManager.moveFocus(FocusDirection.Down)
                        if (moved) return@onPreviewKeyEvent true
                        if (!listState.canScrollForward) return@onPreviewKeyEvent false
                        navigate(Key.DirectionDown) { listState.animateScrollBy(scrollStepPx.toFloat()) }
                        true
                    }

                    Key.DirectionUp -> {
                        if (data.isSeries && castHasFocus && currentEpisode != null) {
                            restoreEpisodeFocus = true
                            navigate(Key.DirectionUp) {
                                listState.animateScrollToItem(0)
                            }
                            return@onPreviewKeyEvent true
                        }
                        if ((!data.isSeries && castHasFocus) ||
                            (data.isSeries && episodeSectionHasFocus && (!episodePreviewActive || !hasSeasonSelector))) {
                            navigate(Key.DirectionUp) {
                                listState.animateScrollToItem(0)
                                repeat(4) {
                                    withFrameNanos { }
                                    if (runCatching { playFocus.requestFocus() }.getOrDefault(false)) return@navigate
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        val moved = focusManager.moveFocus(FocusDirection.Up)
                        if (moved) return@onPreviewKeyEvent true
                        if (!listState.canScrollBackward) return@onPreviewKeyEvent false
                        navigate(Key.DirectionUp) { listState.animateScrollBy(-scrollStepPx.toFloat()) }
                        true
                    }

                    else -> false
                }
            },
    ) {
        val compact = maxWidth < 720.dp || maxHeight < 400.dp || LocalDensity.current.fontScale > 1.3f
        val hasRows = data.isSeries || cast.isNotEmpty()
        // Series reserve the first viewport for information and the complete strip.
        // Movies retain their larger content-details hero.
        val heroHeight = if (data.isSeries) 0.dp else if (hasRows) maxHeight * .60f
            else maxHeight - NovumDimens.SafeVertical
        val textWidth = if (compact) maxWidth else minOf(maxWidth * .5f, 560.dp)
        val detailViewportHeight = maxHeight
        val episodeGap = 12.dp
        val episodeHeightBudget = (maxHeight - informationHeight - episodeGap - NovumDimens.FocusBleed)
            // Enlarged UI and long text can require scrolling. Keep the card text
            // readable instead of shrinking the artwork into a narrow thumbnail.
            .coerceAtLeast(minOf(240.dp, maxHeight - NovumDimens.RowGap))
        DetailBackdrop(data, previewEpisode, listState, fullWidthText = compact,
            imageLoadEnabled = artworkLoading.imageLoadEnabled)

        val information: @Composable (Modifier) -> Unit = { infoModifier ->
            Column(
                modifier = infoModifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        informationHasFocus = it.hasFocus
                        if (it.hasFocus) {
                            episodePreviewActive = false
                            if (state.episodesLoading) {
                                // Delayed season changes and retries must not steal focus after leaving the row.
                                restoreEpisodeFocus = false
                                focusEpisodeAfterSeasonSwitch = false
                            }
                            if (!castReturn.pendingReturn && !restoringCast && !restoreCastOnResume) castReturn.creditKey = null
                        }
                    }
                    .focusGroup()
                    .padding(
                        start = NovumDimens.SafeHorizontal,
                        end = NovumDimens.SafeHorizontal,
                        top = if (data.isSeries) 16.dp else NovumDimens.SafeVertical,
                        bottom = NovumDimens.FocusBleed,
                    ),
            ) {
                val infoOverview = if (data.isSeries) data.overview else
                    previewEpisode?.overview?.takeIf(String::isNotBlank) ?: data.overview
                val episodeOverview = currentEpisode?.overview?.takeIf(String::isNotBlank)
                val expandedOverview = if (data.isSeries && episodeOverview != null) {
                    buildList {
                        if (!infoOverview.isNullOrBlank()) add("${data.title}\n$infoOverview")
                        add("${episodeDisplayTitle(checkNotNull(currentEpisode))}\n$episodeOverview")
                    }.joinToString("\n\n")
                } else infoOverview.orEmpty()
                ContentDetailsInfo(
                    data = data,
                    state = state,
                    episode = if (data.isSeries) currentEpisode else previewEpisode,
                    overview = infoOverview,
                    compact = data.isSeries || compact,
                    seriesHeader = data.isSeries,
                    modifier = if (data.isSeries) Modifier else Modifier.widthIn(max = textWidth),
                    overviewWidth = textWidth,
                    onOverviewOverflowChanged = {
                        overviewOverflows = it
                    },
                )
                Spacer(modifier = Modifier.height(if (data.isSeries || compact) 16.dp else 24.dp))
                Box {
                    // 单一操作行：播放/已看目标 = 当前集
                    // （选中集或默认目标集），电影 = 条目自身
                    ActionRow(
                        data = data,
                        episode = currentEpisode,
                        playFocus = playFocus,
                        onPlay = actionRequestPlay,
                        // 长按时选择本次播放版本；从头播放以 0 为起播位置。
                        onPlayLongClick = longPressPick?.let { open -> { open(null) } },
                        onReplayLongClick = longPressPick?.let { open -> { open(0L) } },
                        onToggleFavorite = onToggleFavorite,
                        onTogglePlayed = { onTogglePlayed(currentEpisode?.id) },
                        onOpenOverview = if (overviewOverflows ||
                            (data.isSeries && episodeOverview != null)) ({
                            overviewText = expandedOverview
                            overviewOpen = true
                        }) else null,
                        onChooseVersion = if (state.currentVersions.size > 1) {
                            { openVersionPick(currentEpisode, false, null, preselect = true) }
                        } else null,
                        onChooseAudio = if (version != null && version.audioTracks.size > 1) {
                            { trackPickIsSubtitle = false }
                        } else null,
                        onChooseSubtitle = if (version != null && version.subtitleTracks.isNotEmpty()) {
                            { trackPickIsSubtitle = true }
                        } else null,
                        onMarkSeasonMenuOpen = { byLongPress ->
                            seasonMarkByLongPress = byLongPress
                            seasonMarkMenuOpen = true
                        },
                    )
                }

                // 收藏 / 已看失败：页内联提示（范式：错误不用 Toast），3 秒后自动消失
                val inlineFailure = when {
                    state.favoriteFailed -> stringResource(R.string.detail_favorite_failed)
                    state.playedFailed -> stringResource(R.string.detail_played_failed)
                    else -> null
                }
                if (inlineFailure != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = inlineFailure,
                        style = NovumType.Caption,
                        color = NovumPalette.Danger,
                    )
                    LaunchedEffect(state.favoriteFailed, state.playedFailed) {
                        delay(FAVORITE_FAILED_NOTICE_MS)
                        onConsumeFavoriteFailure()
                        onConsumePlayedFailure()
                    }
                }
            }
        }
        if (!enteredWithReturnTarget) NovumInitialFocus(playFocus, key = data.id)
        SeriesBrowseContent {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("detail-series-content"),
                verticalArrangement = Arrangement.spacedBy(if (data.isSeries) episodeGap else NovumDimens.RowGap),
                contentPadding = PaddingValues(bottom = NovumDimens.SafeVertical),
            ) {
                item(key = "hero") {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = heroHeight)
                            .onSizeChanged { informationHeight = with(density) { it.height.toDp() } }
                            .testTag("detail-content-hero"),
                        contentAlignment = if (hasRows) Alignment.BottomStart else Alignment.CenterStart,
                    ) {
                        information(Modifier)
                    }
                }
                if (data.isSeries) item(key = "episodes") {
                    Box(Modifier
                        .onFocusChanged {
                            episodeSectionHasFocus = it.hasFocus
                            if (it.hasFocus && !castReturn.pendingReturn && !restoringCast && !restoreCastOnResume) castReturn.creditKey = null
                        }) {
                        EpisodeStrip(
                            episodes = state.episodes,
                            episodesEmpty = state.episodes.isEmpty() && !state.episodesFailed && !state.episodesLoading,
                            episodesFailed = state.episodesFailed,
                            episodesLoading = state.episodesLoading,
                            firstUnplayedId = firstUnplayedId,
                            anchorEpisodeId = state.currentEpisodeId ?: state.playTargetEpisode?.id,
                            selectedEpisodeId = returnTarget?.id ?: currentEpisode?.id,
                            logoUrl = data.logoUrl,
                            episodeFocus = episodeFocus,
                            contextFocus = contextEpisodeFocus,
                            requestFirstUnplayedFocus = focusEpisodeAfterSeasonSwitch,
                            onFirstUnplayedFocused = { focusEpisodeAfterSeasonSwitch = false },
                            requestContextFocus = restoreEpisodeFocus || returningToCard,
                            onContextFocused = ::consumeEpisodeFocus,
                            onFocusSelect = { episodeId ->
                                artworkLoading.onNavigation()
                                episodePreviewActive = true
                                onFocusEpisode(episodeId)
                            },
                            selectedSeason = selectedSeason.takeIf { state.seasons.size > 1 },
                            seasonFocus = seasonFocus,
                            onOpenSeasonMenu = { seasonMenuOpen = true },
                            onCardClick = { episodeId ->
                                state.episodes.firstOrNull { it.id == episodeId }?.let { episode ->
                                    playbackCardId = episode.id
                                    requestPlay(episode, null, false)
                                }
                            },
                            retryFocus = retryFocus,
                            onRetry = {
                                focusEpisodeAfterSeasonSwitch = false
                                restoreEpisodeFocus = true
                                onRetryEpisodes()
                            },
                            upFocus = playFocus,
                            onPreviewActiveChanged = {
                                if (episodePreviewActive != it) artworkLoading.onNavigation()
                                episodePreviewActive = it
                            },
                            imageLoadEnabled = artworkLoading.imageLoadEnabled,
                            availableHeight = episodeHeightBudget,
                            maxCardWidth = 240.dp,
                        )
                    }
                }
                if (cast.isNotEmpty()) item(key = "cast") {
                    Box(Modifier.padding(top = if (data.isSeries) NovumDimens.RowGap - episodeGap else 0.dp)) {
                        CastRow(
                            cast = cast,
                            onOpenPerson = onOpenPerson,
                            firstFocus = castFocus,
                            onFocusChanged = {
                                castHasFocus = it
                                if (it && state.episodesLoading) {
                                    restoreEpisodeFocus = false
                                    focusEpisodeAfterSeasonSwitch = false
                                }
                            },
                            availableHeight = detailViewportHeight,
                            listState = castListState,
                            restoredCreditKey = restoredCreditKey,
                            restoredFocus = returnedCastFocus,
                            onOpenCredit = { index, key, member ->
                                castReturn.capture(index, key, member, listState, castListState)
                                onOpenPerson(checkNotNull(member.id), member.name)
                            },
                        )
                    }
                }
            }
        }

        if (overviewOpen) {
            NovumScrollableInfoDialog(
                title = stringResource(R.string.detail_overview_full_title),
                text = overviewText,
                onDismiss = { overviewOpen = false },
            )
        }

        // 选季浮层（从操作行的选季按钮呼出）
        if (seasonMenuOpen && state.seasons.isNotEmpty()) {
            SeasonMenuDialog(
                seasons = state.seasons,
                selectedSeasonId = state.selectedSeasonId,
                onSelect = { seasonId ->
                    seasonMenuOpen = false
                    seasonSwitched(seasonId)
                },
                onDismiss = { seasonMenuOpen = false },
            )
        }

        // 整季标记浮层由已看/未看图标的菜单键或长按 OK 呼出。
        if (seasonMarkMenuOpen && state.episodes.isNotEmpty()) {
            SeasonMarkDialog(
                onMarkWatched = {
                    seasonMarkMenuOpen = false
                    onMarkSeasonPlayed(true)
                },
                onMarkUnwatched = {
                    seasonMarkMenuOpen = false
                    onMarkSeasonPlayed(false)
                },
                onDismiss = { seasonMarkMenuOpen = false },
                // 长按进入：吞掉「松手」那一下 OK（否则直接标记整季）
                awaitKeyRelease = seasonMarkByLongPress,
            )
        }

        // 图标仅预选，以便继续选轨。「每次询问」和长按确认后直接起播。
        versionPick?.let { pick ->
            val selected = pick.options.preferredVersion(state.versionStrategy, state.rememberedMediaSourceId)
            VersionDialog(
                versions = pick.options,
                titlePrefix = pick.titlePrefix,
                selectedId = selected?.sourceId,
                onSelect = { sourceId ->
                    versionPick = null
                    onPreselectVersion(pick.targetId, sourceId)
                    if (!pick.preselect) onPlay(pick.targetId, pick.startMs, sourceId)
                },
                onDismiss = {
                    versionPick = null
                    playbackCardId = null
                },
                awaitKeyRelease = pick.byLongPress,
            )
        }
        if (version != null) trackPickIsSubtitle?.let { subtitle ->
            val tracks = if (subtitle) version.subtitleTracks else version.audioTracks
            DetailTrackDialog(
                isSubtitle = subtitle,
                tracks = tracks,
                selectedIndex = state.selectedTrackIndex(subtitle),
                onSelect = { index ->
                    trackPickIsSubtitle = null
                    onPreselectTrack(targetId, version.sourceId, subtitle, tracks.getOrNull(index), index == SUBTITLES_OFF)
                },
                onDismiss = { trackPickIsSubtitle = null },
            )
        }
    }
}

private data class VersionPick(
    val targetId: String,
    val options: List<MediaVersionOption>,
    val titlePrefix: String,
    val startMs: Long?,
    val byLongPress: Boolean,
    val preselect: Boolean,
)

/**
 * EpisodeStrip reveals its heading, artwork and card text as one measured rectangle.
 * The generic browse scaffold adds an external card-text budget to image-only focus
 * rectangles; applying that budget a second time would scroll this heading away.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SeriesBrowseContent(
    content: @Composable () -> Unit,
) {
    val wholeSectionScroll = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                offset < 0f || size >= containerSize -> offset
                offset + size > containerSize -> offset + size - containerSize
                else -> 0f
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides wholeSectionScroll, content = content)
}

/** 题材标签数：与首页 Hero 同款取前 2。 */
private const val GENRE_TAGS_COUNT = 2

/** 收藏失败内联提示的展示时长。 */
private const val FAVORITE_FAILED_NOTICE_MS = 3_000L

/** 「优先视频质量」策略值：每次询问（多版本时播放前弹版本选择层）。 */
private const val ASK_STRATEGY = "ask"

/** 详情页翻页步长：约半屏，保证每按一次都能看到新的整段内容。 */
private val DETAIL_SCROLL_STEP = 340.dp


/** Content-details template: title, metadata, short synopsis, then the quick actions. */
@Composable
private fun ContentDetailsInfo(
    data: MediaDetail,
    state: DetailUiState,
    episode: Episode?,
    overview: String?,
    compact: Boolean,
    modifier: Modifier,
    onOverviewOverflowChanged: (Boolean) -> Unit,
    seriesHeader: Boolean = false,
    overviewWidth: Dp? = null,
) {
    var logoFailed by remember(data.logoUrl) { mutableStateOf(false) }
    val showLogo = !data.logoUrl.isNullOrBlank() && !logoFailed
    val titleHeight = if (seriesHeader) with(LocalDensity.current) { NovumType.Section.lineHeight.toDp() } * 2 else 0.dp
    Column(modifier.fillMaxWidth().testTag("detail-preview")) {
        // The logo and its text fallback use the same measured title slot.
        Box(Modifier.heightIn(min = titleHeight), contentAlignment = Alignment.CenterStart) {
            if (showLogo) {
                NovumImage(
                    url = data.logoUrl,
                    contentDescription = data.title,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()
                        .height(if (seriesHeader) 40.dp else if (compact) 52.dp else 72.dp).testTag("detail-preview-logo"),
                    onLoadState = { if (!it) logoFailed = true },
                )
            } else {
                Text(
                    text = data.title,
                    style = if (seriesHeader) NovumType.Section else if (compact) NovumType.Title else NovumType.Display,
                    color = NovumPalette.Paper,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("detail-content-title"),
                )
            }
        }
        val metadataSource = if (seriesHeader && episode?.runtimeMinutes != null) {
            data.copy(runtimeMinutes = episode.runtimeMinutes)
        } else data
        val metadata = episode?.takeUnless { seriesHeader }?.let(::episodeDisplayTitle) ?: detailMetaParts(
            metadataSource,
            seasonCount = state.seasons.size,
        ).filter(String::isNotBlank).joinToString(" · ")
        if (metadata.isNotBlank()) {
            Spacer(Modifier.height(if (compact) 8.dp else NovumDimens.TextBlockGap))
            Text(
                text = metadata,
                style = if (episode == null || seriesHeader) NovumType.CardTitle else NovumType.BodyStrong,
                color = if (episode == null || seriesHeader) NovumPalette.PaperMuted else NovumPalette.Paper,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("detail-preview-title"),
            )
        }
        val secondaryMeta = buildList {
            addAll(data.genres.take(GENRE_TAGS_COUNT))
            addAll(data.videoFormats)
            (episode?.audioProfile ?: data.audioProfile)?.let(::add)
            (episode?.audioFormat ?: data.audioFormat)?.let(::audioBadgeLabel)?.let(::add)
        }.filter(String::isNotBlank).distinct()
        if (secondaryMeta.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = secondaryMeta.joinToString(" · "),
                style = NovumType.Caption,
                color = NovumPalette.PaperFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("detail-preview-meta"),
            )
        }
        if (!overview.isNullOrBlank()) {
            Spacer(Modifier.height(if (compact) NovumDimens.TextBlockGap else 16.dp))
            Text(
                text = overview,
                style = if (seriesHeader) NovumType.Caption else if (compact) NovumType.Synopsis else NovumType.Body,
                color = NovumPalette.PaperFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { onOverviewOverflowChanged(it.hasVisualOverflow) },
                modifier = Modifier.then(overviewWidth?.let { Modifier.widthIn(max = it) } ?: Modifier)
                    .fillMaxWidth().testTag("detail-preview-overview"),
            )
        }
    }
}

/** 信息块中显示的分集标题。 */
internal fun episodeDisplayTitle(episode: Episode): String =
    "S%02dE%02d · %s".format(episode.seasonIndex, episode.index, episode.title)

/**
 * 音轨编码徽章展示名：把 Emby 的裸 Codec 值规范成易读标签。
 * 未知编码原样大写返回，避免吞掉信息。
 */
private fun audioBadgeLabel(codec: String): String = when (codec.trim().uppercase()) {
    "TRUEHD" -> "TrueHD"
    "EAC3", "EC-3" -> "E-AC3"
    "AC3" -> "AC-3"
    "DTS" -> "DTS"
    "DTS-HD", "DTSHD" -> "DTS-HD"
    "DTSX" -> "DTS:X"
    "FLAC" -> "FLAC"
    "AAC" -> "AAC"
    "MP3" -> "MP3"
    "OPUS" -> "Opus"
    else -> codec.trim().uppercase()
}
