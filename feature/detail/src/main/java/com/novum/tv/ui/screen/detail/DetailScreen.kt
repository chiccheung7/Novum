package com.novum.tv.ui.screen.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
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
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.MediaDetail
import com.novum.tv.ui.component.NovumBrowseScaffold
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumMediaInfoBlock
import com.novum.tv.ui.component.NovumScrollableInfoDialog
import com.novum.tv.ui.component.NovumSkeletonDetail
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.component.backdropRequestSize
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.delay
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
            .background(NovumPalette.Ink),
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
                        onPlay = onPlay,
                        onSelectEpisode = viewModel::selectEpisode,
                        onOpenPerson = onOpenPerson,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onConsumeFavoriteFailure = viewModel::consumeFavoriteFailure,
                        onTogglePlayed = viewModel::togglePlayed,
                        onConsumePlayedFailure = viewModel::consumePlayedFailure,
                        onMarkSeasonPlayed = viewModel::markSeasonPlayed,
                        onSelectSeason = viewModel::selectSeason,
                        onRetryEpisodes = viewModel::retryEpisodes,
                        onRememberVersion = viewModel::rememberVersion,
                    )
                }
            }
        }
    }
}

/**
 * 详情主内容区。电影信息区与演职员随 [NovumBrowseScaffold] 滚动；剧集的信息与
 * 操作区固定在顶部，选集和演职员单独滚动，确保浏览分集时预览始终可见。
 *
 * 选集焦点时信息块与背景预览当前分集，离开选集行后回到剧集信息。
 * 有 ClearLogo 时用 logo 替代文字标题；焦点浏览不会触发播放，按 OK 才起播。
 *
 * 焦点路径：播放 → 从头播放（有进度时）→ 收藏 → 标为已看 → 简介（有截断时）→ 版本（有多版本时）→ 分集行。
 * 简介正文不可聚焦，演职员头像可进入人物作品页。
 *
 * 电影页操作行以下没有可聚焦内容，上下键用于翻页滚动。
 * 剧集页仍交给焦点系统去选集。翻页滚动是页面知识，留在本层。
 */
@Composable
private fun DetailBody(
    data: MediaDetail,
    state: DetailUiState,
    onPlay: (itemId: String, startPositionMs: Long?, mediaSourceId: String?) -> Unit,
    onSelectEpisode: (String) -> Unit,
    onOpenPerson: (personId: String, personName: String) -> Unit,
    onToggleFavorite: () -> Unit,
    onConsumeFavoriteFailure: () -> Unit,
    /** 参数 = 单集 id（剧集标记当前集）；null = 整个条目（电影）。 */
    onTogglePlayed: (String?) -> Unit,
    onConsumePlayedFailure: () -> Unit,
    onMarkSeasonPlayed: (Boolean) -> Unit,
    onSelectSeason: (String) -> Unit,
    onRetryEpisodes: () -> Unit,
    onRememberVersion: (String) -> Unit,
) {
    // 首焦落播放按钮；抓焦交给骨架内的 [NovumInitialFocus]，等待焦点目标挂载。
    val playFocus = remember { FocusRequester() }

    // 当前集：手动选中的集优先，否则使用默认播放目标集。
    // 操作行图标、版本候选与页面背景都跟着它；电影为 null
    val currentEpisode = state.currentEpisode
    // 当前选中卡的焦点索取器。
    val contextEpisodeFocus = remember { FocusRequester() }
    var episodePreviewActive by remember(data.id) {
        mutableStateOf(state.episodeContextFromEntry)
    }
    val previewEpisode = currentEpisode.takeIf { episodePreviewActive }
    var informationHasFocus by remember { mutableStateOf(false) }
    var failedBackdrops by remember(data.id) { mutableStateOf(emptySet<String>()) }

    // 从继续观看入口直达当前集时，将首焦交给播放按钮；等待一帧让按钮进入焦点树。
    // 用户在页面内选集时 fromEntry=false，焦点保持在选集卡上。
    LaunchedEffect(state.episodeContextId, state.episodeContextFromEntry) {
        if (state.episodeContextId != null && state.episodeContextFromEntry) {
            withFrameNanos { }
            runCatching { playFocus.requestFocus() }
        }
    }

    // 选季后将焦点落到新季第一未看集。
    // 只在**用户主动切季**时武装，首次加载的分集不能抢走播放按钮的首焦
    var focusEpisodeAfterSeasonSwitch by remember { mutableStateOf(false) }
    val seasonSwitched = { seasonId: String ->
        focusEpisodeAfterSeasonSwitch = true
        onSelectSeason(seasonId)
    }
    val episodeFocus = remember { FocusRequester() }
    // 选季浮层状态。
    var seasonMenuOpen by remember { mutableStateOf(false) }
    val selectedSeason = state.seasons.firstOrNull { it.id == state.selectedSeasonId }
    // 整季标记菜单由已看/未看图标的菜单键或长按 OK 呼出。长按进入时吞掉松手事件，
    // 避免直接触发首行「标记整季为已看」。
    var seasonMarkMenuOpen by remember { mutableStateOf(false) }
    var seasonMarkByLongPress by remember { mutableStateOf(false) }
    var overviewText by remember(data.id) { mutableStateOf("") }
    var overviewOpen by remember(data.id, data.overview) { mutableStateOf(false) }
    var overviewOverflows by remember(data.id, data.overview) { mutableStateOf(false) }
    var previewOverviewOverflows by remember(currentEpisode?.id) { mutableStateOf(false) }

    // 版本选择浮层：优先视频质量为「每次询问」时点击播放先弹出；长按播放或从头播放可手动选版本。
    // 携带待起播位置（null 续播规则 / 0 从头），选中即按该版本起播。
    // 长按进入时吞掉松手事件，避免直接选择首项。
    var versionPickAtMs by remember { mutableStateOf<Long?>(null) }
    var versionPickOpen by remember { mutableStateOf(false) }
    var versionPickByLongPress by remember { mutableStateOf(false) }
    var versionPickTargetId by remember { mutableStateOf(data.id) }
    var versionPickOptions by remember { mutableStateOf<List<MediaVersionOption>>(emptyList()) }
    var versionPickTitlePrefix by remember { mutableStateOf(data.title) }
    val openVersionPick: (Episode?, Boolean, Long?) -> Unit = { episode, byLongPress, startMs ->
        versionPickAtMs = startMs
        versionPickByLongPress = byLongPress
        versionPickTargetId = episode?.id ?: data.id
        versionPickOptions = episode?.versions ?: data.versions
        versionPickTitlePrefix = episode?.let { ep ->
            "${data.title} · S%02dE%02d".format(ep.seasonIndex, ep.index)
        } ?: data.title
        versionPickOpen = true
    }
    // 播放点击：多版本 +「每次询问」→ 先弹版本层；否则按设置档/服务端默认直接播。
    // 目标集显式传入，分集卡一次确认即可起播，且不会在焦点状态异步更新时误播旧集。
    val requestPlay: (Episode?, Long?, Boolean) -> Unit = { episode, startMs, byLongPress ->
        val targetId = episode?.id ?: data.id
        val candidates = episode?.versions ?: data.versions
        if (
            candidates.size > 1 &&
            (byLongPress || state.versionStrategy.equals(ASK_STRATEGY, ignoreCase = true))
        ) {
            openVersionPick(episode, byLongPress, startMs)
        } else {
            onPlay(targetId, startMs, null)
        }
    }
    val actionRequestPlay: (Long?) -> Unit = { startMs -> requestPlay(currentEpisode, startMs, false) }
    // 长按时为多版本播放提供一次性选择入口。
    val longPressPick: ((Long?) -> Unit)? = if ((currentEpisode?.versions ?: data.versions).size > 1) {
        { startMs -> requestPlay(currentEpisode, startMs, true) }
    } else {
        null
    }

    val listState = rememberLazyListState()
    // 电影页翻页前的焦点探测
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    // 分集双列行：切季后焦点要落到第一未看集（无则第一集）
    val firstUnplayedId = remember(state.episodes) {
        (state.episodes.firstOrNull { !it.played } ?: state.episodes.firstOrNull())?.id
    }
    val scrollStepPx = with(LocalDensity.current) { DETAIL_SCROLL_STEP.roundToPx() }
    // 翻页配速摘除（全站无配速统一），repeat 逐发放行即时位移
    // 「简介/演职员」本身不可聚焦。方向键语义（焦点优先 + 死路兜底）：
    // 先问焦点系统能否移动，能移就交给它（不消费）——电影页下方无焦点目标
    // 上下键实际走翻页滚动；剧集页行间移动由焦点系统完成。
    // 探测失败 ≠ 死路——焦点在页面下方时，上方行（操作行/分集行）可能
    // 已被 LazyColumn 释放，此时 moveFocus 与系统兜底是同一套几何搜索、双双失败
    // = 按键无反应。改为落入翻页滚动，把目标行重新组合出来，下一按探测即可命中。

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                when (event.key) {
                    // 焦点优先：先 moveFocus 探测；成功则消费（防双动作）。
                    // 失败时统一翻页滚动兜底。
                    Key.DirectionDown -> {
                        if (data.isSeries && informationHasFocus && currentEpisode != null) {
                            val restored = runCatching { contextEpisodeFocus.requestFocus() }.getOrDefault(false)
                            if (restored) return@onPreviewKeyEvent true
                        }
                        // moveFocus 返回 Boolean、不抛——去掉无效 runCatching
                        val moved = focusManager.moveFocus(FocusDirection.Down)
                        if (moved) return@onPreviewKeyEvent true
                        if (!listState.canScrollForward) return@onPreviewKeyEvent false
                        scope.launch { listState.scrollBy(scrollStepPx.toFloat()) }
                        true
                    }

                    Key.DirectionUp -> {
                        val moved = focusManager.moveFocus(FocusDirection.Up)
                        if (moved) return@onPreviewKeyEvent true
                        if (!listState.canScrollBackward) return@onPreviewKeyEvent false
                        scope.launch { listState.scrollBy(-scrollStepPx.toFloat()) }
                        true
                    }

                    else -> false
                }
            },
    ) {
        // 背景：全出血一层渲染 + 双向遮罩——左侧压暗保证信息区可读。
        // 选集获得焦点时优先显示该集截图/主视觉，并用短交叉淡化避免 D-pad
        // 左右移动时整张背景突然闪切；缺图时稳定回退到季/剧级主视觉。
        val backdrop = detailBackdropUrl(data, previewEpisode, failedBackdrops)
        Crossfade(
            targetState = backdrop,
            animationSpec = tween(BACKDROP_CROSSFADE_MS),
            label = "detail-backdrop",
            modifier = Modifier.fillMaxSize(),
        ) { url ->
            if (url != null) {
                NovumImage(
                    url = url,
                    contentDescription = null,
                    requestSize = backdropRequestSize(
                        windowSize = LocalWindowInfo.current.containerSize,
                        density = LocalDensity.current,
                    ),
                    onLoadState = { success -> if (!success) failedBackdrops = failedBackdrops + url },
                    modifier = Modifier.fillMaxSize().testTag("detail-backdrop:" + url),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().background(NovumPalette.Ink))
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to NovumPalette.Ink.copy(alpha = 0.55f),
                        0.42f to NovumPalette.Ink.copy(alpha = 0.35f),
                        0.72f to NovumPalette.Ink.copy(alpha = 0.2f),
                        1f to NovumPalette.Ink.copy(alpha = 0.08f),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to NovumPalette.Ink.copy(alpha = 0.32f),
                        0.45f to NovumPalette.Ink.copy(alpha = 0.45f),
                        1f to NovumPalette.Ink.copy(alpha = 0.92f),
                    ),
                ),
        )

        val information: @Composable (Modifier) -> Unit = { infoModifier ->
            Column(
                modifier = infoModifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        informationHasFocus = it.hasFocus
                        if (it.hasFocus) episodePreviewActive = false
                    }
                    .focusGroup()
                    .padding(
                        start = NovumDimens.SafeHorizontal,
                        end = NovumDimens.SafeHorizontal,
                        // 剧集采用紧凑的安全区起点，为540画布下的整行分集留空间。
                        top = if (data.isSeries) NovumDimens.SafeVertical else DETAIL_INFO_TOP_INSET,
                        bottom = if (data.isSeries) 12.dp else NovumDimens.SafeVertical,
                    ),
            ) {
                val infoOverview = previewEpisode?.overview?.takeIf(String::isNotBlank) ?: data.overview
                if (data.isSeries) {
                    SeriesPreviewInfo(
                        data = data,
                        state = state,
                        episode = previewEpisode,
                        overview = infoOverview,
                        onOverviewOverflowChanged = {
                            overviewOverflows = it
                            if (previewEpisode != null) previewOverviewOverflows = it
                        },
                    )
                } else {
                    NovumMediaInfoBlock(
                        title = data.title,
                        logoUrl = data.logoUrl,
                        titleMaxLines = 2,
                        metaParts = detailMetaParts(data, seasonCount = 0),
                        genreTags = data.genres.take(GENRE_TAGS_COUNT),
                        formatBadges = buildList {
                            addAll(data.videoFormats)
                            data.audioProfile?.let { add(it) }
                            data.audioFormat?.let(::audioBadgeLabel)?.let { add(it) }
                        },
                        overview = infoOverview,
                        onOverviewOverflowChanged = { overviewOverflows = it },
                    )
                }
                Spacer(modifier = Modifier.height(if (data.isSeries) 16.dp else 26.dp))
                Box(Modifier.onPreviewKeyEvent { event ->
                    if (data.isSeries && event.type == KeyEventType.KeyDown &&
                        event.key == Key.DirectionDown && currentEpisode != null
                    ) {
                        runCatching { contextEpisodeFocus.requestFocus() }.getOrDefault(false)
                    } else false
                }) {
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
                        onOpenOverview = if (overviewOverflows || (data.isSeries && previewOverviewOverflows)) ({
                            overviewText = if (data.isSeries && state.episodeContextId != null) {
                                currentEpisode?.overview?.takeIf(String::isNotBlank) ?: data.overview.orEmpty()
                            } else infoOverview.orEmpty()
                            overviewOpen = true
                        }) else null,
                        onChooseVersion = if ((currentEpisode?.versions ?: data.versions).size > 1) {
                            { openVersionPick(currentEpisode, false, null) }
                        } else {
                            null
                        },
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
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
        Column(Modifier.fillMaxSize()) {
            // 剧集预览固定在顶部；分集焦点触发的 bring-into-view 只滚动下方内容，
            // 左右选集时不会把正在更新的标题与简介一起卷出屏幕。
            if (data.isSeries) information(Modifier)
            NovumBrowseScaffold(
                modifier = Modifier.weight(1f),
                listState = listState,
                firstFocus = playFocus,
                focusEpoch = data.id,
                backgroundColor = Color.Transparent,
            ) {
                if (!data.isSeries) {
                    row(key = "info") { information(Modifier) }
                }
                // 选集（剧集专用）。简介显示在固定预览区，卡片保留集号、图像和观看状态。
                if (data.isSeries) {
                    row(key = "episodes") {
                        EpisodeStrip(
                            episodes = state.episodes,
                            episodesEmpty = state.episodes.isEmpty() && !state.episodesFailed && !state.episodesLoading,
                            episodesFailed = state.episodesFailed,
                            episodesLoading = state.episodesLoading,
                            firstUnplayedId = firstUnplayedId,
                            // 锚点：NextUp 当前集优先（服务端确定的「正在看」）；
                            // 无 NextUp 提示时才回落到首个有进度的集。
                            // 反过来的话，早期留下的一点进度会把行首抢到旧集。
                            anchorEpisodeId = state.currentEpisodeId
                                ?: state.episodes.firstOrNull { it.progressRatio != null }?.id,
                            // 已选集或默认播放集显当前描边，焦点浏览时同步预览信息。
                            selectedEpisodeId = currentEpisode?.id,
                            // 剧集 clearlogo 挂每张卡图左上角（同剧共用一张）
                            logoUrl = data.logoUrl,
                            episodeFocus = episodeFocus,
                            contextFocus = contextEpisodeFocus,
                            requestFirstUnplayedFocus = focusEpisodeAfterSeasonSwitch,
                            onFirstUnplayedFocused = { focusEpisodeAfterSeasonSwitch = false },
                            // 焦点落到卡上即刷新该集信息；OK 一次直接起播卡片对应集。
                            onFocusSelect = { episodeId ->
                                episodePreviewActive = true
                                onSelectEpisode(episodeId)
                            },
                            selectedSeason = selectedSeason.takeIf { state.seasons.size > 1 },
                            onOpenSeasonMenu = { seasonMenuOpen = true },
                            onCardClick = { episodeId ->
                                state.episodes.firstOrNull { it.id == episodeId }?.let { episode ->
                                    requestPlay(episode, null, false)
                                }
                            },
                            onRetry = onRetryEpisodes,
                            upFocus = playFocus,
                            onPreviewActiveChanged = { episodePreviewActive = it },
                            showOverviewOnCards = false,
                        )
                    }
                }

                // 演职员：当前季优先（分季换角/客串），季级无数据回落剧集级；电影恒条目级。
                val cast = state.seasonCast?.takeIf { it.isNotEmpty() } ?: data.cast
                if (cast.isNotEmpty()) {
                    row(key = "cast") {
                        CastRow(cast = cast, onOpenPerson = onOpenPerson)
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

        // 版本选择浮层由「每次询问」策略或长按播放/从头播放呼出。
        // 选中后按该版本起播，并写入条目级记忆：下次直接播放会沿用该版本。
        if (versionPickOpen && versionPickOptions.size > 1) {
            VersionDialog(
                versions = versionPickOptions,
                titlePrefix = versionPickTitlePrefix,
                // 高亮上一次记忆的版本；没有记忆时 VersionDialog 回落首项
                selectedId = state.rememberedMediaSourceId,
                onSelect = { sourceId ->
                    versionPickOpen = false
                    onRememberVersion(sourceId)
                    onPlay(versionPickTargetId, versionPickAtMs, sourceId)
                },
                onDismiss = { versionPickOpen = false },
                // 长按进入：吞掉「松手」那一下 OK（直接选中播放）
                awaitKeyRelease = versionPickByLongPress,
            )
        }
    }
}

/** 题材标签数：与首页 Hero 同款取前 2。 */
private const val GENRE_TAGS_COUNT = 2

/** 收藏失败内联提示的展示时长。 */
private const val FAVORITE_FAILED_NOTICE_MS = 3_000L

/** 「优先视频质量」策略值：每次询问（多版本时播放前弹版本选择层）。 */
private const val ASK_STRATEGY = "ask"

/** 分集预览背景切换时长；足够表达焦点移动，又不会拖慢连续浏览。 */
private const val BACKDROP_CROSSFADE_MS = 220

/** 详情页翻页步长：约半屏，保证每按一次都能看到新的整段内容。 */
private val DETAIL_SCROLL_STEP = 340.dp


/** 详情信息区顶部留白（主流详情页标题区起始 ≈10% 视口高的保守档）。 */
private val DETAIL_INFO_TOP_INSET = 54.dp

/** 固定的剧集预览信息；主剧名持续可见，分集语境只替换下方信息。 */
@Composable
private fun SeriesPreviewInfo(
    data: MediaDetail,
    state: DetailUiState,
    episode: Episode?,
    overview: String?,
    onOverviewOverflowChanged: (Boolean) -> Unit,
) {
    var logoFailed by remember(data.logoUrl) { mutableStateOf(false) }
    val showLogo = !data.logoUrl.isNullOrBlank() && !logoFailed
    Column(Modifier.widthIn(max = 484.dp).testTag("detail-preview")) {
        if (showLogo) {
            NovumImage(
                url = data.logoUrl,
                contentDescription = data.title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                modifier = Modifier.width(320.dp).height(52.dp).testTag("detail-preview-logo"),
                onLoadState = { if (!it) logoFailed = true },
            )
        } else {
            Text(
                text = data.title,
                style = NovumType.Section,
                color = NovumPalette.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(if (showLogo) 8.dp else 4.dp))
        Text(
            text = episode?.let(::episodeDisplayTitle)
                ?: detailMetaParts(
                    data,
                    seasonCount = state.seasons.size,
                    watchedEpisodeCount = state.watchedEpisodeCount,
                    totalEpisodeCount = state.totalEpisodeCount,
                ).joinToString(" · "),
            style = NovumType.BodyStrong,
            color = NovumPalette.Paper,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("detail-preview-title"),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = episode?.let { episodeMetaParts(it).joinToString(" · ") }
                ?: buildList {
                    addAll(data.genres.take(GENRE_TAGS_COUNT))
                    addAll(data.videoFormats)
                    data.audioProfile?.let(::add)
                    data.audioFormat?.let(::audioBadgeLabel)?.let(::add)
                }.joinToString(" · "),
            style = NovumType.Caption,
            color = NovumPalette.PaperMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("detail-preview-meta"),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = overview.orEmpty(),
            style = NovumType.Synopsis,
            color = NovumPalette.PaperMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { onOverviewOverflowChanged(it.hasVisualOverflow) },
            modifier = Modifier.heightIn(min = 40.dp).testTag("detail-preview-overview"),
        )
    }
}

/** 分集截图优先；图片缺失时回落到分集所属剧集主视觉，再到详情图片。 */
internal fun detailBackdropUrl(
    data: MediaDetail,
    episode: Episode?,
    failedUrls: Set<String> = emptySet(),
): String? = listOf(episode?.imageUrl, episode?.seriesWideUrl, data.backdropUrl, data.posterUrl)
    .firstOrNull { !it.isNullOrBlank() && it !in failedUrls }

/** 信息块中显示的分集标题。 */
internal fun episodeDisplayTitle(episode: Episode): String =
    "S%02dE%02d · %s".format(episode.seasonIndex, episode.index, episode.title)

/** 当前分集元信息，优先提供时长和观看状态。 */
@Composable
private fun episodeMetaParts(episode: Episode): List<String> = buildList {
    episode.runtimeMinutes?.takeIf { it > 0 }?.let {
        add(stringResource(R.string.detail_minutes, it))
    }
    episode.progressRatio?.let { progress ->
        episode.runtimeMinutes?.let { runtime ->
            add(
                stringResource(
                    R.string.detail_episode_remaining,
                    ((runtime * (1f - progress)).toInt()).coerceAtLeast(1),
                ),
            )
        }
    } ?: add(
        stringResource(
            if (episode.played) R.string.detail_episode_played else R.string.detail_episode_unplayed,
        ),
    )
    episode.audioProfile?.let(::add)
    episode.audioFormat?.let(::audioBadgeLabel)?.let(::add)
}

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
