package com.novum.tv.ui.screen.detail

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.Season
import com.novum.tv.model.displayLine
import com.novum.tv.ui.component.NovumOptionListDialog

internal const val FOLLOW_SETTINGS = -1
internal const val SUBTITLES_OFF = -2

/**
 * 详情页浮层集合：
 * 版本选择 / 选轨 / 选季 / 整季标记，共用的 Dialog 独立窗口模式与行组件。
 */

/**
 * 版本选择浮层（多版本条目/分集）：序号列表用 designsystem 的
 * [NovumOptionListDialog]（与播放页抽屉换版本的浮层同源）。
 *
 * 行文 = 「电影名/剧名 · SxxExx · 清晰度 ·
 * 动态范围 · 码率」——前缀（[titlePrefix]）由页面按当前条目拼，规格三段取自
 * [MediaVersionOption.specs]；服务端没给规格时退回版本名 label。
 *
 * @param versions 候选版本。
 * @param titlePrefix 条目前缀（电影名/剧名，分集再带 SxxExx）。
 * @param selectedId 当前生效版本的 sourceId（高亮 + 初始焦点）。
 * @param onSelect 选中回调（携带 sourceId）。
 * @param onDismiss 关闭回调。
 * @param awaitKeyRelease 长按呼出时传 true：吞掉「松手」那一下 OK（
 *   「松开长按就直接选中播放了」）。
 */
@Composable
internal fun VersionDialog(
    versions: List<MediaVersionOption>,
    titlePrefix: String,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    awaitKeyRelease: Boolean = false,
    onFollowSettings: (() -> Unit)? = null,
) {
    val lines = versions.map { it.displayLine(titlePrefix = titlePrefix) } +
        listOfNotNull(if (onFollowSettings != null) stringResource(R.string.detail_track_follow_settings) else null)
    val selectedIndex = versions.indexOfFirst { it.sourceId == selectedId }
        .takeIf { it >= 0 }
        ?: 0
    NovumOptionListDialog(
        title = stringResource(R.string.detail_pref_dialog_version),
        options = lines,
        optionDetails = versions.map { it.detailsText() },
        selectedIndex = selectedIndex,
        onSelect = { index ->
            if (index == versions.size) onFollowSettings?.invoke() else onSelect(versions[index].sourceId)
        },
        onDismiss = onDismiss,
        awaitKeyRelease = awaitKeyRelease,
    )
}

/** 轨道使用当前版本列表的下标，-1 跟随设置，-2 关闭字幕。音轨不提供关闭项。 */
@Composable
internal fun DetailTrackDialog(
    isSubtitle: Boolean,
    tracks: List<MediaTrackOption>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val actions = listOfNotNull(
        FOLLOW_SETTINGS to stringResource(R.string.detail_track_follow_settings),
        if (isSubtitle) SUBTITLES_OFF to stringResource(R.string.player_drawer_subtitle_off) else null,
    )
    val rows = actions + tracks.mapIndexed { index, track -> index to track.label }
    NovumOptionListDialog(
        title = stringResource(if (isSubtitle) R.string.player_drawer_subtitle else R.string.player_drawer_audio),
        options = rows.map { it.second },
        selectedIndex = rows.indexOfFirst { it.first == selectedIndex }.coerceAtLeast(0),
        onSelect = { index -> onSelect(rows[index].first) },
        onDismiss = onDismiss,
    )
}

/** 当前季优先获取焦点，未看集数放在行尾，标题与焦点留白沿用共享列表。 */
@Composable
internal fun SeasonMenuDialog(
    seasons: List<Season>,
    selectedSeasonId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    NovumOptionListDialog(
        title = stringResource(R.string.detail_select_season),
        options = seasons.map { seasonDisplayName(it) },
        optionValues = seasons.map { season ->
            season.unplayedCount?.takeIf { it > 0 }?.let { stringResource(R.string.detail_season_unplayed, it) }
        },
        selectedIndex = seasons.indexOfFirst { it.id == selectedSeasonId }.takeIf { it >= 0 },
        onSelect = { index -> seasons.getOrNull(index)?.let { onSelect(it.id) } },
        onDismiss = onDismiss,
        width = SEASON_MENU_WIDTH,
    )
}

/** 两条操作都没有选中态。长按打开时由共享弹层吞掉松手事件。 */
@Composable
internal fun SeasonMarkDialog(
    onMarkWatched: () -> Unit,
    onMarkUnwatched: () -> Unit,
    onDismiss: () -> Unit,
    awaitKeyRelease: Boolean = false,
) {
    NovumOptionListDialog(
        title = stringResource(R.string.season_mark_title),
        options = listOf(stringResource(R.string.mark_season_watched), stringResource(R.string.mark_season_unwatched)),
        selectedIndex = null,
        onSelect = { index -> if (index == 0) onMarkWatched() else onMarkUnwatched() },
        onDismiss = onDismiss,
        awaitKeyRelease = awaitKeyRelease,
        width = SEASON_MENU_WIDTH,
    )
}

/** 季展示名统一为「第 x 季」；0 为特别篇。 */
@Composable
internal fun seasonDisplayName(season: Season): String = if (season.index == 0) {
    stringResource(R.string.season_special)
} else {
    stringResource(R.string.season_name, season.index)
}

/** 季选择与整季标记浮层宽度。 */
private val SEASON_MENU_WIDTH = 360.dp
