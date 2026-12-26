package com.novum.tv.ui.screen.libraries

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.model.MediaLibrary
import com.novum.tv.ui.component.COLUMN_BOTTOM_SETTLE_DEAD_ZONE
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumCard
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumGridFocusScrollScope
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumSkeletonCardGrid
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.component.mediaGridCardWidth
import com.novum.tv.ui.component.mediaGridColumns
import com.novum.tv.ui.component.novumTabScrollBottomInset
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens

/**
 * 媒体库目录：16:9 库卡网格，点击进入该库条目页。
 * 卡宽与首页横卡共用标准规格，列数随可用宽度计算。
 * 首列静止位与 [NovumDimens.SafeHorizontal] 对齐。
 *
 * @param onOpenLibrary 打开媒体库网格，参数为库 id 与名称。
 * @param viewModel 页面 ViewModel。
 */
@Composable
fun LibrariesScreen(
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LibrariesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val firstFocus = remember { FocusRequester() }
    // 目录离开较久后会重新加载，保留原视口和打开的库，避免加载骨架销毁它们。
    val gridState = rememberLazyGridState()
    var openedLibraryId by rememberSaveable { mutableStateOf<String?>(null) }

    // 全出血宿主（与首页同款）：首列安全边距由网格 contentPadding 自管；
    // 底部归网格 contentPadding 持有（宿主 bottomPadding=0，避免 54dp 死区）
    NovumContentScaffold(
        modifier = modifier,
        contentHorizontalPadding = 0.dp,
        bottomPadding = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            when (val current = state) {
                UiState.Loading -> NovumSkeletonCardGrid(
                    aspectRatio = LANDSCAPE_ASPECT,
                    rows = 2,
                    maxColumns = LIBRARY_GRID_MAX_COLUMNS,
                    modifier = Modifier.weight(1f),
                )

                is UiState.Empty -> NovumStateView(state = current, onRetry = {})

                is UiState.Error -> NovumStateView(
                    state = current,
                    onRetry = viewModel::reload,
                    onReturn = onBack,
                )

                is UiState.Success -> {
                    val libraries = current.data
                    val navigation = LocalNovumTabNavigation.current
                    // 点击时记下库 ID，下次进入目录时再定位，避免离场动画中抢焦点。
                    val entryIndex = remember(libraries) {
                        if (openedLibraryId == null || navigation?.retainHeaderFocus == true) 0
                        else libraries.indexOfFirst { it.id == openedLibraryId }.coerceAtLeast(0)
                    }
                    var ready by remember(libraries) { mutableStateOf(openedLibraryId == null) }
                    LaunchedEffect(libraries, gridState) {
                        if (ready || libraries.isEmpty()) return@LaunchedEffect
                        withFrameNanos { }
                        if (gridState.layoutInfo.visibleItemsInfo.none { it.key == libraries[entryIndex].id }) {
                            gridState.scrollToItem(entryIndex)
                        }
                        ready = true
                    }
                    // 目录重排时目标可能尚未组合，先定位视口再向顶栏注册和请求焦点。
                    if (ready) NovumInitialFocus(firstFocus, key = libraries)
                    LibraryGrid(
                        libraries = libraries,
                        firstFocus = firstFocus,
                        onOpenLibrary = { id, name ->
                            openedLibraryId = id
                            onOpenLibrary(id, name)
                        },
                        initialIndex = entryIndex,
                        gridState = gridState,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
/**
 * 库卡网格：最多三列，列数按标准卡宽适配，卡片在当前行内均分可用宽度。
 */
@Composable
internal fun LibraryGrid(
    libraries: List<MediaLibrary>,
    firstFocus: FocusRequester,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    modifier: Modifier = Modifier,
    initialIndex: Int = 0,
    gridState: LazyGridState = rememberLazyGridState(),
) {
    NovumTabScrollBinding(gridState)
    // 返回定位完成后，顶栏向下仍从第一张卡进入。
    var entryIndex by remember(libraries, initialIndex) { mutableIntStateOf(initialIndex) }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val gap = NovumDimens.CardGap
        val contentWidth = maxWidth - NovumDimens.SafeHorizontal * 2
        val columns = mediaGridColumns(
            contentWidth = contentWidth.value,
            preferredWidth = NovumDimens.CardWidth.value,
            gap = gap.value,
        ).coerceAtMost(LIBRARY_GRID_MAX_COLUMNS)
        val cardWidth = mediaGridCardWidth(contentWidth, columns, gap)
        // 标准卡实际高度（16:9 图区 + 文字区）→ 出血
        val cardHeight = cardWidth / LANDSCAPE_ASPECT + NovumDimens.CardTextBlockMaxHeight(1)
        val bleed = NovumFocusTokens.bleed(
            if (cardWidth > cardHeight) cardWidth else cardHeight,
        )
        val rowGap = if (gap > bleed) gap else bleed

        // 底边滚动余量包含图下文字块，保证整卡进入视口；顶边保留聚焦出血。
        NovumGridFocusScrollScope(
            topMargin = bleed,
            bottomMargin = NovumDimens.CardImageToTextGap + NovumDimens.CardTextBlockMaxHeight(1) + bleed +
                // 落地回摆死区余量（冻结点允许多沉一个死区，文字不被裁）
                COLUMN_BOTTOM_SETTLE_DEAD_ZONE,
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                // 首列卡静止位 = 68dp 对齐线；上下留出血：首/末行聚焦放大与漫射
                // 阴影不被网格视口裁切
                contentPadding = PaddingValues(
                    start = NovumDimens.SafeHorizontal,
                    end = NovumDimens.SafeHorizontal,
                    top = bleed,
                    bottom = NovumDimens.SafeVertical + novumTabScrollBottomInset(),
                ),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(rowGap),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(items = libraries, key = { _, library -> library.id }) { index, library ->
                    NovumCard(
                        title = library.name,
                        subtitle = library.itemCount
                            ?.takeIf { it > 0 }
                            ?.let { stringResource(R.string.library_item_count, it) },
                        width = cardWidth,
                        aspectRatio = LANDSCAPE_ASPECT,
                        imageUrl = library.imageUrl,
                        onClick = { onOpenLibrary(library.id, library.name) },
                        modifier = if (index == entryIndex) {
                            Modifier.focusRequester(firstFocus).onFocusChanged {
                                if (it.hasFocus) entryIndex = 0
                            }
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
    }
}

private const val LIBRARY_GRID_MAX_COLUMNS = 3
