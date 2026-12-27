package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import com.novum.tv.R
import com.novum.tv.model.MediaItem
import com.novum.tv.core.image.collectPrefetchWindow
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 媒体库下钻、收藏与搜索共用的 2:3 海报网格，按可用宽度自适应列数，接近末尾时预加载。
 *
 * 首列静止时与 [NovumDimens.SafeHorizontal] 对齐；卡宽由内容区宽度和列间距反算。
 * [NovumFocusTokens.bleed] 按实际卡尺寸计算出血，行间距至少为出血大小。
 * 列间距由 [COLUMN_GAP] 控制，聚焦缩放所需的水平余量包含在安全边距内。
 *
 * @param items 条目列表。
 * @param header 页头槽，非空时作为跨满整行的 item 0，随内容滚动。
 * @param onOpenDetail 点击条目时打开详情。
 * @param onLoadMore 滚动接近末尾时触发。
 * @param onRetryLoadMore 翻页失败时传入重试动作，保留当前海报和滚动位置。
 * @param focusOnEnter 数据就绪后是否将焦点交给首卡；有其他初始焦点的宿主应传 false。
 * @param onCardTargeted 当前焦点或长按排队移动的目标下标，不含页头。
 * @param resumeRefreshVersion 若页面恢复时会刷新列表，传入最近一次已结束的刷新序号，重查分页并保留焦点。
 */
@Composable
fun PosterGrid(
    items: List<MediaItem>,
    onOpenDetail: (String) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    focusOnEnter: Boolean = true,
    onBack: (() -> Unit)? = null,
    contentHorizontalPadding: Dp = NovumDimens.SafeHorizontal,
    onRetryLoadMore: (() -> Unit)? = null,
    onCardTargeted: ((Int) -> Unit)? = null,
    resumeRefreshVersion: Int? = null,
) {
    val gridState = rememberLazyGridState()
    val refreshOnResume = resumeRefreshVersion != null
    val latestItems by rememberUpdatedState(items)
    val headerOffset = if (header != null) 1 else 0
    NovumTabScrollBinding(gridState)
    val firstFocus = remember { FocusRequester() }
    var lastCardFocus by remember { mutableStateOf(firstFocus) }
    var focusedIndex by remember { mutableIntStateOf(-1) }
    var returnedToTopAfterBack by remember { mutableStateOf(false) }
    // Only mounted cells own requesters. Scrolling through a large library must not
    // retain one for every poster ever visited. Resolve repeat targets after layout.
    val itemFocus = remember { LazyItemFocus() }
    val navigationScope = rememberCoroutineScope()
    var navigationJob by remember { mutableStateOf<Job?>(null) }
    var pendingNavigationIndex by remember { mutableStateOf<Int?>(null) }
    // NavHost saves the viewport, but a search field's initial-focus request can
    // replace the grid's restored focus. Keep the clicked card and viewport until
    // this destination resumes, after the incoming page's initial composition.
    var detailReturnPending by rememberSaveable { mutableStateOf(false) }
    var returnItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var returnContentIndex by rememberSaveable { mutableIntStateOf(0) }
    var returnFirstVisibleIndex by rememberSaveable { mutableIntStateOf(0) }
    var returnFirstVisibleOffset by rememberSaveable { mutableIntStateOf(0) }
    var suppressInitialFocus by remember { mutableStateOf(detailReturnPending) }
    var restoreOnResume by remember { mutableStateOf(detailReturnPending) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val inputModeManager = LocalInputModeManager.current
    DisposableEffect(lifecycleOwner, refreshOnResume, headerOffset) {
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_PAUSE) return@LifecycleEventObserver
            if (detailReturnPending) {
                restoreOnResume = true
            } else if (refreshOnResume) {
                // Capture only a focused poster, never a previous visit to the grid from the header or sort bar.
                val index = focusedIndex - headerOffset
                val card = latestItems.getOrNull(index) ?: return@LifecycleEventObserver
                returnItemId = card.id
                returnContentIndex = index
                suppressInitialFocus = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = onBack != null) {
        val returnToTop = gridState.firstVisibleItemIndex > 0 ||
            gridState.firstVisibleItemScrollOffset > 0
        if (returnToTop && !returnedToTopAfterBack) {
            // Restoring first-card focus can scroll the header slightly out of
            // view when the viewport cannot fit both. Treat the next Back as
            // the requested exit even if that focus reveal changed the offset.
            returnedToTopAfterBack = true
            navigationJob?.cancel()
            pendingNavigationIndex = null
            navigationScope.launch {
                gridState.animateScrollToItem(0)
                withFrameNanos { }
                runCatching { firstFocus.requestFocus() }.getOrNull()
            }
        } else {
            onBack?.invoke()
        }
    }

    // 首焦落首卡：NovumInitialFocus 等帧重试——网格 item 在 measure 期才组合，
    // 数据刚到位的那一帧 requestFocus 会因节点未挂载而静默失败
    if (focusOnEnter && !suppressInitialFocus) {
        // A new first favorite after a background refresh must not take focus from the sort bar.
        NovumInitialFocus(firstFocus, key = if (refreshOnResume) Unit else items.firstOrNull()?.id)
    }

    // 页头槽占 item 0：预取/加载更多的「最后可见下标」按内容 item 数
    // 平移（header 非空时 layout 下标 = 内容下标 + 1），快照流统一用内容下标
    val returnTargetIndex = remember(items, returnItemId, returnContentIndex) {
        if (returnItemId == null) 0
        else if (items.getOrNull(returnContentIndex)?.id == returnItemId) returnContentIndex
        else items.indexOfFirst { it.id == returnItemId }.takeIf { it >= 0 }
                ?: returnContentIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    }
    val returnFocus = remember { FocusRequester() }
    val returnTargetRequester = if (returnTargetIndex == 0) firstFocus else returnFocus
    val tabNavigation = LocalNovumTabNavigation.current
    val returnFocusOwner = remember { Any() }
    DisposableEffect(tabNavigation, lifecycleOwner, suppressInitialFocus, returnTargetRequester, focusOnEnter, items.isNotEmpty()) {
        if (focusOnEnter && suppressInitialFocus && items.isNotEmpty()) {
            // Keep the current card available for entry from the tab bar after a detail return.
            tabNavigation?.registerContentTarget(returnFocusOwner, returnTargetRequester, lifecycleOwner)
        }
        onDispose { tabNavigation?.unregisterContentTarget(returnFocusOwner) }
    }
    // A slow favorites refresh can arrive after the cached poster has already
    // regained focus. Capture ownership before LazyGrid disposes the old cell.
    val focusedCardChanged = suppressInitialFocus && !detailReturnPending &&
        (returnContentIndex != returnTargetIndex || items.getOrNull(returnTargetIndex)?.id != returnItemId) &&
        focusedIndex >= headerOffset
    LaunchedEffect(restoreOnResume, lifecycleState, items, headerOffset) {
        val restoringViewport = restoreOnResume && detailReturnPending
        if ((!restoringViewport && !focusedCardChanged) || items.isEmpty() ||
            lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
        val targetIndex = returnTargetIndex
        val targetLayoutIndex = targetIndex + headerOffset
        val previousId = returnItemId
        if (restoringViewport) {
            gridState.scrollToItem(
                returnFirstVisibleIndex.coerceIn(0, items.lastIndex + headerOffset),
                returnFirstVisibleOffset,
            )
        }
        withFrameNanos { }
        // A refresh can remove/reorder the original card. Retain the saved
        // viewport whenever it still contains the target or its nearest fallback.
        fun movedAway() = !restoringViewport &&
            (returnItemId != previousId || tabNavigation?.headerFocused == true || navigationJob?.isActive == true)
        if (movedAway()) return@LaunchedEffect
        if (gridState.layoutInfo.visibleItemsInfo.none { it.index == targetLayoutIndex }) {
            gridState.scrollToItem(targetLayoutIndex)
        }
        repeat(20) {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            withFrameNanos { }
            if (movedAway()) return@LaunchedEffect
            if (runCatching { returnTargetRequester.requestFocus() }.getOrDefault(false)) {
                returnItemId = items[targetIndex].id
                returnContentIndex = targetIndex
                focusedIndex = targetLayoutIndex
                detailReturnPending = false
                restoreOnResume = false
                return@LaunchedEffect
            }
            delay(100)
        }
    }

    val loadMore by rememberUpdatedState(onLoadMore)
    // A refresh can interrupt paging without changing the list or viewport. Recheck the current edge once.
    LaunchedEffect(gridState, items.size, headerOffset, resumeRefreshVersion) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible ->
                if (lastVisible >= items.size + headerOffset - PRELOAD_DISTANCE) loadMore()
            }
    }

    // 向可见区后方预取图片，将网络与解码移出滚动关键路径。
    // 预取使用与显示一致的 cardRequestSize，确保 Coil 内存缓存键匹配。
    // 仅保留当前预取窗口，避免已完成的 Deferred<ImageResult> 长期持有解码图片。
    val context = LocalContext.current
    val density = LocalDensity.current
    // 预取尺寸必须与显示解码键一致；列数和显示端一样按可用宽度计算。
    val viewportWidthPx by remember(gridState) { derivedStateOf { gridState.layoutInfo.viewportSize.width } }
    val gridWidthPx = viewportWidthPx.takeIf { it > 0 }
        ?: LocalWindowInfo.current.containerSize.width
    val safePx = with(density) { contentHorizontalPadding.toPx() }
    val gapPx = with(density) { COLUMN_GAP.toPx() }
    val minCardPx = with(density) { MIN_POSTER_WIDTH.toPx() }
    val prefetchSize = remember(density, gridWidthPx, safePx, gapPx, minCardPx) {
        val contentPx = gridWidthPx - safePx * 2
        val columns = posterColumnCount(contentPx, minCardPx, gapPx)
        val cardPx = ((contentPx - gapPx * (columns - 1)) / columns)
            .roundToInt().coerceAtLeast(1)
        IntSize(cardPx, (cardPx / POSTER_ASPECT).roundToInt())
    }
    LaunchedEffect(prefetchSize, headerOffset, context) {
        val loader = SingletonImageLoader.get(context)
        snapshotFlow {
            // Only a row boundary or a new page changes the lookup window, not each scroll pixel.
            ((gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - headerOffset) to latestItems
        }.map { (last, entries) ->
            if (last < 0) emptyList() else ((last + 1)..(last + PREFETCH_AHEAD))
                .mapNotNull { entries.getOrNull(it)?.imageUrl?.takeIf(String::isNotBlank) }
                .distinct()
        }.distinctUntilChanged().collectPrefetchWindow { url ->
            loader.execute(ImageRequest.Builder(context)
                .data(url).size(prefetchSize.width, prefetchSize.height).build())
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // 内容区宽决定列数；卡宽、间距与首页和骨架网格共用尺寸令牌。
        val contentWidth = maxWidth - contentHorizontalPadding * 2
        val columns = posterColumnCount(contentWidth.value)
        // 卡宽按内容区宽减去列间距后均分，保证网格左右边缘与页头对齐。
        val cardWidth = mediaCardWidth(contentWidth)
        // 卡高 = 2:3 海报高 + 文字区（标题/元数据）；出血按实际卡尺寸反推
        val captionHeight = density.mediaCardCaptionHeight()
        val cardHeight = cardWidth / POSTER_ASPECT + captionHeight
        // 出血按实际卡片的最大边计算。
        val bleed = NovumFocusTokens.bleed(
            if (cardWidth > cardHeight) cardWidth else cardHeight,
        )
        val rowSpacing = if (ROW_GAP > bleed) ROW_GAP else bleed

        val directionKeys = remember {
            setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
        }

        // bring-into-view 的目标是图区 Card，图下文字不在目标矩形内。
        // 底边 margin 计入文字块、图文间距与出血；顶边只需出血余量。
        // 纵横两轴的焦点补滚由内建 bring-into-view 完成。
        NovumGridFocusScrollScope(
            topMargin = bleed,
            bottomMargin = captionHeight + bleed +
                // 落地回摆死区余量（冻结点允许多沉一个死区，文字不被裁）
                COLUMN_BOTTOM_SETTLE_DEAD_ZONE,
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                contentPadding = PaddingValues(
                    // 首列卡静止位与首页安全线对齐；聚焦放大滑进
                    // 对齐线内侧的 padding 区，不会被网格视口裁剪
                    start = contentHorizontalPadding,
                    end = contentHorizontalPadding,
                    // top 必须同样预留：第一行卡片向上放大，缺这段会被网格视口裁掉顶边
                    top = bleed,
                    bottom = NovumDimens.SafeVertical + novumTabScrollBottomInset(),
                ),
                horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
                verticalArrangement = Arrangement.spacedBy(rowSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    // 点按交给系统，长按按逻辑行列移动，防止焦点追不上滚动。
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key in directionKeys) {
                            if (event.nativeKeyEvent.repeatCount > 0) {
                                NovumFastNav.poke()
                                // Once a key is repeating, do not leave focus movement to
                                // LazyGrid's animated bring-into-view. Its animation can lag
                                // behind the native repeat stream, leaving the focused card
                                // outside the viewport (and, after a reversal, no focused node
                                // at all). Advance one logical grid cell and restore focus
                                // after composing the target.
                                // Native repeats can arrive before the next layout/frame.
                                // Advance from the queued destination so none of those steps
                                // are lost while focus is still on the previous card.
                                val currentLayoutIndex = if (navigationJob?.isActive == true) {
                                    pendingNavigationIndex ?: focusedIndex
                                } else focusedIndex
                                val currentContentIndex = currentLayoutIndex - headerOffset
                                if (currentContentIndex < 0 ||
                                    event.key == Key.DirectionUp && header != null && currentContentIndex < columns ||
                                    event.key == Key.DirectionDown && onRetryLoadMore != null &&
                                        currentContentIndex / columns == items.lastIndex / columns
                                ) {
                                    // Header and retry controls occupy separate full-width rows.
                                    navigationJob?.cancel()
                                    pendingNavigationIndex = null
                                    return@onPreviewKeyEvent false
                                }
                                val targetContentIndex = when (event.key) {
                                    Key.DirectionUp -> currentContentIndex - columns
                                    Key.DirectionDown -> {
                                        // A short final row still has a reachable nearest column. At its
                                        // bottom edge, holding Down must not walk sideways to the last item.
                                        if (currentContentIndex / columns < items.lastIndex / columns) {
                                            minOf(currentContentIndex + columns, items.lastIndex)
                                        } else currentContentIndex
                                    }
                                    Key.DirectionLeft ->
                                        if (currentContentIndex >= 0 && currentContentIndex % columns > 0) {
                                            currentContentIndex - 1
                                        } else {
                                            currentContentIndex
                                        }
                                    else -> // DirectionRight
                                        if (currentContentIndex >= 0 && currentContentIndex % columns < columns - 1) {
                                            currentContentIndex + 1
                                        } else {
                                            currentContentIndex
                                        }
                                }
                                if (currentContentIndex >= 0 &&
                                    targetContentIndex in items.indices &&
                                    targetContentIndex != currentContentIndex
                                ) {
                                    val targetLayoutIndex = targetContentIndex + headerOffset
                                    val targetId = items[targetContentIndex].id
                                    navigationJob?.cancel()
                                    pendingNavigationIndex = targetLayoutIndex
                                    onCardTargeted?.invoke(targetContentIndex)
                                    navigationJob = navigationScope.launch {
                                        // Keep a fully visible row in place. Unconditionally
                                        // scrolling to it snaps the header away on a horizontal
                                        // repeat, even though no viewport movement was needed.
                                        val layout = gridState.layoutInfo
                                        val target = layout.visibleItemsInfo.firstOrNull {
                                            it.index == targetLayoutIndex
                                        }
                                        if (target == null || target.offset.y < layout.viewportStartOffset ||
                                            target.offset.y + target.size.height > layout.viewportEndOffset
                                        ) {
                                            gridState.scrollToItem(targetLayoutIndex)
                                        }
                                        repeat(5) {
                                            withFrameNanos { }
                                            if (itemFocus.requestFocus(targetId)) return@launch
                                        }
                                    }
                                }
                                // Consume repeat events, including an edge repeat, so the
                                // platform focus search cannot perform a second move using a
                                // stale viewport.
                                return@onPreviewKeyEvent true
                            } else {
                                navigationJob?.cancel()
                                pendingNavigationIndex = null
                                NovumFastNav.onNavKeyDown()
                            }
                        }
                        false
                    }

            ) {
                // 页头 item：跨满整行、随内容滚走；非空才占位
                if (header != null) {
                    item(
                        key = "poster-grid-header",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "poster-grid-header",
                    ) {
                        Box(modifier = Modifier.padding(bottom = NovumDimens.RowGap)) {
                            header()
                        }
                    }
                }
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.id },
                    // 同构网格：显式 contentType 让 LazyGrid 跨页复用槽位
                    contentType = { _, _ -> "poster-grid-item" },
                ) { index, item ->
                    val itemRequester = itemFocus.rememberRequester(item.id, firstFocus.takeIf { index == 0 })
                    NovumCard(
                        title = item.title,
                        subtitle = item.subtitle,
                        // 评分角标：网格浏览时提供决策信息（标杆全有）
                        badge = remember(item.rating) {
                            item.rating?.takeIf { it > 0f }?.let { String.format(java.util.Locale.US, "%.1f", it) }
                        },
                        width = cardWidth,
                        aspectRatio = POSTER_ASPECT,
                        imageUrl = item.imageUrl,
                        onClick = {
                            navigationJob?.cancel()
                            pendingNavigationIndex = null
                            returnItemId = item.id
                            returnContentIndex = index
                            returnFirstVisibleIndex = gridState.firstVisibleItemIndex
                            returnFirstVisibleOffset = gridState.firstVisibleItemScrollOffset
                            detailReturnPending = true
                            suppressInitialFocus = true
                            onOpenDetail(item.id)
                        },
                        modifier = Modifier
                            .onFocusChanged {
                                val layoutIndex = index + headerOffset
                                if (it.hasFocus) {
                                    lastCardFocus = itemRequester
                                    focusedIndex = layoutIndex
                                    onCardTargeted?.invoke(index)
                                    if (suppressInitialFocus && !detailReturnPending) {
                                        // A refresh can remove the selected card while the tab bar has focus.
                                        returnItemId = item.id
                                        returnContentIndex = index
                                    }
                                    if (layoutIndex != headerOffset) returnedToTopAfterBack = false
                                }
                                else if (focusedIndex == layoutIndex) focusedIndex = -1
                            }
                            .focusRequester(itemRequester)
                            .then(if (index != 0 && index == returnTargetIndex) Modifier.focusRequester(returnFocus) else Modifier),
                    )
                }
                if (onRetryLoadMore != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        val focusManager = LocalFocusManager.current
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            NovumButton(onClick = {
                                // Return focus before the retry removes its own button.
                                if (!runCatching { lastCardFocus.requestFocus() }.getOrDefault(false)) {
                                    focusManager.moveFocus(FocusDirection.Up)
                                }
                                onRetryLoadMore()
                            }) { Text(stringResource(R.string.grid_retry_next_page)) }
                        }
                    }
                }
            }
        }
    }
}

/** 2:3 海报的目标宽度。 */
private val MIN_POSTER_WIDTH = NovumDimens.PosterCardWidth

/** 按内容宽和海报目标宽度计算列数，接受相同单位（dp 或 px）。 */
internal fun posterColumnCount(
    contentWidth: Float,
    minCardWidth: Float = NovumDimens.PosterCardWidth.value,
    gap: Float = COLUMN_GAP.value,
): Int {
    return mediaGridColumns(contentWidth, minCardWidth, gap)
}

/** 显示、骨架与图片预取共用同一列间距。 */
private val COLUMN_GAP = NovumDimens.CardGap

/** 行间距小于焦点出血时让位给出血。 */
private val ROW_GAP = NovumDimens.CardGap

/** 距离末尾多少项时开始预加载。 */
private const val PRELOAD_DISTANCE = 12

/** 方向性预取张数：可见区间向后多取 6 张（与 NovumRow 同口径）。 */
private const val PREFETCH_AHEAD = 6

