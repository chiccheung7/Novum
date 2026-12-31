package com.novum.tv.ui.screen.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.withFrameNanos
import coil3.size.Size
import coil3.size.SizeResolver
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.NovumChip
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.component.POSTER_ASPECT
import com.novum.tv.ui.component.NovumCard
import com.novum.tv.ui.component.NovumRow
import com.novum.tv.ui.component.cardRequestSize
import com.novum.tv.ui.component.mediaGridCardWidth
import com.novum.tv.ui.component.rememberMediaCardWidth
import com.novum.tv.ui.theme.NovumDimens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A null index represents the library action above the cards. */
internal class HomeRowReturn(
    val index: Int?,
    val requester: FocusRequester,
    val onRestored: () -> Unit,
)

private fun Modifier.restoreHomeFocus(target: HomeRowReturn?, index: Int?) =
    if (target == null || target.index != index) this else focusRequester(target.requester)
        .onFocusChanged { if (it.hasFocus) target.onRestored() }

/** Keep the saved horizontal offset unless the card moved outside it during a refresh. */
@Composable
private fun rememberHomeRowState(target: HomeRowReturn?): LazyListState {
    val index = target?.index
    // Include the end of the old viewport in the usual (index, offset) save.
    // A moved title can then start in view without composing the obsolete posters.
    val saver = remember(index) {
        listSaver<LazyListState, Int>(
            save = { state ->
                listOf(
                    state.firstVisibleItemIndex,
                    state.firstVisibleItemScrollOffset,
                    state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: state.firstVisibleItemIndex,
                )
            },
            restore = { saved ->
                val (first, offset) = saved
                val last = saved.getOrNull(2) ?: first
                if (index != null && index !in first..last) LazyListState(index) else LazyListState(first, offset)
            },
        )
    }
    val state = rememberSaveable(saver = saver) { LazyListState(index ?: 0) }
    // A smaller viewport or another refresh during restoration can still move the target.
    if (index != null) LaunchedEffect(state, index) {
        withFrameNanos { }
        if (state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
    }
    return state
}

/**
 * 首页「继续观看」行：16:9 标准卡加观看进度条。
 *
 * @param row 区块数据。
 * @param firstFocus 非空时挂到第一张卡（首焦落点）。
 * @param onEntryClick 条目点击回调。
 */
@Composable
internal fun HomeSectionRow(
    row: HomeRow,
    firstFocus: FocusRequester?,
    upFocus: FocusRequester? = null,
    resolveResumeLogo: (suspend (HomeEntry) -> String?)? = null,
    returnTarget: HomeRowReturn? = null,
    prefetchEnabled: Boolean = true,
    onEntryClick: (HomeEntry) -> Unit,
) {
    val density = LocalDensity.current
    val contentWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() } - NovumDimens.SafeHorizontal * 2
    val cardWidth = homeResumeCardWidth(contentWidth)
    // Prepare two cards during idle frames before DPAD moves them into view.
    // Keep one behind for reversal. Bound composition independently of image prefetch.
    val cacheWindow = remember(cardWidth) {
        val stride = cardWidth + HOME_RESUME_CARD_GAP
        LazyLayoutCacheWindow(ahead = stride * 2, behind = stride)
    }
    val prefetchSize = remember(density, cardWidth) {
        cardRequestSize(cardWidth, LANDSCAPE_ASPECT, density)
    }
    val logoRequests = remember { Semaphore(2) }
    NovumRow(
        elements = row.items,
        listState = rememberHomeRowState(returnTarget),
        cacheWindow = cacheWindow,
        key = { it.id },
        title = stringResource(R.string.home_row_resume),
        // 卡片可见边缘统一落在 [NovumDimens.SafeHorizontal] 对齐线上（出血留在 padding 内）
        edgePadding = NovumDimens.SafeHorizontal,
        itemSpacing = HOME_RESUME_CARD_GAP,
        prefetchUrl = { it.resumeArtwork },
        prefetchSize = prefetchSize,
        prefetchEnabled = prefetchEnabled,
    ) { index, entry ->
        // 只为懒列表已组合且缺图的续播卡补查。离开首页或卡片换片即取消。
        val logo = entry.logoUrl?.takeIf(String::isNotBlank)
        var resolvedLogo by remember(entry.id, entry.seriesId, logo) { mutableStateOf<String?>(null) }
        if (logo == null && resolvedLogo == null && resolveResumeLogo != null) {
            LaunchedEffect(entry.id, entry.seriesId) {
                // 补查标志需要额外获取影片详情，发生在 Coil 取图之前。
                logoRequests.withPermit {
                    NovumFastNav.awaitIdle()
                    resolvedLogo = resolveResumeLogo(entry)
                }
            }
        }
        val remaining = entry.remainingMinutes?.let { stringResource(R.string.home_remaining_minutes, it) }
        val subtitle = entry.subtitle.takeUnless { entry.seriesId == null && remaining != null }
        NovumCard(
            title = entry.title,
            subtitle = subtitle,
            showSubtitle = !subtitle.isNullOrBlank(),
            alignTextStart = true,
            width = cardWidth,
            aspectRatio = LANDSCAPE_ASPECT,
            imageUrl = entry.resumeArtwork,
            badge = if (entry.isNextUp) stringResource(R.string.home_next_up) else null,
            progress = entry.progress,
            progressText = remaining,
            logoUrl = logo ?: resolvedLogo,
            onClick = { onEntryClick(entry) },
            modifier = Modifier
                .restoreHomeFocus(returnTarget, index)
                .then(firstFocus?.takeIf { index == 0 }?.let { Modifier.focusRequester(it) } ?: Modifier)
                .then(upFocus?.let { Modifier.focusProperties { up = it } } ?: Modifier),
        )
    }
}

/**
 * 分库行使用 2:3 海报卡；行内卡片由 [NovumRow] 排列。
 *
 * @param row 库数据。
 * @param onOpenDetail 打开详情页。
 * @param onOpenLibrary 打开该库网格（「查看全部」）。
 * @param firstFocus 非空时挂到第一张卡（首焦兜底：无 Hero 且无继续观看时）。
 */
@Composable
internal fun HomeLatestSection(
    row: HomeLatestRow,
    onFocused: () -> Unit,
    onOpenDetail: (HomeEntry) -> Unit,
    onOpenLibrary: (libraryId: String, libraryName: String) -> Unit,
    firstFocus: FocusRequester?,
    returnTarget: HomeRowReturn? = null,
    prefetchEnabled: Boolean = true,
) {
    val listState = rememberHomeRowState(returnTarget)
    // Observe both targets without changing directional focus search between rows.
    val trackFocus = Modifier.onFocusChanged { if (it.hasFocus) onFocused() }
    val viewAllFocus = remember(row.libraryId) { FocusRequester() }
    val firstCardFocus = firstFocus ?: remember(row.libraryId) { FocusRequester() }
    val postersVisible = remember(row.libraryId) { MutableStateFlow(false) }
    val density = LocalDensity.current
    val cardWidth = rememberMediaCardWidth(POSTER_ASPECT)
    val prefetchSize = remember(density, cardWidth) {
        cardRequestSize(cardWidth, POSTER_ASPECT, density)
    }
    // Keep the image nodes in the premeasured row. Wait before fetching without
    // recomposing every poster when the cards (not just the header) enter the screen.
    val posterSize = remember(postersVisible, prefetchSize) {
        val size = Size(prefetchSize.width, prefetchSize.height)
        SizeResolver {
            if (!postersVisible.value) postersVisible.first { it }
            size
        }
    }
    NovumRow(
        elements = row.items,
        key = { it.id },
        title = row.libraryName,
        listModifier = Modifier.onVisibilityChanged(minFractionVisible = 0f) { postersVisible.value = it },
        listState = listState,
        trailingContent = {
            NovumChip(
                label = stringResource(R.string.home_view_all),
                selected = false,
                onClick = { onOpenLibrary(row.libraryId, row.libraryName) },
                modifier = trackFocus
                    .restoreHomeFocus(returnTarget, null)
                    .focusRequester(viewAllFocus)
                    .focusProperties {
                        if (listState.firstVisibleItemIndex == 0) down = firstCardFocus
                    },
            )
        },
        edgePadding = NovumDimens.SafeHorizontal,
        prefetchUrl = { it.libraryArtwork },
        prefetchSize = prefetchSize,
        prefetchEnabled = prefetchEnabled,
        prefetchOnFocusOnly = true,
    ) { index, entry ->
        val subtitle = entry.librarySubtitle() ?: entry.subtitle
        NovumCard(
            title = entry.title,
            subtitle = subtitle,
            showSubtitle = !subtitle.isNullOrBlank(),
            alignTextStart = true,
            width = cardWidth,
            aspectRatio = POSTER_ASPECT,
            imageUrl = entry.libraryArtwork,
            imageSizeResolver = posterSize,
            badge = remember(entry.rating) {
                entry.rating?.takeIf { it > 0f }?.let { String.format(java.util.Locale.US, "%.1f", it) }
            },
            onClick = { onOpenDetail(entry) },
            modifier = trackFocus.restoreHomeFocus(returnTarget, index).then(
                if (index == 0) Modifier.focusRequester(firstCardFocus).focusProperties { up = viewAllFocus }
                else Modifier,
            ),
        )
    }
}

private fun HomeEntry.librarySubtitle(): String? {
    val genre = genres.firstOrNull()?.takeIf(String::isNotBlank)
    return when {
        year == null -> genre
        genre == null -> year.toString()
        else -> "$year · $genre"
    }
}

// Match each row's display and prefetch URLs, including the fallback artwork.
private val HomeEntry.resumeArtwork get() = imageUrl ?: posterUrl
private val HomeEntry.libraryArtwork get() = posterUrl ?: imageUrl

/** Preserve the v0.3.0 resume layout without changing other landscape rows. */
internal val HOME_RESUME_CARD_GAP = 16.dp

internal fun homeResumeColumns(width: Dp) = when {
    width < 320.dp -> 1
    width < 500.dp -> 2
    width < 720.dp -> 3
    else -> 4
}

internal fun homeResumeCardWidth(width: Dp) =
    mediaGridCardWidth(width, homeResumeColumns(width), HOME_RESUME_CARD_GAP)
