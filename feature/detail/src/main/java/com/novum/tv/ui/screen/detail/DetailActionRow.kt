package com.novum.tv.ui.screen.detail

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.Icon
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumFavoriteButton
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumIconButton
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumType

/**
 * 操作行：立即播放/继续播放 + 从头播放 +
 * 收藏 + 标为已看/未看 + 版本、字幕和音轨选择入口。
 *
 * 剧集播放按钮显示当前目标集号；电影使用「立即播放 / 继续播放」。
 * 多版本时若优先视频质量策略为「每次询问」，播放点击先弹版本层；长按播放/从头播放可手动选版本。
 * 已看/未看按钮切换当前集状态；遥控器菜单键或长按 OK 呼出整季标记浮层。
 * 电影的状态操作作用于整个条目。
 * 剧级态与集级态共用同一操作行：
 *   播放目标/已看目标 = 当前集（选中集或默认目标集）。
 *
 * 操作统一高度、图标和间距；播放保留文字，其余为等大的圆形次要动作。
 *
 * @param data 详情数据。
 * @param episode 当前集（剧集 = 选中集或默认目标集；电影为 null）。
 * @param playFocus 播放按钮的焦点索取器。
 * @param onPlay 播放回调（参数 = 起播位置覆盖毫秒；null 走续播规则、0 从头播放）。
 * @param onPlayLongClick 播放按钮长按：手动选择本次播放版本（多版本才挂）；null = 无。
 * @param onReplayLongClick 从头播放按钮长按：同上。
 * @param onToggleFavorite 收藏切换。
 * @param onTogglePlayed 已看/未看切换（目标 = 当前集或整个条目）。
 * @param onOpenOverview 打开完整简介；仅简介被截断时提供。
 * @param onMarkSeasonMenuOpen 呼出整季标记浮层（已看图标的菜单键/长按；电影无季不挂）
 *   参数 = 是否长按进入（长按的浮层要吞掉「松手」那一下 OK）。
 * @param onChooseVersion 多版本时打开版本选择页；单版本传 null。
 * @param onChooseAudio 当前版本有可选音轨时打开音轨选择页。
 * @param onChooseSubtitle 当前版本有可选字幕时打开字幕选择页。
 */
@Composable
internal fun ActionRow(
    data: MediaDetail,
    episode: Episode?,
    playFocus: FocusRequester,
    onPlay: (startPositionMs: Long?) -> Unit,
    onPlayLongClick: (() -> Unit)?,
    onReplayLongClick: (() -> Unit)?,
    onToggleFavorite: () -> Unit,
    onTogglePlayed: () -> Unit,
    onOpenOverview: (() -> Unit)? = null,
    onMarkSeasonMenuOpen: (byLongPress: Boolean) -> Unit,
    onChooseVersion: (() -> Unit)? = null,
    onChooseAudio: (() -> Unit)? = null,
    onChooseSubtitle: (() -> Unit)? = null,
) {
    // 剧集分集尚未加载/加载失败时无可播目标：主按钮禁用占位（防误播剧集 id），
    // 已看按钮同理禁用——否则会退化成「整条剧集标记已看」这种批量语义
    val playable = !data.isSeries || episode != null
    // 是否已有观影进度（决定「继续播放」文案与「从头播放」按钮是否出现）
    val resume = (episode?.progressMs ?: data.resumePositionMs) > 0L
    val playedState = episode?.played ?: data.played
    val episodeNumber = episode?.let { "S%02dE%02d".format(it.seasonIndex, it.index) }
        ?: if (data.type == "Episode" && data.seasonIndex != null && data.index != null) {
            "S%02dE%02d".format(data.seasonIndex, data.index)
        } else {
            null
        }
    val playLabel = when {
        // 剧集但分集尚未加载完时，不要先显示「立即播放」再闪成别的
        // （「进入页面闪一下播放两个字」）——先显示省略号占位
        data.isSeries && episode == null -> "…"
        episodeNumber != null -> stringResource(R.string.detail_play_episode, episodeNumber)
        resume -> stringResource(R.string.detail_resume)
        else -> stringResource(R.string.detail_play)
    }
    val selectionFade = remember { Animatable(1f) }
    var previousEpisodeId by remember { mutableStateOf(episode?.id) }
    LaunchedEffect(episode?.id) {
        if (previousEpisodeId != episode?.id) {
            previousEpisodeId = episode?.id
            selectionFade.snapTo(0f)
            selectionFade.animateTo(1f, animationSpec = tween(durationMillis = SELECTION_FEEDBACK_FADE_MS))
        }
    }
    // 只为实际图标和文字预留空间，电影不再沿用分集按钮的 280dp 固定宽度。
    val density = LocalDensity.current
    val actionHeight = maxOf(48.dp, with(density) { NovumType.ButtonLg.lineHeight.toDp() } + 16.dp)
    val actionIconSize = actionHeight * 0.4f
    val textMeasurer = rememberTextMeasurer()
    val textWidth = textMeasurer.measure(
        text = playLabel,
        style = NovumType.ButtonLg,
        maxLines = 1,
        softWrap = false,
    ).size.width.coerceAtLeast(1)
    val measuredTextWidth = with(density) { textWidth.toDp() }
    val maxTextWidth = DETAIL_PLAY_MAX_TEXT_WIDTH * density.fontScale.coerceAtLeast(1f)

    // 操作按钮成组：播放为文字主按钮，其余动作使用图标按钮并保留语义描述。
    // 「从头播放」只在有进度时渲染（标为已看后进度清零、按钮消失、右侧左移）。
    // 每个按钮包 key：标为已看会让「从头播放」消失、Row 兄弟槽位重排
    // 不加 key 的话聚焦节点被当作新实例重建、焦点凭空丢失。
    // 收藏/已看请求期间**保持可聚焦**（enabled 不随 busy 翻转）——busy 时点击
    // 由 ViewModel 守卫吞掉；enabled=false 会让聚焦节点瞬间失焦、焦点甩出。
    // 所有操作共用 48dp 基线和 16dp 间距，避免回放按钮单独放大一档。
    BoxWithConstraints {
        // 用户放大界面后，父级可能比档位上限还窄；缩字预算必须使用实际可用宽度。
        val fixedWidth = actionIconSize + ACTION_ICON_GAP + ACTION_HORIZONTAL_PADDING
        val availableTextWidth = measuredTextWidth.coerceAtMost(maxTextWidth)
            .coerceAtMost((maxWidth - fixedWidth - NovumDimens.FocusBleed * 2).coerceAtLeast(1.dp))
        val playButtonWidth = availableTextWidth + fixedWidth
        val textBudgetPx = with(density) { availableTextWidth.roundToPx() }
        val playTextStyle = remember(playLabel, textBudgetPx, textMeasurer, density) {
            fun scaledStyle(scale: Float) = NovumType.ButtonLg.copy(
                fontSize = NovumType.ButtonLg.fontSize * scale,
                letterSpacing = NovumType.ButtonLg.letterSpacing * scale,
                lineHeight = NovumType.ButtonLg.lineHeight * scale,
            )
            if (textWidth <= textBudgetPx) NovumType.ButtonLg else {
                // Android 大字体采用非线性缩放，不能从原始字宽按比例猜测字号。
                // 在实际字体渲染器中寻找可完整容纳文案的最大字号，并缓存测量结果。
                var fits = 0f
                var tooWide = 1f
                repeat(10) {
                    val candidate = (fits + tooWide) / 2f
                    val measured = textMeasurer.measure(
                        text = playLabel, style = scaledStyle(candidate), maxLines = 1, softWrap = false,
                    )
                    if (measured.size.width <= textBudgetPx) fits = candidate else tooWide = candidate
                }
                scaledStyle(fits)
            }
        }
        val iconCount = (if (resume) 3 else 2) +
            listOfNotNull(onOpenOverview, onChooseVersion, onChooseSubtitle, onChooseAudio).size
        val totalWidth = playButtonWidth + (actionHeight + ACTION_ROW_GAP) * iconCount
        DetailActionStrip(scrollable = totalWidth > maxWidth) {
        key("play") {
            NovumButton(
                onClick = { onPlay(null) },
                onLongClick = onPlayLongClick,
                primary = true,
                enabled = playable,
                modifier = Modifier
                    .height(actionHeight)
                    .width(playButtonWidth)
                    .focusRequester(playFocus),
                centerContent = true,
            ) {
                Icon(NovumIcons.Play, contentDescription = null, modifier = Modifier.size(actionIconSize))
                Spacer(Modifier.width(ACTION_ICON_GAP))
                Text(
                    text = playLabel,
                    style = playTextStyle,
                    modifier = Modifier.graphicsLayer { alpha = selectionFade.value },
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (resume) {
            key("replay") {
                NovumIconButton(
                    onClick = { onPlay(0L) },
                    onLongClick = onReplayLongClick,
                    enabled = playable,
                    icon = NovumIcons.Replay,
                    contentDescription = stringResource(R.string.detail_play_from_head),
                    size = actionHeight,
                )
            }
        }
        key("favorite") {
            NovumFavoriteButton(
                contentDescription = stringResource(
                    if (data.isFavorite == true) R.string.detail_favorited else R.string.detail_favorite,
                ),
                onClick = onToggleFavorite,
                size = actionHeight,
                selected = data.isFavorite == true,
            )
        }
        key("played") {
            // 眼睛 = 未看，实心勾 = 已看；两态形状与颜色都不同。
            // 点击切换当前集状态；遥控器菜单键或长按 OK
            // 呼出整季标记浮层（电影没有季，两者都不挂）
            NovumIconButton(
                icon = if (playedState) NovumIcons.CheckFilled else NovumIcons.Eye,
                contentDescription = stringResource(
                    if (playedState) R.string.detail_mark_unplayed else R.string.detail_mark_played,
                ),
                onClick = onTogglePlayed,
                size = actionHeight,
                onLongClick = if (data.isSeries) ({ onMarkSeasonMenuOpen(true) }) else null,
                enabled = playable,
                selected = playedState,
                modifier = Modifier
                    .graphicsLayer { alpha = selectionFade.value }
                    .onPreviewKeyEvent { event ->
            // 在 preview 阶段拦截 Menu；图标钮自身不消费该键：
                    // onKeyDown 类的后置拦截会被 clickable 的焦点容器吞掉）
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Menu && data.isSeries) {
                        onMarkSeasonMenuOpen(false)
                        true
                    } else {
                        false
                    }
                },
            )
        }
        if (onOpenOverview != null) {
            key("overview") {
                NovumIconButton(
                    icon = NovumIcons.Info,
                    contentDescription = stringResource(R.string.detail_overview_read_full),
                    onClick = onOpenOverview,
                    size = actionHeight,
                )
            }
        }
        if (onChooseVersion != null) {
            key("version") {
                NovumIconButton(
                    icon = NovumIcons.Versions,
                    contentDescription = stringResource(R.string.detail_select_version),
                    onClick = onChooseVersion,
                    size = actionHeight,
                )
            }
        }
        if (onChooseSubtitle != null) {
            key("subtitle") {
                NovumIconButton(
                    icon = NovumIcons.Subtitle,
                    contentDescription = stringResource(R.string.detail_select_subtitle),
                    onClick = onChooseSubtitle,
                    size = actionHeight,
                )
            }
        }
        if (onChooseAudio != null) {
            key("audio") {
                NovumIconButton(
                    icon = NovumIcons.Audio,
                    contentDescription = stringResource(R.string.detail_select_audio),
                    onClick = onChooseAudio,
                    size = actionHeight,
                )
            }
        }
    }
    }
}

/** 详情页的向下键直接前往选季或演员区。放大界面时仍需用左右键到达全部操作。 */
@Composable
private fun DetailActionStrip(scrollable: Boolean, content: @Composable RowScope.() -> Unit) {
    NovumFocusScrollScope(deadZone = 0.dp) {
        Row(
            modifier = if (scrollable) {
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = NovumDimens.FocusBleed)
            } else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ACTION_ROW_GAP),
            content = content,
        )
    }
}

/**
 * 详情元信息段（与首页 Hero 同款口径）：年份 · 类型 · 分级 ·
 * 分辨率 · 片长 · 评分，详情页在尾部追加季数与连载状态。
 *
 * 不展示「N 集」：服务端 ChildCount 对剧集不可靠，集数由选集面板呈现。
 *
 * @param data 详情数据。
 * @param seasonCount 季数；仅剧集且大于 1 时展示。
 */
@Composable
internal fun detailMetaParts(
    data: MediaDetail,
    seasonCount: Int,
): List<String> {
    val typeLabel = when (data.type) {
        "Movie" -> stringResource(R.string.home_entry_movie)
        "Series" -> stringResource(R.string.home_entry_series)
        // 分集条目（罕见：深链直达单集）类型位给 SxxExx 集号
        "Episode" -> run {
            val s = data.seasonIndex
            val e = data.index
            if (s != null && e != null) "S%02dE%02d".format(s, e) else null
        }
        else -> null
    }
    val status = when (data.status) {
        "Continuing" -> stringResource(R.string.detail_status_continuing)
        "Ended" -> stringResource(R.string.detail_status_ended)
        else -> null
    }
    val runtime = data.runtimeMinutes
        ?.takeIf { it > 0 }
        ?.let { stringResource(R.string.detail_minutes, it) }
    val seasons = seasonCount
        .takeIf { it > 1 }
        ?.let { stringResource(R.string.detail_seasons_count, it) }
    return listOfNotNull(
        data.year?.toString(),
        typeLabel,
        data.officialRating,
        data.resolution,
        runtime,
        // 评分展示与首页 Hero 一致，不带星号前缀。
        data.rating?.takeIf { it > 0f }?.let { String.format(java.util.Locale.US, "%.1f", it) },
        seasons,
        status,
    )
}


/** 详情操作行统一间距。 */
private val ACTION_ROW_GAP = 16.dp

/** 图标与实际文案决定宽度；异常长集号仍限制在原有按钮预算内。 */
private val DETAIL_PLAY_MAX_TEXT_WIDTH = 200.dp
private val ACTION_ICON_GAP = 8.dp
private val ACTION_HORIZONTAL_PADDING = 48.dp


/** Briefly fades selected-episode labels and watch state when D-pad focus changes. */
private const val SELECTION_FEEDBACK_FADE_MS = 150
