package com.novum.tv.ui.screen.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.Icon
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClassicCard
import androidx.tv.material3.Glow
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.Season
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumCard
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumSkeletonCard
import com.novum.tv.ui.component.rememberMediaCardWidth
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumFocusTokens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * 详情页滚动区段集合：
 * 选集行（含分集卡）与演职员行（含头像）。
 */

/**
 * 剧集区：选集标题与横向单行分集卡，使用与首页内容行一致的遥控器导航方式。
 *
 * 加载失败时显示内联重试；本季无分集时显示明确提示，焦点留在本区域。
 *
 * 沉浸式详情页把简介放在固定预览区，卡片保留集号、画面、观看状态；按 OK 起播。
 * 独立调用时可通过 showOverviewOnCards 保留卡下的简短简介。
 * 卡文显示集号与标题，以及分集简介；卡图左上角显示剧集 clearlogo。
 * 右上角以绿色对勾标记已看；已看卡片压暗，焦点由卡片描边表达。
 *
 * @param episodes 当前季的分集。
 * @param episodesEmpty 是否无分集（且未失败）。
 * @param episodesFailed 加载失败（内联重试）。
 * @param episodesLoading 季/分集加载期间展示卡片占位。
 * @param requestFirstUnplayedFocus 用户切季后滚动并聚焦第一未看集。
 * @param onFirstUnplayedFocused 首焦成功后消费本次切季请求。
 * @param firstUnplayedId 「下一集」/切季首焦目标 id。
 * @param anchorEpisodeId 进场定位用的当前集 id；分集到达后滚动到该卡。null 或不在列表时不滚。
 * @param selectedEpisodeId 当前预览集 id；用于当前集的焦点索取。
 * @param selectedSeason 当前所选季；多季剧集在选集标题旁提供切季入口。
 * @param onOpenSeasonMenu 打开季选择菜单。
 * @param logoUrl 剧集 clearlogo（卡图左上角；同剧所有集共用一张）；null 不渲染。
 * @param episodeFocus 切季后落到第一未看集的索取器。
 * @param contextFocus 当前选中集的焦点索取器。
 * @param onCardClick 点击或确认分集卡时直接起播该集。
 * @param onFocusSelect 焦点落到卡上时选择该集。
 * @param onRetry 失败重试。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun EpisodeStrip(
    episodes: List<Episode>,
    episodesEmpty: Boolean,
    episodesFailed: Boolean,
    firstUnplayedId: String?,
    anchorEpisodeId: String?,
    selectedEpisodeId: String?,
    selectedSeason: Season? = null,
    seasonFocus: FocusRequester? = null,
    onOpenSeasonMenu: () -> Unit = {},
    logoUrl: String?,
    episodeFocus: FocusRequester,
    contextFocus: FocusRequester,
    onCardClick: (String) -> Unit,
    onFocusSelect: (String) -> Unit = {},
    onRetry: () -> Unit,
    upFocus: FocusRequester? = null,
    episodesLoading: Boolean = false,
    requestFirstUnplayedFocus: Boolean = false,
    onFirstUnplayedFocused: () -> Unit = {},
    requestContextFocus: Boolean = false,
    onContextFocused: () -> Unit = {},
    onPreviewActiveChanged: (Boolean) -> Unit = {},
    showOverviewOnCards: Boolean = true,
    availableHeight: Dp? = null,
) {
    val density = LocalDensity.current
    var headingHeight by remember { mutableStateOf(56.dp) }
    val preferredCardWidth = rememberMediaCardWidth(LANDSCAPE_ASPECT)
    val titleHeight = with(density) { NovumType.CardTitle.lineHeight.toDp() } * 2
    val subtitleHeight = if (showOverviewOnCards) with(density) { NovumType.Caption.lineHeight.toDp() } * 2 else 0.dp
    // Budget the complete focused card, including its two text lines and scale bleed.
    // The 16:9 artwork gives up width on enlarged UI before either text line is clipped.
    val cardWidth = availableHeight?.let {
        minOf(preferredCardWidth, ((it - headingHeight - titleHeight - subtitleHeight -
            NovumDimens.CardImageToTextGap - 12.dp) / (1f / LANDSCAPE_ASPECT + 0.1f)).coerceAtLeast(80.dp))
    } ?: preferredCardWidth
    val sectionVisibility = remember { BringIntoViewRequester() }
    var focusedEpisodeId by remember { mutableStateOf<String?>(null) }
    var seasonHasFocus by remember { mutableStateOf(false) }
    var seasonSelectorHeight by remember { mutableStateOf(NovumDimens.ButtonHeight) }
    val seasonFocusBleed = NovumFocusTokens.bleed(seasonSelectorHeight, NovumFocusTokens.ButtonScale)
        .coerceAtLeast(NovumDimens.FocusBleed)
    val episodeUpFocus = if (selectedSeason != null && seasonFocus != null) seasonFocus else upFocus
    LaunchedEffect(focusedEpisodeId, seasonHasFocus, cardWidth, headingHeight) {
        if (focusedEpisodeId != null || seasonHasFocus) {
            // Wait for both the new preview and the height-constrained card to measure.
            withFrameNanos { }
            sectionVisibility.bringIntoView()
        }
    }
    Column(Modifier.bringIntoViewRequester(sectionVisibility).testTag("episode-strip")) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().onSizeChanged {
                headingHeight = with(density) { it.height.toDp() }
            }.padding(
                start = NovumDimens.SafeHorizontal, end = NovumDimens.SafeHorizontal,
                // The first item starts at a clipped LazyColumn edge. Leave space
                // for the selector's focus scale above and below its normal bounds.
                top = if (selectedSeason != null) seasonFocusBleed else 0.dp,
                bottom = if (selectedSeason != null) maxOf(NovumDimens.TitleToRow, seasonFocusBleed)
                    else NovumDimens.TitleToRow,
            ),
        ) {
            val headingWidth = maxWidth
            val seasonLabel = selectedSeason?.let { seasonDisplayName(it) }
            val unplayedLabel = selectedSeason?.unplayedCount?.takeIf { it > 0 }
                ?.let { stringResource(R.string.detail_season_unplayed, it) }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
            ) {
                Text(
                    text = stringResource(R.string.detail_episodes),
                    style = NovumType.Section,
                    color = NovumPalette.Paper,
                    modifier = Modifier.padding(end = NovumDimens.Gutter).testTag("episode-strip-heading"),
                )
                if (selectedSeason != null) {
                    NovumButton(
                        onClick = onOpenSeasonMenu,
                        modifier = Modifier
                            .widthIn(max = headingWidth)
                            .onSizeChanged { seasonSelectorHeight = with(density) { it.height.toDp() } }
                            .testTag("detail-season-selector")
                            .then(if (seasonFocus != null) Modifier.focusRequester(seasonFocus) else Modifier)
                            .onFocusChanged { seasonHasFocus = it.isFocused }
                            .focusProperties {
                                if (upFocus != null) up = upFocus
                                if (episodes.isNotEmpty()) down = contextFocus
                            },
                    ) {
                        Text(text = seasonLabel.orEmpty(), style = NovumType.ButtonLg,
                            modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = NovumIcons.ChevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                // A viewing count is metadata, not part of the changing season action.
                // A separate FlowRow item wraps without squeezing the label or chevron.
                unplayedLabel?.let { label ->
                    Text(text = label, style = NovumType.Caption, color = NovumPalette.PaperMuted)
                }
            }
        }
        if (episodesLoading && episodes.isEmpty()) {
            Row(
                modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal, vertical = NovumDimens.FocusBleed),
                horizontalArrangement = Arrangement.spacedBy(NovumDimens.CardGap),
            ) {
                repeat(3) { NovumSkeletonCard(width = cardWidth, aspectRatio = LANDSCAPE_ASPECT) }
            }
        } else if (episodesEmpty) {
            Text(
                text = stringResource(R.string.detail_no_episodes),
                style = NovumType.Caption,
                color = NovumPalette.PaperMuted,
                modifier = Modifier.padding(start = NovumDimens.SafeHorizontal, top = 8.dp),
            )
        } else if (episodesFailed) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal).padding(top = 8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
                verticalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
            ) {
                Text(
                    text = stringResource(R.string.detail_episodes_failed),
                    style = NovumType.Caption,
                    color = NovumPalette.PaperMuted,
                )
                NovumButton(onClick = onRetry) {
                    Text(text = stringResource(R.string.state_retry), style = NovumType.ButtonLg)
                }
            }
        }
        if (episodes.isEmpty()) return@Column
        // 选集行使用全宽视口；按卡片最大边计算出血，1.1 倍放大不被 LazyRow 裁切。
        // 滚动规格将该对齐线作为边距下限，使首尾卡聚焦后仍与标题对齐。
        val stripPadding = PaddingValues(
            start = NovumDimens.SafeHorizontal,
            end = NovumDimens.SafeHorizontal,
            top = NovumFocusTokens.bleed(cardWidth),
            bottom = NovumFocusTokens.bleed(cardWidth),
        )
        val stripListState = rememberLazyListState()
        // 进场定位「当前集」——滚到该卡；锚点为 null（切季/全部看完）不滚。
        // 分集晚到时按位置补滚；观看进度更新不能把用户滚回进场集。
        // scrollToItem 会将锚点贴到视口物理左缘；再补回 SafeHorizontal，使其停在静止对齐线上。
        val alignPx = with(LocalDensity.current) { NovumDimens.SafeHorizontal.roundToPx() }
        val anchorIndex = episodes.indexOfFirst { it.id == anchorEpisodeId }
        LaunchedEffect(anchorEpisodeId, anchorIndex) {
            if (anchorIndex >= 0) {
                runCatching {
                    stripListState.scrollToItem(anchorIndex)
                    stripListState.scrollBy(-alignPx.toFloat())
                }
            }
        }
        // 第一未看集可能在几十集之后，必须先滚到它，等 LazyRow 挂载焦点节点再索焦。
        // 父页面在收到网络结果时立即 requestFocus，会因目标尚未组合而丢失这次切季焦点。
        LaunchedEffect(requestFirstUnplayedFocus, firstUnplayedId) {
            val index = episodes.indexOfFirst { it.id == firstUnplayedId }
            if (requestFirstUnplayedFocus && index >= 0) {
                stripListState.scrollToItem(index)
                repeat(3) {
                    withFrameNanos { }
                    if (runCatching { episodeFocus.requestFocus() }.getOrDefault(false)) {
                        onFirstUnplayedFocused()
                        return@LaunchedEffect
                    }
                }
            }
        }
        LaunchedEffect(requestContextFocus, selectedEpisodeId) {
            val index = episodes.indexOfFirst { it.id == selectedEpisodeId }
            if (requestContextFocus && index >= 0) {
                stripListState.scrollToItem(index)
                repeat(3) {
                    withFrameNanos { }
                    if (runCatching { contextFocus.requestFocus() }.getOrDefault(false)) {
                        onContextFocused()
                        return@LaunchedEffect
                    }
                }
            }
        }
        NovumFocusScrollScope(
            focusMargin = NovumDimens.FocusBleed,
            contentPadding = stripPadding,
        ) {
            LazyRow(
                state = stripListState,
                // 选集横卡与首页续播、分类页共用视口宽度和行内间距。
                horizontalArrangement = Arrangement.spacedBy(NovumDimens.CardGap),
                contentPadding = stripPadding,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        onPreviewActiveChanged(it.hasFocus)
                        if (!it.hasFocus) focusedEpisodeId = null
                    }
                    .focusGroup()
                    // 多季先回选季入口；单季直接回操作行。
                    .then(
                        if (episodeUpFocus != null) {
                            Modifier.focusProperties { up = episodeUpFocus }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                items(items = episodes, key = { it.id }) { episode ->
                    val selected = episode.id == selectedEpisodeId
                    EpisodeCard(
                        episode = episode,
                        width = cardWidth,
                        logoUrl = logoUrl,
                        showOverview = showOverviewOnCards,
                        // 页面根据当前选中集决定切换语境或起播。
                        onClick = { onCardClick(episode.id) },
                        // 焦点落到卡上即刷新该集信息，图标与背景随当前集更新。
                        modifier = Modifier
                            // The row is a focus group; attach the Up route to each
                            // card so the focused child has a deterministic return
                            // path to the season selector or primary action.
                            .then(
                                if (episodeUpFocus != null) {
                                    Modifier.focusProperties { up = episodeUpFocus }
                                } else {
                                    Modifier
                                },
                            )
                            .onFocusChanged {
                                if (it.isFocused) {
                                    focusedEpisodeId = episode.id
                                    onFocusSelect(episode.id)
                                }
                            }
                            .then(
                                if (episode.id == firstUnplayedId) {
                                    Modifier.focusRequester(episodeFocus)
                                } else {
                                    Modifier
                                },
                            )
                            // 当前选中集挂焦点索取器。
                            .then(
                                if (selected) {
                                    Modifier.focusRequester(contextFocus)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
    }
}

/**
 * 分集卡使用 [NovumCard] 的标准卡样式。
 *
 * 四处：
 * **卡文两行** = 「S01E03 · 集标题」/ 分集简介（**两行**省略）——剧集详情页
 *   信息块恒为剧集内容后，分集标题与简介只在卡下方展示
 * **卡图左上角**挂剧集 clearlogo（同剧共用），图上的文字标题不叠加
 * **卡图右上角**眼睛表示未看，绿色实心对勾表示已看。
 * **聚焦**由卡片标准描边表示；有进度的集显示进度条与剩余时长。
 *   已看分集仅剧照降亮度，集标题与简介保留可读性。
 */
@Composable
private fun EpisodeCard(
    episode: Episode,
    width: Dp,
    logoUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showOverview: Boolean = true,
) {
    val runtime = episode.runtimeMinutes
    val progress = episode.progressRatio
    // 剩余时长（有进度才有）：卡右下角小字，与进度条同一处表达「看到哪了」
    val remainingText = if (progress != null && runtime != null) {
        stringResource(
            R.string.detail_episode_remaining,
            ((runtime * (1f - progress)).toInt()).coerceAtLeast(1),
        )
    } else {
        null
    }
    NovumCard(
        // 集号 + 集标题（卡文行 1）；元信息（时长/状态）改由角标与进度表达
        title = "S%02dE%02d".format(episode.seasonIndex, episode.index) + " · " + episode.title,
        // 分集简介（卡文行 2，两行省略）
        subtitle = episode.overview,
        showSubtitle = showOverview,
        titleMaxLines = 2,
        width = width,
        // 未看眼睛、已看绿勾：形状和颜色均区分状态。
        badge = null,
        badgeIcon = if (episode.played) NovumIcons.CheckFilled else NovumIcons.Eye,
        badgeIconTint = if (episode.played) NovumPalette.Success else null,
        badgeIconContentDescription = stringResource(
            if (episode.played) R.string.detail_episode_played else R.string.detail_episode_unplayed,
        ),
        // 优先使用分集自己的 Primary 图（每集不同的剧照/截图，便于区分选集）；
        // 缺失时回落到剧集级 16:9 主视觉。
        imageUrl = episode.imageUrl ?: episode.seriesWideUrl,
        logoUrl = logoUrl,
        // 未看完的集在卡底画进度条（与首页继续观看行同款 3dp 白条）
        progress = progress,
        progressText = remainingText,
        subtitleMaxLines = EPISODE_OVERVIEW_LINES,
        // 简介保持可读字号，但亮度低于集标题；已看仅压暗剧照，不压暗文字。
        subtitleStyle = NovumType.Caption,
        subtitleColor = NovumPalette.PaperFaint,
        imageAlpha = if (episode.played) 0.55f else 1f,
        // 焦点由标准卡片描边表达；选中集不再额外叠加白色竖条。
        glowing = false,
        onClick = onClick,
        modifier = modifier,
    )
}

/** 演职员横向列表（头像可聚焦点击 → 人物作品页）。 */
@Composable
internal fun CastRow(
    cast: List<CastMember>,
    onOpenPerson: (personId: String, personName: String) -> Unit,
    firstFocus: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
    availableHeight: Dp? = null,
    listState: LazyListState = rememberLazyListState(),
    restoredCreditKey: String? = null,
    restoredFocus: FocusRequester? = null,
    onOpenCredit: ((index: Int, key: String, member: CastMember) -> Unit)? = null,
) {
    val creditKeys = remember(cast) { castCreditKeys(cast) }
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    // Keep JetStream's 144dp card at the normal TV text scale. A small width
    // increase at large scales gives long role labels room without changing the
    // card's portrait proportions or shrinking it to an unreadable thumbnail.
    val cardWidth = CAST_CARD_WIDTH + 12.dp * (fontScale - 1f).coerceAtMost(2f)
    val textMeasurer = rememberTextMeasurer()
    // Chinese fallback glyphs can exceed Inter's requested line box at large
    // font scales. Reserve the measured lines, not just the token lineHeight.
    val creditHeightPx = remember(cast, textMeasurer, density.density, fontScale) {
        val nameHeight = cast.maxOfOrNull {
            textMeasurer.measure(it.name, style = NovumType.CardTitle, maxLines = 1).size.height
        } ?: 0
        val roleHeight = cast.maxOfOrNull {
            textMeasurer.measure(it.role.orEmpty(), style = NovumType.Caption, maxLines = 1).size.height
        } ?: 0
        nameHeight + roleHeight
    }
    val textHeight = with(density) { creditHeightPx.toDp() } + 14.dp
    val normalHeight = cardWidth / CAST_CARD_ASPECT
    val headingHeight = with(density) { NovumType.Section.lineHeight.toDp() }
    val cardHeight = availableHeight?.let {
        minOf(normalHeight, (it - headingHeight - CAST_TITLE_TO_ROW - CAST_CARD_BOTTOM_GAP -
            NovumDimens.FocusBleed * 2).coerceAtLeast(textHeight + 72.dp))
    } ?: normalHeight
    // Larger system text needs a deeper title area; preserve the 72.5% portrait
    // image slot at standard scale and give the two text rows more room as needed.
    val imageFraction = minOf(CAST_IMAGE_FRACTION, (cardHeight - textHeight).value / cardHeight.value)
        .coerceIn(.1f, CAST_IMAGE_FRACTION)
    val firstFocusableIndex = cast.indexOfFirst { it.id != null }
    var previousCreditKeys by remember { mutableStateOf(creditKeys) }
    // Reveal the first linked person on a fresh row, without resetting a saved
    // position when Navigation recreates this composition after a person page.
    LaunchedEffect(cast) {
        if (restoredCreditKey == null && (previousCreditKeys != creditKeys ||
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0)) {
            listState.scrollToItem(firstFocusableIndex.coerceAtLeast(0))
        }
        previousCreditKeys = creditKeys
    }
    Column(Modifier.testTag("detail-cast-section")) {
        Text(
            text = stringResource(R.string.detail_cast),
            // 与「选集」区块标题同级同权（Section + Paper）
            style = NovumType.Section,
            color = NovumPalette.Paper,
            // 详情页是整屏背景铺底的页面，没有外层 SafeArea，横向安全区由各区块自己负责
            modifier = Modifier.padding(start = NovumDimens.SafeHorizontal + CAST_CONTENT_INSET)
                .testTag("detail-cast-heading"),
        )
        Spacer(modifier = Modifier.height(CAST_TITLE_TO_ROW - NovumDimens.FocusBleed))
        NovumFocusScrollScope {
            LazyRow(
                state = listState,
                // Match JetStream's extra 8dp child inset while preserving the
                // focus-scroll margin at both ends of the clipped viewport.
                modifier = Modifier.padding(
                    horizontal = NovumDimens.SafeHorizontal + CAST_CONTENT_INSET - NovumDimens.FocusBleed,
                )
                    .testTag("detail-cast-row")
                    .onFocusChanged { onFocusChanged(it.hasFocus) }
                    .then(if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                contentPadding = PaddingValues(
                    start = NovumDimens.FocusBleed,
                    end = NovumDimens.FocusBleed,
                    top = NovumDimens.FocusBleed,
                    bottom = NovumDimens.FocusBleed,
                ),
            ) {
                // A person may have several credits (actor/director), and some
                // servers repeat credits without an id. Keep every credit while
                // giving LazyRow a unique, saveable key within this cast list.
                itemsIndexed(items = cast, key = { index, _ -> creditKeys[index] }) { index, member ->
                    Box(Modifier.width(cardWidth + CAST_CARD_GAP).padding(bottom = CAST_CARD_BOTTOM_GAP)) {
                        CastAvatar(
                            member = member,
                            onOpenPerson = { id, name ->
                                if (onOpenCredit != null) onOpenCredit(index, creditKeys[index], member)
                                else onOpenPerson(id, name)
                            },
                            imageFraction = imageFraction,
                            modifier = Modifier
                                .width(cardWidth)
                                .height(cardHeight)
                                .then(if (restoredFocus != null && creditKeys[index] == restoredCreditKey) {
                                    Modifier.focusRequester(restoredFocus)
                                } else Modifier)
                                .testTag("detail-cast:$index"),
                        )
                    }
                }
            }
        }
    }
}

/** JetStream ClassicCard: portrait artwork above the left-aligned name and role. */
@Composable
private fun CastAvatar(
    member: CastMember,
    onOpenPerson: (personId: String, personName: String) -> Unit,
    imageFraction: Float,
    modifier: Modifier = Modifier,
) {
    androidx.compose.runtime.key(member.id, member.name, member.role, member.imageUrl) {
        var imageLoaded by remember { mutableStateOf(false) }
        ClassicCard(
            onClick = { member.id?.let { id -> onOpenPerson(id, member.name) } },
            modifier = modifier.focusProperties { canFocus = member.id != null },
            shape = CardDefaults.shape(shape = NovumShapes.PosterCard),
            scale = CardDefaults.scale(focusedScale = 1f),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = BorderStroke(3.dp, NovumPalette.Paper),
                    shape = NovumShapes.PosterCard,
                ),
            ),
            glow = CardDefaults.glow(glow = Glow.None, focusedGlow = Glow.None),
            colors = CardDefaults.colors(
                containerColor = NovumPalette.InkElevated,
                contentColor = NovumPalette.Paper,
                focusedContainerColor = NovumPalette.InkElevated,
                focusedContentColor = NovumPalette.Paper,
            ),
            image = {
                Box(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(imageFraction)
                        .background(NovumPalette.SurfaceHigh)
                        .testTag("detail-cast-image:${member.id ?: member.name}"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!imageLoaded) {
                        Icon(NovumIcons.Person, contentDescription = null,
                            modifier = Modifier.size(40.dp), tint = NovumPalette.PaperMuted)
                    }
                    NovumImage(
                        url = member.imageUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        onLoadState = { imageLoaded = it },
                    )
                }
            },
            title = {
                Text(
                    text = member.name,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp, start = 12.dp, end = 12.dp),
                    style = NovumType.CardTitle,
                    color = NovumPalette.Paper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            subtitle = {
                member.role?.takeIf(String::isNotBlank)?.let { role ->
                    Text(
                        text = role,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        style = NovumType.Caption,
                        color = NovumPalette.PaperMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )
    }
}

/** 分集简介在卡文里的行数（一行太少，给两行）。 */
private const val EPISODE_OVERVIEW_LINES = 2

/** JetStream CastAndCrewList uses the 144dp classic portrait-card width. */
private val CAST_CARD_WIDTH = 124.dp
private val CAST_CARD_GAP = 20.dp
private val CAST_CARD_BOTTOM_GAP = 16.dp
private val CAST_CARD_ASPECT = 1f / 1.8f
private const val CAST_IMAGE_FRACTION = .725f
private val CAST_CONTENT_INSET = 8.dp
private val CAST_TITLE_TO_ROW = 16.dp
