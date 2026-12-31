package com.novum.tv.ui.screen.home

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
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
import com.novum.tv.ui.component.COLUMN_BOTTOM_SETTLE_DEAD_ZONE
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumBrowseScaffold
import com.novum.tv.ui.component.POSTER_ASPECT
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// 下移到首个分库时，下一行标题也可能进入视口。按常见电视布局提前排到第二行。
private val HomeLibraryWindow = LazyLayoutCacheWindow(ahead = 480.dp)

/**
 * 首页：应用第一屏。
 *
 * 首页由 Hero、继续观看行和各媒体库内容行组成，内容置于全屏背景之上。
 * 导航宿主提供顶栏；内容与关键控件使用 [NovumDimens.SafeHorizontal] 对齐。
 *
 * 交互约定：
 * - 进入页面首焦落在 Hero 播放 CTA；无 Hero 时回落到继续观看卡或首个分库卡。
 * - 从推荐操作区按上进入当前顶栏页签。
 * - 从详情或播放页返回时，静默刷新继续观看和收藏状态。
 * - 内容区按 Back 滚回顶部并聚焦 Hero 播放 CTA；焦点已在 CTA（或无 Hero）时触发二次退出。
 * - 卡片点击进入详情；Hero 播放 CTA 直接播放电影/分集，剧集先解析默认播放集。
 *
 * 同包分区件：[FullScreenBackdrop]（全屏背景，HomeBackdrop.kt）、[HeroSection]（信息块与播放、详情、收藏，HomeHero.kt）、
 * [HomeSectionRow]/[HomeLatestSection]（内容行族，HomeSections.kt）。
 *
 * @param onOpenDetail 打开条目详情页。
 * @param onPlay 直接起播回调（参数为电影或具体分集 id，沿用播放器的续播规则）。
 * @param onOpenSeriesResume 继续观看行的剧集卡直达集级语境：
 *  参数为剧集 id，导航层带 focusCurrentEpisode=true 进详情页；电影条目仍走
 *  [onOpenDetail]。null 时继续观看行整体回落 [onOpenDetail]（预览/测试用）。
 * @param onOpenLibrary 打开某个媒体库的网格页（「查看全部」），参数为库 id 与名称。
 * @param viewModel 页面 ViewModel。
 * @param onContentReady 首屏数据与内容焦点就绪后通知启动报告，不等待图片下载。
 */
@Composable
fun HomeScreen(
    onOpenDetail: (String) -> Unit,
    onPlay: (String) -> Unit,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSeriesResume: ((String) -> Unit)? = null,
    onReauthenticate: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
    onContentReady: () -> Unit = {},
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
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    isHomeResumed = true
                    viewModel.onResumed()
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
    val added = stringResource(R.string.toast_favorite_added)
    val removed = stringResource(R.string.toast_favorite_removed)
    val failed = stringResource(R.string.detail_favorite_failed)
    LaunchedEffect(viewModel, toastSink, added, removed, failed) {
        viewModel.favoriteFeedback.collect { result ->
            val message = when (result.valueOrNull()) {
                true -> added
                false -> removed
                null -> failed
            }
            toastSink.show(message)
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
    BackHandler(enabled = isHomeResumed) {
        // 只有加载占位时一次返回即可退出，不额外叠加回顶和退出确认。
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

    // The initial request may replace HomeContent entirely with an empty or error page.
    Box(modifier.fillMaxSize().background(NovumPalette.Ink).guardLoadingConfirmation { feedState is UiState.Loading }) {
        when (val state = feedState) {
            // Keep the same list and confirmation key handler from the very first frame.
            UiState.Loading, is UiState.Success -> HomeContent(
                feed = (state as? UiState.Success)?.data ?: LoadingHomeFeed,
                focusEpoch = focusEpoch,
                onOpenDetail = onOpenDetail,
                onOpenSeriesResume = onOpenSeriesResume,
                onPlay = { entry -> viewModel.playHero(entry, onPlay) },
                onOpenLibrary = onOpenLibrary,
                firstFocus = firstFocus,
                isPageVisible = isHomeResumed,
                resolveResumeLogo = viewModel::resumeLogo,
                onHeroPlayFocusChanged = { heroPlayHasFocus = it },
                onHeroAvailabilityChanged = { heroPresentationAvailable = it },
                listState = listState,
                onFavorite = viewModel::toggleFavorite,
                onRetry = viewModel::load,
                onContentReady = onContentReady,
            )

            else -> {
                SideEffect { onContentReady() }
                HomeStateView(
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
}

/** Consume the entire press even if a different button is focused by the time OK is released. */
@Composable
private fun Modifier.guardLoadingConfirmation(loading: () -> Boolean): Modifier {
    var held by remember { mutableStateOf<Key?>(null) }
    return onPreviewKeyEvent { event ->
        val key = event.key
        if (key != Key.DirectionCenter && key != Key.Enter && key != Key.NumPadEnter) return@onPreviewKeyEvent false
        // A fresh press also recovers if the previous key-up went to another window.
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            held = key.takeIf { loading() }
        }
        if (held != key) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyUp) held = null
        true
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
 * 顶栏由导航宿主提供；列表透明并叠放在全屏 [FullScreenBackdrop] 上。
 *
 * @param feed 聚合数据。
 * @param focusEpoch 首焦重锚版本号：load 成功后递增，驱动骨架重试首焦。
 * @param onOpenDetail 打开详情页（卡行/继续观看/详情 CTA 统一走这里）。
 * @param onOpenSeriesResume 继续观看行剧集卡直达集级语境（[HomeScreen] 同名参数）。
 * @param onPlay 播放当前 Hero 作品（保留其类型，供页面解析剧集播放目标）。
 * @param onOpenLibrary 打开媒体库网格（「查看全部」）。
 * @param firstFocus 首焦/回锚焦点索取器（由 [HomeScreen] 持有传入）：骨架首焦
 *  Hero 播放 CTA（有 Hero 时）、继续观看/首个分库行首卡（无 Hero 兜底）共用。
 * @param onHeroPlayFocusChanged Hero 播放 CTA 焦点变化回调（Back 分层状态）。
 * @param listState 外部注入的列表状态；首页 Back 处理需要将列表滚回顶部
 *  由 [HomeScreen] 持有并传入，单测直接渲染时用默认值。
 * @param isPageVisible 页面处于前台时允许 Hero 空闲轮播。
 * @param onContentReady 推荐加载结束且内容获得焦点后通知一次，不等待图片下载。
 */
@Composable
fun HomeContent(
    feed: HomeFeed,
    focusEpoch: Int = 0,
    onOpenDetail: (String) -> Unit,
    onOpenSeriesResume: ((String) -> Unit)? = null,
    onPlay: (HomeEntry) -> Unit,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    firstFocus: FocusRequester = remember { FocusRequester() },
    onHeroPlayFocusChanged: ((Boolean) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    heroRotateIdleMs: Long = HERO_ROTATE_IDLE_MS,
    isPageVisible: Boolean = true,
    onHeroAvailabilityChanged: ((Boolean) -> Unit)? = null,
    onFavorite: (HomeEntry, (Boolean) -> Unit) -> Unit = { _, _ -> },
    resolveResumeLogo: (suspend (HomeEntry) -> String?)? = null,
    onRetry: () -> Unit = {},
    onContentReady: () -> Unit = {},
) {
    val contentHasFocus = remember { mutableStateOf(false) }
    // Initial layout and restored focus take priority over offscreen image work.
    // Rearm synchronously on each visibility change, then latch until Home leaves.
    val awaitingRows = feed.heroPending && feed.isEmpty
    val canPrefetch = isPageVisible && !awaitingRows
    var prefetchReady by remember(canPrefetch) { mutableStateOf(false) }
    LaunchedEffect(canPrefetch) {
        if (!canPrefetch) return@LaunchedEffect
        while (true) {
            snapshotFlow { contentHasFocus.value }.first { it }
            withFrameNanos { }
            if (contentHasFocus.value) {
                prefetchReady = true
                return@LaunchedEffect
            }
        }
    }
    val prefetchEnabled = canPrefetch && prefetchReady
    val pendingHero by rememberUpdatedState(feed.heroPending)
    val reportContentReady by rememberUpdatedState(onContentReady)
    LaunchedEffect(Unit) {
        snapshotFlow { !pendingHero && contentHasFocus.value }.first { it }
        // Keep observation outside composition so navigation does not recompose Home.
        withFrameNanos { }
        reportContentReady()
    }
    val hostedNavigation = LocalNovumTabNavigation.current
    val navigationScope = rememberCoroutineScope()
    var heroNavigationJob by remember { mutableStateOf<Job?>(null) }
    // On a detail return, start with the saved row's backdrop before focus is restored.
    var openedRow by rememberSaveable { mutableStateOf<String?>(null) }
    // 恢复焦点后 openedRow 会被清空，保留这次进入首页的来源。
    val enteredAtTop = remember { openedRow == null }
    var focusArea by remember {
        val initialArea = when (openedRow) {
            null -> HomeFocusArea.Hero
            HOME_ROW_RESUME -> HomeFocusArea.Resume
            else -> HomeFocusArea.Library
        }
        mutableStateOf(initialArea)
    }

    // 当前展示作品同时驱动背景和 Hero 信息块。
    // 状态不随 feed 实例重建：ON_RESUME 静默刷新返回新 HomeFeed 时，
    // 用户已轮播到的作品必须保留，否则返回首页会突然跳回第一张。
    var displayEntry by remember { mutableStateOf(feed.hero.firstOrNull()) }
    var heroRotateIndex by remember { mutableIntStateOf(0) }
    var settledBackdropUrl by remember { mutableStateOf<String?>(null) }
    var heroActionsHaveFocus by remember { mutableStateOf(false) }
    var choosingHeroPage by remember { mutableStateOf(false) }
    // Read the title and page index from one snapshot. The lazy row can otherwise
    // recompose with the new title and the previous page captured by its parent.
    val presented = displayEntry ?: feed.hero.firstOrNull()
    val hasHeroArea = presented != null || feed.heroPending
    val currentHasHeroArea by rememberUpdatedState(hasHeroArea)
    val currentBackdropUrl = presented?.heroImageUrl
    // A focused item removed by a refresh owns a temporary first slot until the next move.
    val pages = remember(feed.hero, presented) {
        val held = presented
        if (held != null && feed.hero.none { it.id == held.id }) listOf(held) + feed.hero else feed.hero
    }
    val activePage = pages.indexOfFirst { it.id == presented?.id }.coerceAtLeast(0)
    SideEffect {
        onHeroAvailabilityChanged?.invoke(hasHeroArea)
    }
    LaunchedEffect(isPageVisible) {
        // Leaving and returning to Home starts a fresh normal countdown. The
        // focus node can remain mounted while its page is hidden, so clear the
        // extended confirmation window on both visibility transitions.
        heroActionsHaveFocus = false
    }

    // A failed/empty recommendation can remove the focused loading action.
    // Transfer that focus only. A user who already moved to a card or the header stays there.
    LaunchedEffect(hasHeroArea) {
        if (!hasHeroArea && heroActionsHaveFocus) {
            heroActionsHaveFocus = false
            repeat(FOCUS_REQUEST_FRAMES) {
                withFrameNanos { }
                if (runCatching { firstFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }

    // 推荐插到续播行上方时，列表会保持续播卡的位置。按上后默认只露出按钮，
    // 等焦点进入推荐区再带回片名和简介。小视口放不下整行时优先保证按钮可见。
    LaunchedEffect(listState, heroActionsHaveFocus) {
        if (!heroActionsHaveFocus || !listState.canScrollBackward) return@LaunchedEffect
        withFrameNanos { }
        val layout = listState.layoutInfo
        val hero = layout.visibleItemsInfo.firstOrNull { it.key == HERO_ROW_KEY } ?: return@LaunchedEffect
        if (hero.size <= layout.viewportSize.height) listState.animateScrollToItem(0)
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
    val heroAtRest by remember(backdropProgressState) {
        derivedStateOf { backdropProgressState.value.first == 0f }
    }

    // Stop both the timer and speculative requests while only the library rows are visible.
    val heroVisible = isPageVisible && focusArea != HomeFocusArea.Library && !backdropGone
    // Keep the scene stable throughout downward browsing and the reverse trip.
    // Resume the carousel only after the feature has returned to its resting position.
    if (heroVisible && heroAtRest && displayEntry != null) {
        // Start speculative full-screen decodes after the visible image has finished
        // its handoff. Startup otherwise loads three large backdrops together with
        // the visible cards, competing for decode memory and the first texture uploads.
        if (prefetchEnabled && settledBackdropUrl == currentBackdropUrl) {
            PrefetchHeroBackdrops(pages, activePage)
        }
        LaunchedEffect(pages, activePage, heroActionsHaveFocus, choosingHeroPage, heroRotateIdleMs) {
            if (pages.size < 2 || choosingHeroPage) return@LaunchedEffect
            snapshotFlow { interactionTick }.collectLatest {
                awaitHeroRotationInterval(
                    settledBackdropUrl = snapshotFlow { settledBackdropUrl },
                    currentBackdropUrl = currentBackdropUrl,
                    intervalMs = heroRotationInterval(heroRotateIdleMs, heroActionsHaveFocus),
                )
                val next = pages[(activePage + 1) % pages.size]
                heroRotateIndex = feed.hero.indexOfFirst { it.id == next.id }.coerceAtLeast(0)
                displayEntry = next
            }
        }
    }

    // 首焦落点：Hero 播放按钮 → 继续观看第一卡 → 第一个分类行首卡；
    // 静默刷新不递增 focusEpoch，避免网络返回时抢走用户焦点。
    val resume = feed.resume?.takeIf { it.items.isNotEmpty() }
    val latest = remember(feed.latest) { feed.latest.filter { it.items.isNotEmpty() } }
    val fallbackToResume = !hasHeroArea
    val fallbackToLatest = !hasHeroArea && resume == null

    // Save the originating row as well as the card. The same title can occur in several rows,
    // and a resume card links to a series whose ID differs from the episode on the card.
    var openedCard by rememberSaveable { mutableStateOf<String?>(null) }
    var lastVisibleRow by rememberSaveable { mutableIntStateOf(-1) }
    val saveOrigin: (String, String?) -> Unit = { row, card ->
        openedRow = row
        openedCard = card
        lastVisibleRow = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
    }
    // Read the saved target on re-entry only. A click must not move the outgoing screen.
    var restoring by remember { mutableStateOf(openedRow != null) }
    val returnKey = if (restoring) openedRow else null
    val returnLibrary = if (returnKey == null) -1 else latest.indexOfFirst { "latest_${it.libraryId}" == returnKey }
    val returnItems = when {
        returnKey == null -> null
        resume != null && returnKey == resume.id -> resume.items
        else -> latest.getOrNull(returnLibrary)?.items
    }
    val returnRequester = remember { FocusRequester() }
    val returnTarget = returnItems?.let { entries ->
        HomeRowReturn(
            index = openedCard?.let { id -> entries.indexOfFirst { it.id == id }.coerceAtLeast(0) },
            requester = returnRequester,
            onRestored = {
                restoring = false
                openedRow = null
                openedCard = null
            },
        )
    }
    val resumeIndex = if (hasHeroArea) 1 else 0
    val firstLibraryIndex = resumeIndex + if (resume != null) 1 else 0
    val rowIndex = if (returnLibrary >= 0) firstLibraryIndex + returnLibrary else resumeIndex
    // 焦点会先于滚动到达首个分库。此时切换预取策略会丢弃已排好的下一行，
    // 直到它的标题进入视口后再切换，避免在动画中重新创建整行卡片。
    val warmThroughIndex = firstLibraryIndex + minOf(1, latest.lastIndex)
    val initialRowsVisible by remember(listState, warmThroughIndex) {
        derivedStateOf { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= warmThroughIndex }
    }
    // Apply the position once, synchronously before the first layout. A launched
    // coroutine can run after the old rows have already started their image loads.
    DisposableEffect(listState) {
        if (returnItems != null) {
            if (rowIndex !in listState.firstVisibleItemIndex..lastVisibleRow) listState.requestScrollToItem(rowIndex)
        } else if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.requestScrollToItem(0)
        }
        onDispose { }
    }
    if (restoring) {
        LaunchedEffect(listState, rowIndex, returnItems != null) {
            withFrameNanos { }
            if (returnItems == null) {
                if (listState.canScrollBackward) listState.scrollToItem(0)
                restoring = false
                openedRow = null
                openedCard = null
            } else if (listState.layoutInfo.visibleItemsInfo.none { it.key == returnKey }) {
                listState.scrollToItem(rowIndex)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { contentHasFocus.value = it.hasFocus }
            // A partial feed already has working cards. Only the pending Hero ignores OK.
            .guardLoadingConfirmation { presented == null && hasHeroArea && focusArea == HomeFocusArea.Hero }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                interactionTick++
                if (event.key == Key.DirectionUp && focusArea == HomeFocusArea.Resume && hasHeroArea) {
                    // A restored resume row can leave the Hero outside lazy composition.
                    // Scroll it into layout before requesting its action focus.
                    if (heroNavigationJob?.isActive != true) {
                        heroNavigationJob = navigationScope.launch {
                            listState.scrollToItem(0)
                            repeat(FOCUS_REQUEST_FRAMES) {
                                withFrameNanos { }
                                if (!currentHasHeroArea) return@launch
                                if (runCatching { firstFocus.requestFocus() }.getOrDefault(false)) return@launch
                            }
                        }
                    }
                    true
                } else {
                    if (event.key == Key.DirectionDown || event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
                        heroNavigationJob?.cancel()
                    }
                    false
                }
            },
    ) {
        // ---- 背景层：Hero 存在即常驻，自管理视差/变暗/溶解；滚深处整组
        //      alpha=0 时停止渲染（回顶自动恢复）----
        // Keep the completed painter mounted while browsing. Returning upwards must
        // reveal the same frame without a new image request or an empty crossfade.
        if (presented != null) {
            FullScreenBackdrop(
                entry = presented,
                focusArea = focusArea,
                progress = backdropProgressState,
                driftPx = backdropDriftPx,
                onBackdropSettled = { url -> settledBackdropUrl = url },
                imageLoadEnabled = heroVisible,
            )
        }

        if (!hasHeroArea && resume == null && latest.isEmpty()) {
            HomeStateView(
                state = UiState.Empty(), onRetry = onRetry, onReauthenticate = {}, onReturn = {},
                modifier = Modifier.align(Alignment.Center),
            )
            return@Box
        }
        NovumBrowseScaffold(
            listState = listState,
            topInset = if (hasHeroArea) 0.dp else novumTabContentInset(),
            rowGap = HOME_ROW_GAP,
            cacheWindow = if (enteredAtTop && hasHeroArea && prefetchEnabled &&
                !feed.heroPending && latest.isNotEmpty() && !initialRowsVisible
            ) {
                HomeLibraryWindow
            } else LazyListDefaults.cacheWindow(listState),
            focusTopMargin = NovumDimens.FocusBleed,
            includeTabInsetInFocusMargin = hostedNavigation != null,
            // Hero actions have no poster caption below them. Reusing the
            // poster's text budget scrolls an otherwise visible CTA on entry.
            focusBottomMargin = { NovumDimens.SafeVertical.takeIf { heroActionsHaveFocus } },
            firstFocus = returnTarget?.requester ?: firstFocus,
            focusEpoch = focusEpoch,
            enter = true,
            backgroundColor = Color.Transparent,
        ) {
            if (hasHeroArea) {
                row(key = HERO_ROW_KEY) {
                    // Hero 是首屏内容；顶部安全线由宿主固定导航层统一保留。
                    Box {
                        HeroSection(
                            entry = presented,
                            onPlay = onPlay,
                            onDetail = onOpenDetail,
                            firstFocus = firstFocus,
                            onPlayFocused = onHeroPlayFocusChanged,
                            onActionFocusChanged = { focused ->
                                if (focused) focusArea = HomeFocusArea.Hero
                                if (focused || currentHasHeroArea) heroActionsHaveFocus = focused
                            },
                            onIndicatorFocusChanged = { choosingHeroPage = it },
                            onFavorite = { selected ->
                                onFavorite(selected) { confirmed ->
                                    // The current title may no longer be a member of the refreshed feed.
                                    val visible = displayEntry
                                    if (visible?.id == selected.id) displayEntry = visible.copy(isFavorite = confirmed)
                                }
                            },
                            pageIndex = activePage,
                            pageCount = pages.size,
                            onPageChange = { index ->
                                pages.getOrNull(index)?.let { entry ->
                                    heroRotateIndex = feed.hero.indexOfFirst { it.id == entry.id }.coerceAtLeast(0)
                                    displayEntry = entry
                                    interactionTick++
                                }
                            },
                        )
                    }
                }
            }
            if (awaitingRows) {
                row(key = "loading-resume") { HomeSkeletonRow(LANDSCAPE_ASPECT) }
                row(key = "loading-posters") { HomeSkeletonRow(POSTER_ASPECT) }
            }
            resume?.let { resumeRow ->
                row(key = resumeRow.id) {
                    // Keep the list's settling allowance inside this row. Exposing even a sliver
                    // of the next library would measure its entire poster row on the first Down.
                    val extraSpace = if (hasHeroArea && latest.isNotEmpty()) COLUMN_BOTTOM_SETTLE_DEAD_ZONE else 0.dp
                    Box(
                        Modifier.padding(bottom = extraSpace)
                            .onFocusChanged { if (it.hasFocus) focusArea = HomeFocusArea.Resume }
                            .focusGroup(),
                    ) {
                        HomeSectionRow(
                            row = resumeRow,
                            firstFocus = firstFocus.takeIf { fallbackToResume },
                            upFocus = firstFocus.takeIf { hasHeroArea },
                            // Missing logos can require a detail request. Let the content take focus first.
                            resolveResumeLogo = resolveResumeLogo.takeIf { prefetchEnabled },
                            returnTarget = returnTarget.takeIf { returnKey == resumeRow.id },
                            prefetchEnabled = prefetchEnabled,
                            // 继续观看的意图是「回到那一集」：剧集卡直达集级语境
                            // 电影条目照旧走普通详情
                            onEntryClick = { entry ->
                                saveOrigin(resumeRow.id, entry.id)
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
            }
            rows(
                count = latest.size,
                key = { index -> "latest_${latest[index].libraryId}" },
                contentType = { "library-row" },
            ) { _, index ->
                val library = latest[index]
                val rowKey = "latest_${library.libraryId}"
                HomeLatestSection(
                    row = library,
                    onFocused = { focusArea = HomeFocusArea.Library },
                    onOpenDetail = { entry ->
                        saveOrigin(rowKey, entry.id)
                        onOpenDetail(entry.seriesId ?: entry.id)
                    },
                    onOpenLibrary = { id, name ->
                        saveOrigin(rowKey, null)
                        onOpenLibrary(id, name)
                    },
                    returnTarget = returnTarget.takeIf { returnKey == rowKey },
                    firstFocus = firstFocus.takeIf { fallbackToLatest && index == 0 },
                    prefetchEnabled = prefetchEnabled,
                )
            }
        }

    }
}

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
        HomeContent(
            feed = feed,
            onOpenDetail = {},
            onPlay = {},
            onOpenLibrary = { _, _ -> },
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
