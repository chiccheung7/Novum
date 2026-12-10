package com.novum.tv.ui.screen.home

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.state.ExitConfirmGate
import com.novum.tv.core.state.UiState
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.component.novumVisibleTabContentInset
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumBrowseScaffold
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 首页：应用第一屏。
 *
 * 首页由顶栏、Hero、继续观看行和各媒体库内容行组成，内容置于全屏背景之上。
 * 顶栏固定在内容上方；内容与关键控件使用 [NovumDimens.SafeHorizontal] 对齐。
 *
 * 交互约定：
 * - 进入页面首焦落在 Hero 播放 CTA；无 Hero 时回落到继续观看卡或首个分库卡。
 * - 顶栏固定在内容上方；从内容区按上键可自然回到顶栏。
 * - 从详情或播放页返回时，静默刷新继续观看和收藏状态。
 * - 内容区按 Back 滚回顶部并聚焦 Hero 播放 CTA；焦点已在 CTA（或无 Hero）时触发二次退出。
 * - 卡片点击进入详情；Hero 播放 CTA 直接播放电影/分集，剧集先解析默认播放集。
 *
 * 同包分区件：[FullScreenBackdrop]（全屏背景，HomeBackdrop.kt）、[HeroSection]（信息块与双 CTA，HomeHero.kt）、
 * [HomeSectionRow]/[HomeLatestSection]/[EntryCard]（内容行族，HomeSections.kt）。
 *
 * @param onOpenDetail 打开条目详情页。
 * @param onPlay 直接起播回调（参数为电影或具体分集 id，沿用播放器的续播规则）。
 * @param onOpenSeriesResume 继续观看行的剧集卡直达集级语境：
 *  参数为剧集 id，导航层带 focusCurrentEpisode=true 进详情页；电影条目仍走
 *  [onOpenDetail]。null 时继续观看行整体回落 [onOpenDetail]（预览/测试用）。
 * @param onNavigateTab 顶栏页签导航回调。
 * @param onOpenLibrary 打开某个媒体库的网格页（「查看全部」），参数为库 id 与名称。
 * @param viewModel 页面 ViewModel。
 */
@Composable
fun HomeScreen(
    onOpenDetail: (String) -> Unit,
    onPlay: (String) -> Unit,
    onNavigateTab: (NovumNavTab) -> Unit,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSeriesResume: ((String) -> Unit)? = null,
    onReauthenticate: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val feedState by viewModel.feed.collectAsStateWithLifecycle()
    val focusEpoch by viewModel.focusEpoch.collectAsStateWithLifecycle()
    val reauthenticating by viewModel.reauthenticating.collectAsStateWithLifecycle()
    val reauthenticationError by viewModel.reauthenticationError.collectAsStateWithLifecycle()
    // Back 二次退出要 finish Activity（组合期取一次，非读资源）
    val context = LocalContext.current

    // 回到首页时向服务器静默确认：在详情页标为已看/
    // 收藏后回到首页，继续观看栏/收藏态要立刻与服务器对齐；不进 Loading 态
    val lifecycleOwner = LocalLifecycleOwner.current
    var isHomeResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    isHomeResumed = true
                    viewModel.refresh()
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    isHomeResumed = false
                    viewModel.cancelHeroPlayback()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.cancelHeroPlayback()
        }
    }

    val toastSink = LocalNovumToast.current
    val heroPlaybackError by viewModel.heroPlaybackError.collectAsStateWithLifecycle()
    val heroPlaybackErrorMessage = heroPlaybackError?.userMessage()
    LaunchedEffect(heroPlaybackError) {
        if (heroPlaybackErrorMessage != null) {
            toastSink.show(heroPlaybackErrorMessage)
            viewModel.consumeHeroPlaybackError()
        }
    }
    val exitGate = remember { ExitConfirmGate() }
    // 文案在组合期解析，回调里不再读资源
    val exitHint = stringResource(R.string.home_exit_confirm)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    // 首焦落点由页面提升持有：Back 分层与骨架首焦共用同一条 requester 链
    val firstFocus = remember { FocusRequester() }
    var heroPlayHasFocus by remember { mutableStateOf(false) }
    var heroPresentationAvailable by remember { mutableStateOf(false) }

    // 首页 Back 分层：内容区先「回顶 + 焦点回 Hero 播放 CTA」，焦点已在播放
    // CTA（或无 Hero）才走二次退出——误按一次返回不会直接丢会话。
    BackHandler {
        // 首页尚未完成首屏加载时没有可恢复的焦点目标；继续走回顶和二次
        // 退出门会把骨架页留在屏幕上，用户需要额外按两次返回才能离开。
        // 此时直接结束 Activity，避免从其他页签返回首页骨架后再次叠加退出层。
        if (feedState is UiState.Loading) {
            context.findActivity()?.finish()
            return@BackHandler
        }
        val heroAvailable = feedState is UiState.Success && heroPresentationAvailable
        if (heroPlayHasFocus || !heroAvailable) {
            if (exitGate.onBack(SystemClock.uptimeMillis())) {
                context.findActivity()?.finish()
            } else {
                toastSink.show(exitHint)
            }
        } else {
            scope.launch {
                // 回顶手感：从列表深处 animateScrollToItem 会跨大量
                // 未组合 item，动画漫长且易被中途取消。
                // 改为「两段式」：先瞬时跳到接近顶部（保留一屏距离），再播一段
                // 短动画落位——总时长可控、Hero 行必然重新组合。
                val firstVisible = listState.firstVisibleItemIndex
                if (firstVisible > BACK_TO_TOP_INSTANT_THRESHOLD) {
                    listState.scrollToItem(BACK_TO_TOP_INSTANT_TARGET)
                }
                runCatchingSuspend { listState.animateScrollToItem(0) }
                repeat(FOCUS_REQUEST_FRAMES) {
                    if (runCatching { firstFocus.requestFocus() }.getOrDefault(false)) return@launch
                    withFrameNanos { }
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().background(NovumPalette.Ink)) {
        when (val state = feedState) {
            is UiState.Success -> HomeContent(
                feed = state.data,
                focusEpoch = focusEpoch,
                onOpenDetail = onOpenDetail,
                onOpenSeriesResume = onOpenSeriesResume,
                onPlay = { entry -> viewModel.playHero(entry, onPlay) },
                onOpenLibrary = onOpenLibrary,
                onNavigateTab = onNavigateTab,
                firstFocus = firstFocus,
                isPageVisible = isHomeResumed,
                onHeroPlayFocusChanged = { heroPlayHasFocus = it },
                onHeroAvailabilityChanged = { heroPresentationAvailable = it },
                listState = listState,
                showCalendar = viewModel.nativeFeaturesAvailable,
            )

            // 首屏用骨架屏而不是「正在加载…」：结构先到位，图片到达时不跳版
            UiState.Loading -> HomeSkeleton()

            else -> HomeStateView(
                state = state,
                onRetry = viewModel::load,
                onReturn = { context.findActivity()?.finish() },
                onReauthenticate = { viewModel.reauthenticate(onReauthenticate) },
                reauthenticating = reauthenticating,
                reauthenticationError = reauthenticationError,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/**
 * 首页主体内容。
 *
 * 公开以便 :app 的单元测试直接注入假数据渲染，绕开 ViewModel 与 Hilt
 * 业务代码不应直接调用它，页面入口是 [HomeScreen]。
 *
 * 使用 [NovumBrowseScaffold] 处理首焦、行下标和顶部留白。
 *
 * 顶栏由导航宿主固定；列表透明并叠放在全屏 [FullScreenBackdrop] 上。
 *
 * @param feed 聚合数据。
 * @param focusEpoch 首焦重锚版本号：load 成功后递增，驱动骨架重试首焦。
 * @param onOpenDetail 打开详情页（卡行/继续观看/详情 CTA 统一走这里）。
 * @param onOpenSeriesResume 继续观看行剧集卡直达集级语境（[HomeScreen] 同名参数）。
 * @param onPlay 播放当前 Hero 作品（保留其类型，供页面解析剧集播放目标）。
 * @param onOpenLibrary 打开媒体库网格（「查看全部」）。
 * @param onNavigateTab 顶栏页签导航回调。
 * @param firstFocus 首焦/回锚焦点索取器（由 [HomeScreen] 持有传入）：骨架首焦
 *  Hero 播放 CTA（有 Hero 时）、继续观看/首个分库行首卡（无 Hero 兜底）共用。
 * @param onHeroPlayFocusChanged Hero 播放 CTA 焦点变化回调（Back 分层状态）。
 * @param listState 外部注入的列表状态；首页 Back 处理需要将列表滚回顶部
 *  由 [HomeScreen] 持有并传入，单测直接渲染时用默认值。
 * @param isPageVisible 页面处于前台时允许 Hero 空闲轮播。
 */
@Composable
fun HomeContent(
    feed: HomeFeed,
    focusEpoch: Int = 0,
    onOpenDetail: (String) -> Unit,
    onOpenSeriesResume: ((String) -> Unit)? = null,
    onPlay: (HomeEntry) -> Unit,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    onNavigateTab: (NovumNavTab) -> Unit = {},
    firstFocus: FocusRequester = remember { FocusRequester() },
    onHeroPlayFocusChanged: ((Boolean) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    heroRotateIdleMs: Long = HERO_ROTATE_IDLE_MS,
    isPageVisible: Boolean = true,
    onHeroAvailabilityChanged: ((Boolean) -> Unit)? = null,
    showCalendar: Boolean = false,
) {
    val context = LocalContext.current
    val hostedNavigation = LocalNovumTabNavigation.current
    val standaloneTabFocus = remember { FocusRequester() }
    val topBarFocus = hostedNavigation?.selectedTabFocus ?: standaloneTabFocus

    // 预取后续 Hero 候选背景图；预取与显示共用解码尺寸以命中内存缓存。
    val density = LocalDensity.current
    // 预取尺寸取窗口实际像素：Configuration.screenWidthDp 在分屏/折叠态会失真（lint 亦禁）
    val windowSize = LocalWindowInfo.current.containerSize
    val heroPixelSize = heroBackdropPixelSize(windowSize, density)
    val heroPrefetchUrls = feed.hero.drop(1).take(HERO_PRELOAD_COUNT)
        .mapNotNull { it.backdropUrl ?: it.imageUrl }
        .filter { it.isNotBlank() }
        .distinct()
    LaunchedEffect(context, heroPrefetchUrls, heroPixelSize, isPageVisible) {
        if (!isPageVisible) return@LaunchedEffect
        val loader = SingletonImageLoader.get(context)
        heroPrefetchUrls.forEach { url ->
            // execute belongs to this effect: leaving Home or changing its sources/size
            // cancels unfinished work instead of leaving detached enqueue requests alive.
            launch {
                runCatchingSuspend {
                    loader.execute(
                        ImageRequest.Builder(context)
                            .data(url)
                            .size(heroPixelSize.width, heroPixelSize.height)
                            .build(),
                    )
                }
            }
        }
    }

    // 当前展示作品同时驱动背景和 Hero 信息块。
    // 状态不随 feed 实例重建：ON_RESUME 静默刷新返回新 HomeFeed 时，
    // 用户已轮播到的作品必须保留，否则返回首页会突然跳回第一张。
    var displayEntry by remember { mutableStateOf(feed.hero.firstOrNull()) }
    var heroRotateIndex by remember { mutableIntStateOf(0) }
    var settledBackdropUrl by remember { mutableStateOf<String?>(null) }
    var heroActionsHaveFocus by remember { mutableStateOf(false) }
    val currentBackdropUrl = displayEntry?.let { it.backdropUrl ?: it.imageUrl }
    SideEffect {
        onHeroAvailabilityChanged?.invoke(displayEntry != null)
    }
    LaunchedEffect(isPageVisible) {
        // Leaving and returning to Home starts a fresh normal countdown. The
        // focus node can remain mounted while its page is hidden, so clear the
        // extended confirmation window on both visibility transitions.
        heroActionsHaveFocus = false
    }

    LaunchedEffect(feed.hero, heroActionsHaveFocus) {
        val heroes = feed.hero
        val current = displayEntry
        val matchedIndex = current?.let { entry -> heroes.indexOfFirst { it.id == entry.id } } ?: -1
        // 普通更新可补同一作品的元信息，但不能改掉用户正准备确认的作品。
        // 即使候选变空，仍保留这组焦点节点，失焦后再移除。
        if (heroActionsHaveFocus && current != null) {
            if (matchedIndex >= 0) {
                heroRotateIndex = matchedIndex
                displayEntry = heroes[matchedIndex]
            }
            return@LaunchedEffect
        }
        if (heroes.isEmpty()) {
            if (!heroActionsHaveFocus) displayEntry = null
            heroRotateIndex = 0
            return@LaunchedEffect
        }
        heroRotateIndex = matchedIndex.takeIf { it >= 0 } ?: heroRotateIndex.coerceIn(0, heroes.lastIndex)
        displayEntry = heroes[heroRotateIndex]
    }

    // 用户操作信号：任何按键 +1（轮播计时重置；DPAD 导航本身就是按键事件）
    var interactionTick by remember { mutableIntStateOf(0) }

    // 聚焦操作时留出更长的确认时间，仍在到期后继续轮播。
    // 按键或进出操作区会重新计时；静默数据更新只在此期间保留确认目标。
    LaunchedEffect(
        feed.hero,
        isPageVisible,
        heroActionsHaveFocus,
        displayEntry?.id,
        currentBackdropUrl,
        heroRotateIdleMs,
    ) {
        if (!isPageVisible || feed.hero.isEmpty() ||
            feed.hero.size == 1 && feed.hero.single().id == displayEntry?.id
        ) return@LaunchedEffect
        // 在协程内观察按键计数：长按方向键只取消计时，不让整个首页随 repeat 重组。
        snapshotFlow { interactionTick }.collectLatest {
            awaitHeroRotationInterval(
                settledBackdropUrl = snapshotFlow { settledBackdropUrl },
                currentBackdropUrl = currentBackdropUrl,
                intervalMs = heroRotationInterval(heroRotateIdleMs, heroActionsHaveFocus),
            )
            val currentIndex = feed.hero.indexOfFirst { it.id == displayEntry?.id }
            heroRotateIndex = if (currentIndex >= 0) (currentIndex + 1) % feed.hero.size else 0
            displayEntry = feed.hero[heroRotateIndex]
        }
    }

    // 背景视差、变暗和溶解由 Hero 行位移驱动。
    val backdropDensity = LocalDensity.current
    val backdropDriftPx = remember(backdropDensity) { with(backdropDensity) { BACKDROP_DRIFT_DP.toPx() } }
    // 与列表滚动位置一起恢复几何；详情返回时列表可能已经滚到 Hero 中段，不能等到绝对顶部才显示背景。
    val heroRestTopPx = rememberSaveable(backdropDensity.density) { mutableFloatStateOf(Float.NaN) }
    val heroRestBottomPx = rememberSaveable(backdropDensity.density) { mutableFloatStateOf(Float.NaN) }
    val defaultHeroTop = with(backdropDensity) {
        0.dp.toPx()
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            val hero = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == HERO_ROW_KEY }
            hero?.let {
                recoverHeroRestBounds(
                    heroOffset = it.offset,
                    heroHeight = it.size,
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
                    savedRestTop = heroRestTopPx.floatValue,
                    defaultRestTop = defaultHeroTop,
                )
            }
        }.collect { hero ->
            if (hero != null) {
                heroRestTopPx.floatValue = hero.first
                heroRestBottomPx.floatValue = hero.second
            }
        }
    }
    // 派生背景联动进度，绘制层和可见性判断共用该状态。
    // 视差死区：16dp——横向移焦点的纵向微抖远小于此值
    // 而正常纵向滚动一行的行程是它的 10 倍以上，软斜坡平移不损观感
    val backdropDeadZonePx = remember(backdropDensity) {
        with(backdropDensity) { BACKDROP_DEAD_ZONE_DP.toPx() }
    }
    val backdropProgressState = remember(listState, backdropDeadZonePx) {
        derivedStateOf {
            backdropProgress(
                listState = listState,
                heroRestTopPx = heroRestTopPx.floatValue,
                heroRestBottomPx = heroRestBottomPx.floatValue,
                backdropDeadZonePx = backdropDeadZonePx,
            )
        }
    }
    val backdropGone by remember(backdropProgressState) {
        derivedStateOf {
            backdropProgressState.value.let { (f, g) -> f >= 1f && g >= 1f }
        }
    }

    // 首焦落点：Hero 播放按钮 → 继续观看第一卡 → 第一个分类行首卡；
    // 静默刷新不递增 focusEpoch，避免网络返回时抢走用户焦点。
    val fallbackToResume = displayEntry == null
    val fallbackToLatest = displayEntry == null && feed.resume == null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    interactionTick++
                }
                false // 不消费：只做操作侦测
            },
    ) {
        // ---- 背景层：Hero 存在即常驻，自管理视差/变暗/溶解；滚深处整组
        //      alpha=0 时停止渲染（回顶自动恢复）----
        if (!backdropGone && displayEntry != null) {
            FullScreenBackdrop(
                entry = displayEntry,
                progress = backdropProgressState,
                driftPx = backdropDriftPx,
                onBackdropSettled = { url ->
                    // Crossfade retains the old image briefly; ignore its late load result.
                    if (url == currentBackdropUrl) settledBackdropUrl = url
                },
            )
        }

        NovumBrowseScaffold(
            listState = listState,
            topInset = if (displayEntry != null) 0.dp else novumTabContentInset(),
            focusTopMargin = novumVisibleTabContentInset() + NovumDimens.FocusBleed,
            firstFocus = firstFocus,
            focusEpoch = focusEpoch,
            enter = true,
            backgroundColor = Color.Transparent,
        ) {
            if (displayEntry != null) {
                row(key = HERO_ROW_KEY) {
                    // Hero 是首屏内容；顶部安全线由宿主固定导航层统一保留。
                    Box {
                        HeroSection(
                            entry = displayEntry,
                            onPlay = onPlay,
                            onDetail = onOpenDetail,
                            firstFocus = firstFocus,
                            onPlayFocused = onHeroPlayFocusChanged,
                            onActionFocusChanged = { heroActionsHaveFocus = it },
                            topBarFocus = topBarFocus,
                            pageIndex = heroRotateIndex,
                            pageCount = feed.hero.size,
                            onPageChange = { index ->
                                feed.hero.getOrNull(index)?.let { entry ->
                                    heroRotateIndex = index
                                    displayEntry = entry
                                    interactionTick++
                                }
                            },
                        )
                    }
                }
            }
            feed.resume?.let { resumeRow ->
                row(key = resumeRow.id) {
                    HomeSectionRow(
                        row = resumeRow,
                        showProgress = true,
                        showRating = false,
                        firstFocus = firstFocus.takeIf { fallbackToResume },
                        // 继续观看的意图是「回到那一集」：剧集卡直达集级语境
                        // 电影条目照旧走普通详情
                        onEntryClick = { entry ->
                            val seriesId = entry.seriesId
                            if (seriesId != null && onOpenSeriesResume != null) {
                                onOpenSeriesResume(seriesId)
                            } else {
                                onOpenDetail(seriesId ?: entry.id)
                            }
                        },
                    )
                }
            }
            rows(
                count = feed.latest.size,
                key = { index -> "latest_${feed.latest[index].libraryId}" },
                contentType = { "library-row" },
            ) { _, index ->
                HomeLatestSection(
                    row = feed.latest[index],
                    onOpenDetail = onOpenDetail,
                    onOpenLibrary = onOpenLibrary,
                    firstFocus = firstFocus.takeIf { fallbackToLatest && index == 0 },
                )
            }
        }
        if (hostedNavigation == null) {
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(horizontal = NovumDimens.SafeHorizontal, vertical = NovumDimens.SafeVertical),
            ) {
                NovumTopBar(
                    current = NovumNavTab.Home,
                    onNavigateTab = onNavigateTab,
                    showCalendar = showCalendar,
                    showWatchParty = showCalendar,
                    selectedTabFocus = topBarFocus,
                    contentFocus = firstFocus,
                )
            }
        }
    }
}

/**
 * Hero 候选预加载张数（跳过首张，它本来就可见）。
 * 沉浸列下背景图随焦点逐张消费：预取聚焦卡的相邻几张，左右扫卡零等待。
 */
private const val HERO_PRELOAD_COUNT = 4

/**
 * Back 回锚的索焦重试帧数：滚回顶部后 Hero 行需要一两帧才重新组合，
 * requester 尚无节点时索焦会抛错——按帧重试兜住组合时序。
 */
private const val FOCUS_REQUEST_FRAMES = 3

/**
 * Hero 自动轮播：当前背景图加载结束后，再静默等待 [HERO_ROTATE_IDLE_MS] 推进下一部作品。
 * 操作区聚焦时延长至 3 倍（18 秒）；任意按键重置计时，离开首页暂停，返回后重新计时。
 */
private const val HERO_ROTATE_IDLE_MS = 6_000L

/** 回顶时超过该行数就先瞬时跳近（避免长距离动画），再短动画落位。 */
private const val BACK_TO_TOP_INSTANT_THRESHOLD = 4

/** 瞬时跳到的目标行（留 1 行给动画）。 */
private const val BACK_TO_TOP_INSTANT_TARGET = 1

/** 设计预览：960×540dp 官方 TV 画布。 */
@Preview(name = "TV 1080p", widthDp = 960, heightDp = 540)
@Composable
private fun HomeScreenPreview() {
    val entry = HomeEntry(
        id = "1",
        title = "顺流逆流",
        subtitle = "2000 · 电影",
        imageUrl = null,
        backdropUrl = null,
        overview = "两名守卫护送要人穿越城市，各怀心思却不得不并肩作战。",
        rating = 7.8f,
        year = 2000,
        type = "Movie",
    )
    val repeatEntry = { index: Int ->
        entry.copy(id = "$index", title = "条目 $index")
    }
    val feed = HomeFeed(
        hero = List(6) { repeatEntry(it) },
        resume = HomeRow(
            id = HOME_ROW_RESUME,
            items = List(6) { repeatEntry(10 + it).copy(progress = 0.35f + it * 0.1f) },
        ),
        nextUp = null,
        latest = listOf(
            HomeLatestRow(libraryId = "l1", libraryName = "华语电影", items = List(8) { repeatEntry(30 + it) }),
        ),
    )
    NovumTheme {
        // 预览按首页真实结构：内容（含顶栏行）全部在列表流里
        HomeContent(
            feed = feed,
            onOpenDetail = {},
            onPlay = {},
            onOpenLibrary = { _, _ -> },
            onNavigateTab = {},
        )
    }
}

/**
 * 从 Compose 的 Context 里取出宿主 Activity（ContextWrapper 可能套了多层）。
 *
 * 用 findByActivity 而不是强转：Compose 拿到的 Context 通常是 ContextThemeWrapper，
 * 直接 `as Activity` 会抛 ClassCastException。
 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
