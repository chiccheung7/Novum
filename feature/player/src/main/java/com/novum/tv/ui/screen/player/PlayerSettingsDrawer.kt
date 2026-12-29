package com.novum.tv.ui.screen.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.data.repository.displayTitle
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SEEK_STEP_STEPS
import com.novum.tv.model.DanmuArea
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.DanmuSize
import com.novum.tv.model.DanmuSpeed
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.displayLine
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.NovumChip
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.ui.component.NovumSwitchRow
import com.novum.tv.ui.component.NovumTextField
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 播放设置抽屉的分区。 */
internal enum class DrawerTab(
    /** tab 文案资源。 */
    val labelRes: Int,
) {
    /** 选集（抽屉内直接换集，不必退回详情页）。 */
    Episodes(R.string.detail_episodes),

    /** 当前播放条目的媒体版本；剧集按当前分集展示。 */
    Versions(R.string.player_drawer_versions),

    /** 当前集简介（独立一页，不与选集挤在一起）。 */
    Overview(R.string.player_drawer_overview),

    Subtitle(R.string.player_drawer_subtitle),

    /** 弹幕（UHDNOW 原生能力；开关/渲染参数/匹配与手动搜索）。 */
    Danmaku(R.string.player_drawer_danmaku),
    WatchParty(R.string.party_title),

    Audio(R.string.player_drawer_audio),
    Quality(R.string.player_drawer_quality),
    Playback(R.string.player_drawer_playback),
}


/**
 * 一条可切换的轨道选项。
 *
 * @param id 当前 Tracks 中的组索引与轨道索引，仅在配套 runtimeGroup 快照仍匹配时有效。
 * @param label 展示名（音轨语言/声道，字幕语言/名称）。
 * @param selected 是否为当前启用项。
 * @param language ISO 语言码（条目记忆定位轨道用；关闭字幕项为 null）。
 */
internal data class TrackOption(
    val id: String,
    val label: String,
    val selected: Boolean,
    val language: String? = null,
    /** 音轨编码展示名（如「AC-3」「TrueHD」）；字幕轨为 null。 */
    val codec: String? = null,
    val formatId: String? = null,
    val supported: Boolean = true,
    /** 容器原始 Format.label（空串 = 容器没给标题）；条目记忆按它定位轨道。 */
    val rawLabel: String = "",
    /** 音轨声道数（>0 时用于记忆定位同语言的多条轨）；未知/字幕为 null。 */
    val channels: Int? = null,
    /** 运行时轨道组快照，防止重取计划后沿用旧抽屉行的数字索引。 */
    val runtimeGroup: androidx.media3.common.TrackGroup? = null,
    /** 实际解码格式，用于区分可调样式的文本字幕和保留图像几何的位图字幕。 */
    val sampleMimeType: String? = null,
)

/**
 * 播放实时状态（画质 tab「实时播放状态」分区的数据载体）。
 *
 * State 字段由 PlayerStage 的播放器 listener（画面尺寸）与 500ms 轮询
 * 写入。OSD 只读取视频格式和实时网速，详细诊断按需采集。
 */
internal class PlayerLiveStats {
    /** 系统公开 API 报告的显示模式，不等同于对物理面板时序的独立测量。 */
    var displayMode by mutableStateOf<String?>(null)

    /** 解码画面宽（onVideoSizeChanged；0 = 未上报）。 */
    var videoWidth by mutableIntStateOf(0)

    /** 解码画面高。 */
    var videoHeight by mutableIntStateOf(0)

    var videoFormat by mutableStateOf<androidx.media3.common.Format?>(null)

    var runtime by mutableStateOf(com.novum.tv.core.player.EngineRuntimeStats.EMPTY)

    /** 音频输出路径文案（实时）：如「PCM 解码」「bitstream 直通」；null = 拿不到。 */
    var audioOutput by mutableStateOf<String?>(null)
    var network by mutableStateOf(NetworkTransferSample())
}

/**
 * 播放设置抽屉，页签固定、内容独立滚动，焦点限制在抽屉内。
 *
 * @param initialTab 打开时定位的页签，音轨与字幕按钮可直达对应页。
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerSettingsDrawer(
    visible: Boolean,
    initialTab: DrawerTab,
    onTabsFocusChanged: (Boolean) -> Unit,
    /** 抽屉容器修饰符（右侧滑入层的对齐锚点等）。 */
    modifier: Modifier = Modifier,
    watchPartyAvailable: Boolean = false,
    onPartyOpenMedia: (String, String) -> Unit = { _, _ -> },
    /** 调节行（延迟/字号/高度）是否持有焦点的回调（父层据此放行左右键给无级调节）。 */
    onAdjustFocusChanged: (Boolean) -> Unit = {},
    audioTracks: List<TrackOption>,
    textTracks: List<TrackOption>,
    passthrough: Boolean,
    plan: PlaybackPlan,
    title: String = "",
    subtitle: String,
    audioLabel: String,
    subtitleLabel: String,
    onSelectAudio: (TrackOption) -> Unit,
    onSelectText: (TrackOption) -> Unit,
    onTogglePassthrough: () -> Unit,
    /** 播放实时状态（画质 tab「实时播放状态」分区）；null = 未提供，不渲染该分区。 */
    liveStats: PlayerLiveStats? = null,
    /** 当前季分集（选集 tab）；电影为空。 */
    episodes: List<Episode> = emptyList(),
    /** 当前播放分集 id（选集 tab 高亮）；电影为 null。 */
    currentEpisodeId: String? = null,
    /** 选集 tab 选中某集（由外部换集：替换当前播放页）。 */
    onSelectEpisode: (String) -> Unit = {},
    /** 当前条目的版本列表；剧集由当前分集提供。 */
    versions: List<MediaVersionOption> = emptyList(),
    versionTitlePrefix: String = "",
    selectedVersionId: String? = null,
    onSelectVersion: (String) -> Unit = {},
    changingStream: Boolean = false,
    /** 影片/剧集简介（简介 tab 兜底；电影只有它）。 */
    overview: String? = null,
    /** 音频延迟毫秒（音画同步微调；直通 bitstream 路径不生效）。 */
    audioDelayMs: Long = 0L,
    /** 音频延迟 ±100ms 步进回调。 */
    onAudioDelayChanged: (Long) -> Unit = {},
    /** 字幕延迟毫秒。 */
    subtitleDelayMs: Long = 0L,
    /** 字幕延迟 ±100ms 步进回调。 */
    onSubtitleDelayChanged: (Long) -> Unit = {},
    /** 字幕字号档位（1 小 – 4 超大，抽屉字幕 tab 加调节入口）。 */
    subtitleSize: Int = 2,
    /** 字幕字号切换回调（OK 循环档位，立即生效并持久化）。 */
    onSubtitleSizeChanged: (Int) -> Unit = {},
    subtitleWeight: Int = 1,
    onSubtitleWeightChanged: (Int) -> Unit = {},
    /** 字幕抬升档位（0=默认居中，1/2 上移，3/4 下移）。 */
    subtitleOffsetLevel: Int = 0,
    /** 字幕抬升切换回调（OK 循环档位，立即生效并持久化）。 */
    onSubtitleOffsetLevelChanged: (Int) -> Unit = {},
    introEndMs: Long? = null,
    outroStartMs: Long? = null,
    onSetIntroEndMarker: () -> Unit = {},
    onSetOutroStartMarker: () -> Unit = {},
    onClearIntroEndMarker: () -> Unit = {},
    onClearOutroStartMarker: () -> Unit = {},
    /** 弹幕会话（配置/加载状态/数据/偏移/搜索流程）。 */
    danmu: DanmuSession = DanmuSession(),
    /** 弹幕操作回调束（null = 弹幕交互不可用，tab 只展示状态）。 */
    danmuActions: DanmuActions? = null,
    /** 弹幕手动搜索的预填关键词（当前标题）。 */
    danmuSearchPrefill: String = "",
    /** True only when the selected ASS track has a live native rendering session. */
    libassActive: Boolean = false,
    /** 播放内核与策略共用设置快照，变更由上层按当前进度重建。 */
    playbackSettings: AppSettings? = null,
    onPlaybackSettingsChanged: (AppSettings) -> Unit = {},
    onSeekForwardStepSecondsChanged: (Int) -> Unit = {},
    onSeekBackStepSecondsChanged: (Int) -> Unit = {},
    onClose: () -> Unit = {},
) {
    // On the usual 960dp TV viewport, the former 560dp panel covered most of the film.
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val viewportWidth = with(LocalDensity.current) { windowWidth.toDp() }
    val drawerWidth = (viewportWidth * .42f).coerceAtMost(DRAWER_MAX_WIDTH)
    // 抽屉关闭时结束本次选集浏览，退出动画未完成就重开也应创建新的列表。
    val episodeOpening = if (visible) remember { Any() } else null
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(DRAWER_ANIM_MS)) { it },
        exit = slideOutHorizontally(tween(DRAWER_ANIM_MS)) { it },
        modifier = modifier,
    ) {
        // A quick reopen can interrupt the exit animation before this content is
        // disposed. Reset on every opening, including that still-mounted case.
        var currentTab by remember { mutableStateOf(initialTab) }
        LaunchedEffect(visible, initialTab) {
            if (visible) currentTab = initialTab
        }
        // 调节行获焦计数：多个调节行间焦点转移时 +1/-1 抵消，避免 false 闪烁
        // 导致父层误吞左右键。>0 = 有调节行获焦 → 父层放行左右键给无级调节。
        var adjustFocusCount by remember { mutableIntStateOf(0) }
        fun onAdjustFocus(focused: Boolean) {
            adjustFocusCount = (adjustFocusCount + if (focused) 1 else -1).coerceAtLeast(0)
            onAdjustFocusChanged(adjustFocusCount > 0)
        }
        val tabFocus = remember { FocusRequester() }
        val tabRowScroll = rememberScrollState()
        // 内容区独立滚动：标题与 tab 固定在上方，翻到列表底部也能直接切 tab
        val contentScroll = rememberScrollState()
        val playingIndex = if (currentTab == DrawerTab.Episodes) {
            remember(episodes, currentEpisodeId) { episodes.indexOfFirst { it.id == currentEpisodeId } }
        } else -1
        val contentList = if (currentTab == DrawerTab.Episodes) {
            // 退出时保留最后一帧的位置。重开、切回选集或分集迟到时直接从当前集布局。
            var previousOpening by remember { mutableStateOf(episodeOpening) }
            if (episodeOpening != null) SideEffect { previousOpening = episodeOpening }
            remember(episodeOpening ?: previousOpening, currentEpisodeId, playingIndex) {
                LazyListState(playingIndex.coerceAtLeast(0))
            }
        } else rememberLazyListState()
        val lazyContent = currentTab == DrawerTab.Episodes || currentTab == DrawerTab.Danmaku
        var manualDanmuSearch by remember { mutableStateOf(false) }
        val showingSearch = visible && currentTab == DrawerTab.Danmaku && manualDanmuSearch && danmu.config.enabled
        val searchFocus = rememberDanmuSearchUiState(danmu.search.takeIf { showingSearch }, contentList)
        fun backFromDrawer() {
            if (showingSearch && danmu.search != DanmuSearch.Idle && danmuActions != null) danmuActions.closeSearch()
            else onClose()
        }
        BackHandler(enabled = visible, onBack = ::backFromDrawer)
        val focusManager = LocalFocusManager.current
        val drawerScope = rememberCoroutineScope()
        // AnimatedVisibility can finish its enter transition after the first frame. Keep
        // trying while the drawer's focus tree is becoming active so the initial tab cannot
        // fall back to a control behind the drawer.
        // Remove the request while exiting so a delayed retry cannot steal focus
        // from the controls. Reopening starts a fresh bounded focus hand-off.
        if (visible) NovumInitialFocus(tabFocus, key = initialTab)
        val playingEpisodeFocus = remember(currentEpisodeId) { FocusRequester() }
        if (currentTab != DrawerTab.Episodes) LaunchedEffect(currentTab, currentEpisodeId) {
            if (lazyContent) contentList.scrollToItem(0) else contentScroll.scrollTo(0)
        }
        LaunchedEffect(versions.size) {
            if (versions.size <= 1 && currentTab == DrawerTab.Versions) {
                currentTab = DrawerTab.Episodes
            }
        }

        /**
         * 上下键：优先交给焦点系统（内容行之间移动，获焦行自带 bring-into-view）；
         * 没有可移动的焦点目标（只读页/列表到头）才整页滚动。
         */
        fun verticalKey(direction: FocusDirection): Boolean {
            if (focusManager.moveFocus(direction)) return true
            val down = direction == FocusDirection.Down
            if (lazyContent) {
                if (down && !contentList.canScrollForward || !down && !contentList.canScrollBackward) return false
                val layout = contentList.layoutInfo
                val step = (layout.viewportEndOffset - layout.viewportStartOffset) * DRAWER_SCROLL_PAGE_RATIO * if (down) 1f else -1f
                drawerScope.launch { contentList.animateScrollBy(step, tween(DRAWER_SCROLL_ANIM_MS)) }
                return true
            }
            if (down && !contentScroll.canScrollForward) return false
            if (!down && !contentScroll.canScrollBackward) return false
            // 按视口高度的 85% 翻页：一屏多一点，读起来不会"跳过头"
            val viewport = contentScroll.viewportSize.takeIf { it > 0 } ?: return false
            val step = viewport * DRAWER_SCROLL_PAGE_RATIO * if (down) 1f else -1f
            drawerScope.launch {
                contentScroll.animateScrollBy(step, tween(DRAWER_SCROLL_ANIM_MS))
            }
            return true
        }

        Column(
            modifier = Modifier
                .width(drawerWidth + DRAWER_EDGE_INSET)
                .fillMaxHeight(.90f)
                .padding(end = DRAWER_EDGE_INSET)
                .testTag("player-settings-drawer")
                // 深色磨砂玻璃面板，保证白色文字的对比度。
                .novumGlassPanel()
                // 四向困焦：列表翻到顶/底、tab 行到头时
                // 焦点搜索会逃出抽屉落到根节点（高亮凭空消失）——exit 一律取消
                // 边界处焦点停在原地；抽屉内芯片↔内容的上下移动不受影响
                // properties 必须在组 target 前，否则会困住子 tab 组，连内容区也进不去。
                // 退出动画期间节点仍在；关闭后要允许父层把焦点交还控制条。
                .focusProperties { onExit = { if (visible) cancelFocusChange() } }
                // 抽屉是独立焦点组：内部导航由组内节点完成，不向控制条逃逸
                .focusGroup()
                // 上下键：焦点优先、翻页兜底（只读页没有可聚焦行，靠这条才翻得动）
                .onPreviewKeyEvent { event ->
                    if (event.key == Key.Back) {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            backFromDrawer()
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> verticalKey(FocusDirection.Down)
                        Key.DirectionUp -> verticalKey(FocusDirection.Up)
                        else -> false
                    }
                },
        ) {
            // ---- 固定头：标题 + tab（不随内容滚动）----
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.player_drawer_title),
                    style = NovumType.Section,
                    color = NovumPalette.Paper,
                )

                // 标签栏保留滚动与遥控器焦点路径，不加遮挡标签的方向符号。
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusGroup()
                        .onFocusChanged { onTabsFocusChanged(it.hasFocus) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(tabRowScroll)
                            .padding(4.dp),
                    ) {
                        DrawerTab.entries
                            .filter { tab -> tab != DrawerTab.Versions || versions.size > 1 }
                            .filter { tab -> tab != DrawerTab.Playback || playbackSettings != null }
                            .filter { tab -> tab != DrawerTab.WatchParty || watchPartyAvailable }
                            .forEach { tab ->
                            NovumChip(
                                label = stringResource(tab.labelRes),
                                selected = tab == currentTab,
                                onClick = { currentTab = tab },
                                focusRequester = tabFocus.takeIf { tab == initialTab },
                                // 季末无法把当前集滚到首行。仅在它可见时直达，避免指向已卸载的行。
                                modifier = if (tab == DrawerTab.Episodes && playingIndex >= 0) {
                                    Modifier.focusProperties {
                                        if (contentList.layoutInfo.visibleItemsInfo.any { it.key == currentEpisodeId }) {
                                            down = playingEpisodeFocus
                                        }
                                    }
                                } else Modifier,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // 让焦点行连同上下留白完整滚入视口，避免被全局滚动死区截住。
            NovumFocusScrollScope(focusMargin = 6.dp, deadZone = 0.dp) {
                if (lazyContent) {
                    LazyColumn(
                        state = contentList,
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("player-drawer-list"),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (currentTab == DrawerTab.Episodes) {
                            if (episodes.isEmpty()) item("episodes-empty") { HintRow(stringResource(R.string.player_drawer_no_episodes)) }
                            items(episodes, key = { it.id }, contentType = { "episode" }) { episode ->
                                EpisodeDrawerRow(episode, currentEpisodeId, playingEpisodeFocus, onSelectEpisode)
                            }
                        } else {
                            danmakuItems(danmu, danmuActions, danmuSearchPrefill, manualDanmuSearch,
                                onManualSearchChanged = { manualDanmuSearch = it }, searchFocus = searchFocus,
                                onAdjustFocus = ::onAdjustFocus)
                        }
                    }
                } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(contentScroll)
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when (currentTab) {
                        DrawerTab.WatchParty -> WatchPartyPanel(
                            createAssetId = plan.mediaSourceId,
                            onOpenMedia = { item, asset, _ -> onPartyOpenMedia(item, asset) },
                        )
                        DrawerTab.Episodes, DrawerTab.Danmaku -> Unit

                        DrawerTab.Versions -> VersionsTab(
                            versions = versions,
                            titlePrefix = versionTitlePrefix.ifBlank { title },
                            selectedVersionId = selectedVersionId,
                            onSelectVersion = onSelectVersion,
                            switching = changingStream,
                        )

                        DrawerTab.Overview -> OverviewTab(
                            title = title,
                            episode = episodes.firstOrNull { it.id == currentEpisodeId },
                            overview = overview,
                        )

                        DrawerTab.Subtitle -> SubtitleTab(
                            libassActive = libassActive,
                            textTracks = textTracks,
                            subtitleDelayMs = subtitleDelayMs,
                            onSubtitleDelayChanged = onSubtitleDelayChanged,
                            subtitleSize = subtitleSize,
                            onSubtitleSizeChanged = onSubtitleSizeChanged,
                            subtitleWeight = subtitleWeight,
                            onSubtitleWeightChanged = onSubtitleWeightChanged,
                            subtitleOffsetLevel = subtitleOffsetLevel,
                            onSubtitleOffsetLevelChanged = onSubtitleOffsetLevelChanged,
                            onSelectText = onSelectText,
                            onAdjustFocus = ::onAdjustFocus,
                        )

                        DrawerTab.Audio -> AudioTab(
                            audioTracks = audioTracks,
                            passthrough = passthrough,
                            passthroughEnabled = !changingStream,
                            audioDelayMs = audioDelayMs,
                            onAudioDelayChanged = onAudioDelayChanged,
                            onSelectAudio = onSelectAudio,
                            onTogglePassthrough = onTogglePassthrough,
                            onAdjustFocus = ::onAdjustFocus,
                        )

                        DrawerTab.Quality -> QualityTab(
                            plan = plan,
                            subtitle = subtitle,
                            audioLabel = audioLabel,
                            subtitleLabel = subtitleLabel,
                            liveStats = liveStats,
                        )

                        DrawerTab.Playback -> playbackSettings?.let {
                            PlaybackSettingsTab(
                                settings = it,
                                showSeekSteps = true,
                                onChange = onPlaybackSettingsChanged,
                                onSeekForwardStepSecondsChanged = onSeekForwardStepSecondsChanged,
                                onSeekBackStepSecondsChanged = onSeekBackStepSecondsChanged,
                                onAdjustFocus = ::onAdjustFocus,
                            )
                            PlaybackMarkerRows(
                                introEndMs = introEndMs,
                                outroStartMs = outroStartMs,
                                onSetIntroEndMarker = onSetIntroEndMarker,
                                onSetOutroStartMarker = onSetOutroStartMarker,
                                onClearIntroEndMarker = onClearIntroEndMarker,
                                onClearOutroStartMarker = onClearOutroStartMarker,
                                onAdjustFocus = ::onAdjustFocus,
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

/**
 * 选集 tab：当前季分集列表，OK 换集。
 *
 * 行文与详情页选集卡同口径「SxxExx · 集标题」；当前集以选中态标记
 * 有进度的集在行尾显示剩余时长、已看完显示「已看完」。换集由外部走
 * `onOpenEpisode`（替换当前播放页，不叠加返回栈）。
 *
 * 集简介已独立成「简介」页，这里只留列表——长简介不再把选集挤到屏幕外。
 *
 * @param episode 当前行的分集。
 * @param currentEpisodeId 当前播放分集 id。
 * @param playingEpisodeFocus 选集页签按下时直达当前集。
 * @param onSelectEpisode 选中某集（外部换集）。
 */
@Composable
private fun EpisodeDrawerRow(
    episode: Episode,
    currentEpisodeId: String?,
    playingEpisodeFocus: FocusRequester,
    onSelectEpisode: (String) -> Unit,
) {
    val runtime = episode.runtimeMinutes
    val progress = episode.progressRatio
    val value = when {
        episode.played -> null
        progress != null && runtime != null -> stringResource(
            R.string.detail_episode_remaining,
            ((runtime * (1f - progress)).toInt()).coerceAtLeast(1),
        )
        else -> null
    }
    DrawerRow(
        label = drawerEpisodeLabel(episode.seasonIndex, episode.index, episode.title),
        value = value,
        selected = episode.id == currentEpisodeId,
        focusRequester = playingEpisodeFocus.takeIf { episode.id == currentEpisodeId },
        played = episode.played,
        onClick = { onSelectEpisode(episode.id) },
    )
}

/** 当前播放条目的版本页；剧集数据按当前分集提供，版本切换会保留播放位置。 */
@Composable
private fun VersionsTab(
    versions: List<MediaVersionOption>,
    titlePrefix: String,
    selectedVersionId: String?,
    onSelectVersion: (String) -> Unit,
    switching: Boolean,
) {
    if (versions.isEmpty()) {
        HintRow(stringResource(R.string.player_drawer_no_versions))
        return
    }
    versions.forEach { version ->
        DrawerRow(
            label = version.displayLine(titlePrefix = titlePrefix),
            value = null,
            selected = version.sourceId == selectedVersionId,
            enabled = !switching && version.sourceId != selectedVersionId,
            onClick = { onSelectVersion(version.sourceId) },
        )
    }
}

/**
 * 简介 tab：当前集（电影为整部影片）的完整简介。
 *
 * 简介是"读"的内容而不是"选"的内容，独立成页后可以尽情滚动，
 * 不再挤压选集列表；分集没有简介时回落到剧集/影片简介。
 *
 * @param title 影片/剧集标题（无分集时作页首标题）。
 * @param episode 当前播放分集；电影为 null。
 * @param overview 影片/剧集简介（兜底）。
 */
@Composable
internal fun OverviewTab(
    title: String,
    episode: Episode?,
    overview: String?,
) {
    // 集号单独展示，标题去除重复前缀。
    val episodeLabel = episode?.let { episodeCode(it.seasonIndex, it.index) }
    val heading = episode?.let { stripEpisodePrefix(it.title) }?.takeIf { it.isNotBlank() }
        ?: title
    val meta = listOfNotNull(
        episodeLabel,
        episode?.runtimeMinutes?.let { stringResource(R.string.detail_minutes, it) },
        episode?.premiereDate?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    if (heading.isNotBlank()) {
        Text(
            text = heading,
            style = NovumType.BodyStrong,
            color = NovumPalette.Paper,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    if (meta.isNotBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = meta,
            style = NovumType.Caption,
            color = NovumPalette.PaperMuted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    val rawBody = episode?.overview?.takeIf { it.isNotBlank() }
        ?: overview?.takeIf { it.isNotBlank() }
    val body = drawerOverviewBody(heading, rawBody)
    Spacer(modifier = Modifier.height(14.dp))
    Text(
        text = body ?: stringResource(R.string.player_drawer_no_overview),
        style = NovumType.Synopsis,
        color = NovumPalette.PaperFaint,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/** Save the current position as the series/film's opening and ending boundaries. */
@Composable
internal fun PlaybackMarkerRows(
    introEndMs: Long?,
    outroStartMs: Long?,
    onSetIntroEndMarker: () -> Unit,
    onSetOutroStartMarker: () -> Unit,
    onClearIntroEndMarker: () -> Unit,
    onClearOutroStartMarker: () -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
) {
    PlaybackMarkerRow(
        label = stringResource(R.string.player_marker_intro_action),
        resetDescription = stringResource(R.string.player_marker_intro_reset_description),
        positionMs = introEndMs,
        onSet = onSetIntroEndMarker,
        onClear = onClearIntroEndMarker,
        onAdjustFocus = onAdjustFocus,
    )
    PlaybackMarkerRow(
        label = stringResource(R.string.player_marker_outro_action),
        resetDescription = stringResource(R.string.player_marker_outro_reset_description),
        positionMs = outroStartMs,
        onSet = onSetOutroStartMarker,
        onClear = onClearOutroStartMarker,
        onAdjustFocus = onAdjustFocus,
    )
}

/** Keep each marker and its reset action on the same remote-navigable line. */
@Composable
private fun PlaybackMarkerRow(
    label: String,
    resetDescription: String,
    positionMs: Long?,
    onSet: () -> Unit,
    onClear: () -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
) {
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val markerFocus = remember { FocusRequester() }
    var resetRevision by remember { mutableIntStateOf(0) }
    if (resetRevision > 0) NovumInitialFocus(markerFocus, key = resetRevision)
    Row(
        modifier = Modifier.fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .onFocusChanged {
                onAdjustFocus(it.hasFocus)
                if (it.hasFocus) scope.launch { bringIntoView.bringIntoView() }
            }
            // 从右上方开关下移时，空间搜索容易先命中“重置”。竖向进入优先落在标记按钮。
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Down || requestedFocusDirection == FocusDirection.Up) {
                        markerFocus.requestFocus()
                    }
                }
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NovumOptionRow(
            text = label,
            value = positionMs?.let(::formatTime) ?: stringResource(R.string.player_marker_unset),
            selected = positionMs != null,
            onClick = onSet,
            modifier = Modifier.weight(1f),
            focusRequester = markerFocus,
        )
        NovumOptionRow(
            text = stringResource(R.string.player_marker_reset_action),
            selected = false,
            onClick = {
                onClear()
                resetRevision++
            },
            enabled = positionMs != null,
            modifier = Modifier.width(112.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f))
                // 上拉菜单将未处理的左键解释为返回，本行应优先回到左侧的标记操作。
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.DirectionLeft) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) markerFocus.requestFocus()
                    true
                }
                .semantics { contentDescription = resetDescription },
        )
    }
}

/** 集名前缀：`第1集` / `S01E01` / `EP01` 及其后的分隔符；简介页标题只留纯集名。 */
private val EPISODE_PREFIX = Regex(
    // 中文用 \uXXXX 写：UI 源码禁止出现中文字面量（UiCopyContractTest 会拦），
    // 这是正则而不是用户文案。
    """^\s*(?:\u7B2C\s*[0-9\u4E00\u4E8C\u4E09\u56DB\u4E94\u516D\u4E03\u516B\u4E5D\u5341\u767E]+\s*[\u96C6\u8BDD\u8A71\u56DE]|[Ss]\d{1,2}\s*[Ee]\d{1,3}|[Ee][Pp]?\d{1,4})\s*[\u00B7:\uFF1A\-\u2014]?\s*""",
)

/** 去掉集名里的编号前缀（编号已经在元信息行单独展示）。 */
internal fun stripEpisodePrefix(title: String): String =
    title.replace(EPISODE_PREFIX, "").trim()

/** 两位是最小补零宽度，不截断第 100 集及之后的真实集号。 */
internal fun episodeCode(seasonIndex: Int, episodeIndex: Int): String =
    "S%02dE%02d".format(seasonIndex, episodeIndex)

/** 集号只展示一次；源标题若只有编号，列表直接显示标准集号。 */
internal fun drawerEpisodeLabel(seasonIndex: Int, episodeIndex: Int, title: String): String {
    val name = stripEpisodePrefix(title)
    return listOf(episodeCode(seasonIndex, episodeIndex), name).filter { it.isNotBlank() }.joinToString(" · ")
}

/** 字幕开关、样式和同步调节、可切换的轨道。 */
@Composable
private fun SubtitleTab(
    libassActive: Boolean,
    textTracks: List<TrackOption>,
    subtitleDelayMs: Long,
    onSubtitleDelayChanged: (Long) -> Unit,
    subtitleSize: Int,
    onSubtitleSizeChanged: (Int) -> Unit,
    subtitleWeight: Int,
    onSubtitleWeightChanged: (Int) -> Unit,
    subtitleOffsetLevel: Int,
    onSubtitleOffsetLevelChanged: (Int) -> Unit,
    onSelectText: (TrackOption) -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
) {
    // 布尔语义统一交给开关：开 = 选第一条字幕轨，关 = 选中「关闭字幕」。
    val offOption = textTracks.firstOrNull { it.id == TEXT_OFF_ID }
    val tracks = textTracks.filter { it.id != TEXT_OFF_ID }
    if (tracks.isEmpty()) {
        HintRow(stringResource(R.string.player_drawer_no_subtitle))
        return
    }
    val hasSupportedTrack = tracks.any { it.supported }
    if (!hasSupportedTrack) {
        HintRow(stringResource(R.string.player_drawer_subtitle_unsupported))
    }
    NovumSwitchRow(
        text = stringResource(R.string.player_drawer_subtitle_switch),
        checked = tracks.any { it.selected },
        onCheckedChange = { enabled ->
            (if (enabled) tracks.firstOrNull { it.supported } else offOption)?.let(onSelectText)
        },
        consumeAtBoundary = true,
        enabled = hasSupportedTrack,
    )
    SubtitleSettings(
        libassActive, tracks, subtitleDelayMs, onSubtitleDelayChanged, subtitleSize, onSubtitleSizeChanged,
        subtitleWeight, onSubtitleWeightChanged, subtitleOffsetLevel, onSubtitleOffsetLevelChanged, onAdjustFocus,
    )
    tracks.forEach { option ->
        DrawerRow(
            label = option.label,
            value = null,
            selected = option.selected,
            onClick = { onSelectText(option) },
            enabled = option.supported && (tracks.size > 1 || !option.selected),
        )
    }
}

/** 上拉列表与完整抽屉共用渲染能力判断和调节步长。 */
@Composable
internal fun SubtitleSettings(
    libassActive: Boolean,
    tracks: List<TrackOption>,
    subtitleDelayMs: Long,
    onSubtitleDelayChanged: (Long) -> Unit,
    subtitleSize: Int,
    onSubtitleSizeChanged: (Int) -> Unit,
    subtitleWeight: Int,
    onSubtitleWeightChanged: (Int) -> Unit,
    subtitleOffsetLevel: Int,
    onSubtitleOffsetLevelChanged: (Int) -> Unit,
    onAdjustFocus: (Boolean) -> Unit = {},
    initialFocus: FocusRequester? = null,
) {
    val bitmapSubtitle = tracks.any { option ->
        option.selected && when (option.sampleMimeType) {
            androidx.media3.common.MimeTypes.APPLICATION_PGS,
            androidx.media3.common.MimeTypes.APPLICATION_DVBSUBS,
            androidx.media3.common.MimeTypes.APPLICATION_VOBSUB -> true
            else -> false
        }
    }
    if (bitmapSubtitle) HintRow(stringResource(R.string.player_subtitle_bitmap_hint))
    if (libassActive) HintRow(stringResource(R.string.player_subtitle_libass_hint))
    // 延迟/字号/高度：左右键无级调节（OK 保留原循环作为兼容）
    DrawerRow(
        label = stringResource(R.string.player_drawer_subtitle_delay),
        focusRequester = initialFocus,
        value = formatDelay(subtitleDelayMs),
        selected = subtitleDelayMs != 0L,
        // 两条渲染路径统一提供 0..2000ms：普通 cue 使用队列，ASS 使用媒体时钟，
        // 不把 ASS 再交给墙钟队列，避免重复延迟和动画漂移。
        onClick = { onSubtitleDelayChanged(if (subtitleDelayMs >= 2_000L) 0L else subtitleDelayMs + 100L) },
        onStep = { dir -> onSubtitleDelayChanged((subtitleDelayMs + dir * 100L).coerceIn(0L, 2_000L)) },
        onAdjustFocus = onAdjustFocus,
        adjustmentFraction = subtitleDelayMs / 2_000f,
    )
    if (!bitmapSubtitle) {
        DrawerRow(
            label = stringResource(R.string.settings_subtitle_size),
            value = stringResource(
                when (subtitleSize) {
                    0 -> R.string.subtitle_size_smaller
                    1 -> R.string.subtitle_size_small
                    3 -> R.string.subtitle_size_large
                    4 -> R.string.subtitle_size_xlarge
                    else -> R.string.subtitle_size_medium
                },
            ),
            selected = subtitleSize != 2,
            onClick = { onSubtitleSizeChanged(if (subtitleSize >= 4) 0 else subtitleSize + 1) },
            onStep = { dir -> onSubtitleSizeChanged((subtitleSize + dir).coerceIn(0, 4)) },
            onAdjustFocus = onAdjustFocus,
            segmentCount = 5,
            segmentLevel = subtitleSize,
        )
    }
    if (!bitmapSubtitle && !libassActive) {
        DrawerRow(
            label = stringResource(R.string.settings_subtitle_weight),
            value = stringResource(
                when (subtitleWeight) {
                    0 -> R.string.subtitle_weight_thin
                    2 -> R.string.subtitle_weight_bold
                    else -> R.string.subtitle_weight_normal
                },
            ),
            selected = false,
            onClick = { onSubtitleWeightChanged((subtitleWeight + 1) % 3) },
            segmentCount = 3,
            segmentLevel = subtitleWeight,
        )
    }
    if (!bitmapSubtitle) {
        // 保留存储值，按实际高度排列控制条：低 → 默认 → 高。
        val heightLevels = listOf(4, 3, 0, 1, 2)
        val heightIndex = heightLevels.indexOf(subtitleOffsetLevel).coerceAtLeast(0)
        DrawerRow(
            label = stringResource(R.string.player_drawer_subtitle_height),
            value = stringResource(
                when (subtitleOffsetLevel) {
                    1 -> R.string.subtitle_height_up1
                    2 -> R.string.subtitle_height_up2
                    3 -> R.string.subtitle_height_down1
                    4 -> R.string.subtitle_height_down2
                    else -> R.string.subtitle_height_default
                },
            ),
            selected = subtitleOffsetLevel != 0,
            onClick = { onSubtitleOffsetLevelChanged(heightLevels[(heightIndex + 1) % heightLevels.size]) },
            onStep = { dir -> onSubtitleOffsetLevelChanged(heightLevels[(heightIndex + dir).coerceIn(0, 4)]) },
            onAdjustFocus = onAdjustFocus,
            segmentCount = 5,
            segmentLevel = heightIndex,
            adjustmentCenterFraction = 0.5f,
        )
    }
}

// 前两项是弹幕和手动搜索开关，第三项是返回行，之后才是服务端返回的列表。
private const val SEARCH_TOGGLE_INDEX = 1
private const val SEARCH_BACK_INDEX = 2
private const val SEARCH_ROWS_INDEX = 3
private const val DANMU_PAGE_STEP = 10

internal class DanmuSearchUiState(initial: Int, draft: MutableState<String?>) {
    var keyword by draft
    var target by mutableIntStateOf(initial)
        private set
    var requester by mutableStateOf(FocusRequester())
        private set

    fun jumpTo(index: Int) {
        target = SEARCH_ROWS_INDEX + index
        // 上下键可能已离开上次的跳转目标，即使跳回相同位置也要重新请求焦点。
        requester = FocusRequester()
    }
}

/** 先将目标行放入 LazyColumn 的可见区，再交给遥控器。配置和播放进度变化不重置浏览。 */
@Composable
internal fun rememberDanmuSearchUiState(search: DanmuSearch?, list: LazyListState): DanmuSearchUiState? {
    if (search == null) return null
    // 结果页和分集页会移除输入框，返回表单时仍保留刚才编辑的关键词。
    val draft = remember(list) { mutableStateOf<String?>(null) }
    val focus = remember(search, list) {
        val index = when (search) {
            is DanmuSearch.Results -> search.initialIndex.takeIf { it in search.animes.indices }
            is DanmuSearch.Episodes -> search.initialIndex.takeIf { it in search.episodes.indices }
            else -> null
        }
        DanmuSearchUiState(when {
            index != null -> SEARCH_ROWS_INDEX + index
            search == DanmuSearch.Idle || search == DanmuSearch.Searching -> SEARCH_TOGGLE_INDEX
            else -> SEARCH_BACK_INDEX
        }, draft)
    }
    LaunchedEffect(focus.requester) {
        list.scrollToItem(if (focus.target < SEARCH_ROWS_INDEX) 0 else focus.target)
    }
    NovumInitialFocus(focus.requester)
    return focus
}

internal fun LazyListScope.danmakuItems(
    danmu: DanmuSession,
    actions: DanmuActions?,
    prefill: String,
    manualSearch: Boolean,
    onManualSearchChanged: (Boolean) -> Unit,
    searchFocus: DanmuSearchUiState?,
    onAdjustFocus: (Boolean) -> Unit = {},
    initialFocus: FocusRequester? = null,
) {
    item("danmu-toggle") {
        NovumSwitchRow(
            text = stringResource(R.string.danmu_enabled),
            checked = danmu.config.enabled,
            onCheckedChange = { actions?.setEnabled(it) },
            consumeAtBoundary = true,
            focusRequester = initialFocus,
        )
    }
    if (!danmu.config.enabled) return
    item("danmu-search-toggle") {
        NovumSwitchRow(
            text = stringResource(R.string.danmu_search_section),
            checked = manualSearch,
            onCheckedChange = { enabled ->
                if (!enabled) actions?.dismissSearch()
                onManualSearchChanged(enabled)
            },
            focusRequester = searchFocus?.requester?.takeIf { searchFocus.target == SEARCH_TOGGLE_INDEX },
            consumeAtBoundary = true,
        )
    }
    if (manualSearch && searchFocus != null) danmuSearchItems(danmu, actions, prefill, searchFocus)
    item("danmu-controls") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DanmakuSettings(danmu, actions, onAdjustFocus)
        }
    }
}

/** 区域、透明度、字号、密度、速度和偏移集中排列，末尾展示匹配状态。 */
@Composable
private fun DanmakuSettings(
    danmu: DanmuSession,
    actions: DanmuActions?,
    onAdjustFocus: (Boolean) -> Unit,
) {
    val config = danmu.config

    // 三档区域用 OK 循环；仅顶部占上四分之一屏。
    DrawerRow(
        label = stringResource(R.string.danmu_area),
        value = stringResource(
            when (config.area) {
                DanmuArea.Top -> R.string.danmu_area_top
                DanmuArea.Half -> R.string.danmu_area_half
                DanmuArea.Full -> R.string.danmu_area_full
            },
        ),
        selected = false,
        onClick = { actions?.updateConfig { it.copy(area = DanmuArea.entries[(it.area.ordinal + 1) % 3]) } },
        segmentCount = 3,
        segmentLevel = config.area.ordinal,
    )
    // 透明度：10%–100%，步进 10%
    DrawerRow(
        label = stringResource(R.string.danmu_opacity),
        value = "${(config.opacity * 100).roundToInt()}%",
        selected = config.opacity != DanmuConfig().opacity,
        // 十分位整数推进：浮点 +0.1 会漂成 0.7999999，显示与写回都要先取整
        onClick = {
            actions?.updateConfig {
                it.copy(opacity = percentValue(cyclePercentLevel(it.opacity)))
            }
        },
        onStep = { dir ->
            actions?.updateConfig {
                it.copy(opacity = percentValue(stepPercentLevel(it.opacity, dir)))
            }
        },
        onAdjustFocus = onAdjustFocus,
        segmentCount = 10,
        segmentLevel = (config.opacity * 10).roundToInt() - 1,
    )
    // 字号：较小 / 小 / 中 / 较大 / 大（复用字幕字号文案）
    DrawerRow(
        label = stringResource(R.string.danmu_size),
        value = stringResource(
            when (config.size) {
                DanmuSize.Smaller -> R.string.subtitle_size_smaller
                DanmuSize.Small -> R.string.subtitle_size_small
                DanmuSize.Large -> R.string.subtitle_size_large
                DanmuSize.Larger -> R.string.subtitle_size_xlarge
                else -> R.string.subtitle_size_medium
            },
        ),
        selected = config.size != DanmuConfig().size,
        onClick = { actions?.updateConfig { it.copy(size = it.size.next()) } },
        onStep = { dir -> actions?.updateConfig { it.copy(size = it.size.stepped(dir)) } },
        onAdjustFocus = onAdjustFocus,
        segmentCount = 5,
        segmentLevel = config.size.ordinal,
    )
    // 密度：10%–100%，步进 10%
    DrawerRow(
        label = stringResource(R.string.danmu_density),
        value = "${(config.density * 100).roundToInt()}%",
        selected = config.density != DanmuConfig().density,
        onClick = {
            actions?.updateConfig {
                it.copy(density = percentValue(cyclePercentLevel(it.density)))
            }
        },
        onStep = { dir ->
            actions?.updateConfig {
                it.copy(density = percentValue(stepPercentLevel(it.density, dir)))
            }
        },
        onAdjustFocus = onAdjustFocus,
        segmentCount = 10,
        segmentLevel = (config.density * 10).roundToInt() - 1,
    )
    // 滚动速度：慢 / 标准 / 快
    DrawerRow(
        label = stringResource(R.string.danmu_speed),
        value = stringResource(
            when (config.speed) {
                DanmuSpeed.Slow -> R.string.danmu_speed_slow
                DanmuSpeed.Fast -> R.string.danmu_speed_fast
                else -> R.string.danmu_speed_normal
            },
        ),
        selected = config.speed != DanmuConfig().speed,
        onClick = { actions?.updateConfig { it.copy(speed = it.speed.next()) } },
        onStep = { dir -> actions?.updateConfig { it.copy(speed = it.speed.stepped(dir)) } },
        onAdjustFocus = onAdjustFocus,
        segmentCount = 3,
        segmentLevel = config.speed.ordinal,
    )
    // 时间偏移：±0.1 秒步进，控制条中线表示零偏移。
    DrawerRow(
        label = stringResource(R.string.danmu_offset),
        value = formatDanmuOffset(danmu.offsetMs),
        selected = danmu.offsetMs != 0L,
        onClick = { actions?.adjustOffset(DANMU_OFFSET_STEP_MS) },
        onStep = { dir -> actions?.adjustOffset(dir * DANMU_OFFSET_STEP_MS) },
        onAdjustFocus = onAdjustFocus,
        adjustmentFraction = 0.5f + danmu.offsetMs.toFloat() / (2 * DANMU_OFFSET_LIMIT_MS),
        adjustmentCenterFraction = 0.5f,
    )
    if (danmu.offsetMs != 0L) {
        DrawerRow(
            label = stringResource(R.string.danmu_offset_reset),
            value = null,
            selected = false,
            onClick = { actions?.resetOffset() },
        )
    }

    // ---- 匹配状态 ----
    SectionLabel(stringResource(R.string.danmu_match_section))
    when (val load = danmu.load) {
        is DanmuLoad.Loaded -> {
            val suffix = if (load.manual) {
                stringResource(R.string.danmu_status_manual_suffix)
            } else {
                ""
            }
            HintRow(
                stringResource(R.string.danmu_status_count, load.count) +
                    (load.episodeTitle?.let { " · $it" } ?: "") + suffix,
            )
        }

        DanmuLoad.Matching -> HintRow(stringResource(R.string.danmu_status_matching))
        DanmuLoad.Loading -> HintRow(stringResource(R.string.danmu_status_loading))
        DanmuLoad.Unmatched -> HintRow(stringResource(R.string.danmu_status_unmatched))
        is DanmuLoad.Failed -> {
            HintRow(danmuErrorMessage(load.error))
            DrawerRow(
                label = stringResource(R.string.danmu_retry),
                value = null,
                selected = false,
                onClick = { actions?.retry() },
            )
        }

        DanmuLoad.Idle -> Unit
    }
    if (danmu.canResetMatch || (danmu.load as? DanmuLoad.Loaded)?.manual == true) {
        DrawerRow(
            label = stringResource(R.string.danmu_auto_match), value = null, selected = false,
            onClick = { actions?.useAutoMatch() },
        )
    }
}

private fun LazyListScope.danmuSearchItems(
    danmu: DanmuSession, actions: DanmuActions?, prefill: String, focus: DanmuSearchUiState,
) {
    if (danmu.search is DanmuSearch.Results || danmu.search is DanmuSearch.Episodes) {
        item("search-close") {
            DrawerRow(
                label = stringResource(if (danmu.search is DanmuSearch.Episodes) R.string.danmu_search_back else R.string.danmu_search_close),
                value = null, selected = false,
                focusRequester = focus.requester.takeIf { focus.target == SEARCH_BACK_INDEX },
                onClick = { actions?.closeSearch() },
            )
        }
    }
    when (val search = danmu.search) {
        DanmuSearch.Searching -> item("search-running") { HintRow(stringResource(R.string.danmu_search_running)) }

        is DanmuSearch.Results -> {
            if (search.animes.isEmpty()) {
                item("search-empty") { HintRow(stringResource(R.string.danmu_search_empty)) }
            }
            itemsIndexed(search.animes, key = { _, row -> "anime:${row.bangumiId}" }, contentType = { _, _ -> "anime" }) { index, anime ->
                DrawerRow(
                    label = anime.title ?: anime.bangumiId,
                    value = null,
                    selected = false,
                    focusRequester = focus.requester.takeIf { focus.target == SEARCH_ROWS_INDEX + index },
                    onClick = { actions?.openAnime(anime) },
                )
            }
        }

        is DanmuSearch.Episodes -> {
            if (search.episodes.isEmpty()) {
                item("search-empty") { HintRow(stringResource(R.string.danmu_episodes_empty)) }
            }
            itemsIndexed(search.episodes, key = { _, row -> "danmu:${row.episodeId}" },
                contentType = { _, _ -> "danmu-episode" }) { index, episode ->
                val canJump = search.episodes.size > DANMU_PAGE_STEP
                var focused by remember { mutableStateOf(false) }
                NovumOptionRow(
                    text = episode.displayTitle(),
                    textMaxLines = 2,
                    value = if (canJump && focused) stringResource(R.string.danmu_jump_hint, DANMU_PAGE_STEP) else null,
                    selected = (danmu.load as? DanmuLoad.Loaded)?.episodeId == episode.episodeId,
                    focusRequester = focus.requester.takeIf { focus.target == SEARCH_ROWS_INDEX + index },
                    onFocused = { focused = it },
                    onClick = { actions?.selectEpisode(episode) },
                    modifier = Modifier.onPreviewKeyEvent { event ->
                        if (!canJump) return@onPreviewKeyEvent false
                        val step = when (event.key) {
                            Key.DirectionLeft -> -DANMU_PAGE_STEP
                            Key.DirectionRight -> DANMU_PAGE_STEP
                            else -> return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown) {
                            val next = (index + step).coerceIn(search.episodes.indices)
                            if (next != index) focus.jumpTo(next)
                        }
                        true
                    },
                )
            }
        }

        is DanmuSearch.Failed -> item("search-error") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HintRow(danmuErrorMessage(search.error))
                // 搜索失败时只能退回（重试需要重新输入关键词），文案不能写「重试」
                DrawerRow(
                    label = stringResource(R.string.danmu_search_close),
                    focusRequester = focus.requester.takeIf { focus.target == SEARCH_BACK_INDEX },
                    value = null,
                    selected = false,
                    onClick = { actions?.closeSearch() },
                )
            }
        }

        DanmuSearch.Idle -> item("search-form") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // 部分电视一聚焦输入框就会弹出软键盘，让沿用剧名的用户先到搜索按钮。
                val title = prefill.trim()
                // 输入法可能在最后一次编辑重组之前提交，提交时直接读取最新值。
                fun submitKeyword() { actions?.searchAnime(focus.keyword ?: title) }
                val keyword = focus.keyword ?: title
                if (title.isNotEmpty()) {
                    NovumOptionRow(
                        text = stringResource(R.string.danmu_search_title, title),
                        textMaxLines = 2,
                        selected = false,
                        onClick = { actions?.searchAnime(title) },
                    )
                }
                NovumTextField(
                    value = keyword,
                    onValueChange = { focus.keyword = it },
                    label = stringResource(R.string.danmu_search_label),
                    imeAction = ImeAction.Search,
                    keyboardActions = KeyboardActions(onSearch = { submitKeyword() }),
                )
                if (title.isEmpty() || keyword.trim() != title) {
                    DrawerRow(
                        label = stringResource(R.string.danmu_search_action),
                        value = null,
                        selected = false,
                        enabled = keyword.isNotBlank(),
                        onClick = ::submitKeyword,
                    )
                }
            }
        }
    }
}

/** Only this repository supplies controlled local Server messages; do not alter global error copy. */
@Composable
private fun danmuErrorMessage(error: NovumError): String =
    (error as? NovumError.Server)?.message?.takeIf { it.isNotBlank() } ?: error.userMessage()

/** 百分比档位（10 档）：把可能带浮点误差的当前值归一到 1..10。 */
private fun percentLevel(value: Float): Int = (value * 10f).roundToInt().coerceIn(1, 10)

/** 档位值还原成 0.1–1.0 的配置值。 */
private fun percentValue(level: Int): Float = level / 10f

/** OK：到顶回绕到最低档。 */
private fun cyclePercentLevel(value: Float): Int =
    percentLevel(value).let { if (it >= 10) 1 else it + 1 }

/** 左右键：到顶/到底钳住（方向感明确，不绕回）。 */
private fun stepPercentLevel(value: Float, dir: Int): Int =
    (percentLevel(value) + dir).coerceIn(1, 10)

/** 档位循环推进（OK）：小 → 中 → 大 → 小。 */
private fun DanmuSize.next(): DanmuSize =
    DanmuSize.entries[(ordinal + 1) % DanmuSize.entries.size]

/** 档位按方向步进（方向键）：两端钳住，不绕回。 */
private fun DanmuSize.stepped(dir: Int): DanmuSize =
    DanmuSize.entries[(ordinal + dir).coerceIn(0, DanmuSize.entries.lastIndex)]

/** 档位循环推进（OK）：慢 → 标准 → 快 → 慢。 */
private fun DanmuSpeed.next(): DanmuSpeed =
    DanmuSpeed.entries[(ordinal + 1) % DanmuSpeed.entries.size]

/** 档位按方向步进（方向键）：两端钳住，不绕回。 */
private fun DanmuSpeed.stepped(dir: Int): DanmuSpeed =
    DanmuSpeed.entries[(ordinal + dir).coerceIn(0, DanmuSpeed.entries.lastIndex)]

/** 弹幕偏移步进（±0.1 秒）。 */
internal const val DANMU_OFFSET_STEP_MS = 100L

/** 偏移按秒保留一位小数，零偏移同样显示数值。 */
private fun formatDanmuOffset(ms: Long): String {
    if (ms == 0L) return "0.0s"
    val seconds = ms / 1000.0
    return String.format(java.util.Locale.ROOT, "%+.1fs", seconds)
}

/** 音轨 tab：直通开关 + 音频延迟微调 + 音轨列表。 */
@Composable
private fun AudioTab(
    audioTracks: List<TrackOption>,
    passthrough: Boolean,
    passthroughEnabled: Boolean,
    audioDelayMs: Long,
    onAudioDelayChanged: (Long) -> Unit,
    onSelectAudio: (TrackOption) -> Unit,
    onTogglePassthrough: () -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
) {
    if (audioTracks.isEmpty()) {
        HintRow(stringResource(R.string.player_drawer_no_audio_operations))
        return
    }
    AudioSettings(passthrough, audioDelayMs, onAudioDelayChanged, onTogglePassthrough, onAdjustFocus,
        passthroughEnabled = passthroughEnabled)
    // 单音轨没有切换对象：保留当前格式作只读信息。
    val single = audioTracks.size == 1
    audioTracks.forEach { option ->
        DrawerRow(
            label = option.label,
            value = option.codec,
            selected = option.selected,
            onClick = { onSelectAudio(option) },
            enabled = option.supported && !single,
        )
    }
}

@Composable
internal fun AudioSettings(
    passthrough: Boolean,
    audioDelayMs: Long,
    onAudioDelayChanged: (Long) -> Unit,
    onTogglePassthrough: () -> Unit,
    onAdjustFocus: (Boolean) -> Unit = {},
    initialFocus: FocusRequester? = null,
    passthroughEnabled: Boolean = true,
) {
    // 换线可能在音频页已打开时开始。只在开关原本持有焦点时移到下一行。
    var switchFocused by remember { mutableStateOf(false) }
    val fallbackFocus = remember { FocusRequester() }
    val delayFocus = if (!passthroughEnabled && initialFocus != null) initialFocus else fallbackFocus
    val moveToDelay = !passthroughEnabled && switchFocused
    LaunchedEffect(passthroughEnabled) {
        if (moveToDelay) delayFocus.requestFocus()
    }
    NovumSwitchRow(
        text = stringResource(R.string.player_drawer_passthrough),
        // 长按右键进入音频设置时，上一页的重复按键不能重新开启刚刚回退的直通。
        modifier = Modifier.onPreviewKeyEvent { event ->
            event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount > 0 &&
                (event.key == Key.DirectionRight || event.key == Key.DirectionLeft)
        },
        focusRequester = initialFocus.takeIf { passthroughEnabled },
        enabled = passthroughEnabled,
        onFocused = { switchFocused = it },
        checked = passthrough,
        onCheckedChange = { onTogglePassthrough() },
        consumeAtBoundary = true,
    )
    // 音频延迟（音画同步微调）：PCM 路径生效（直通 bitstream 不经处理器）
    // 左右键无级 ±100ms（OK 保留循环兼容）；是否生效见「画质」tab 的「音频输出」行
    DrawerRow(
        label = stringResource(R.string.player_drawer_audio_delay),
        focusRequester = delayFocus,
        value = formatDelay(audioDelayMs),
        selected = audioDelayMs != 0L,
        onClick = { onAudioDelayChanged(if (audioDelayMs >= 2_000L) -2_000L else audioDelayMs + 100L) },
        onStep = { dir -> onAudioDelayChanged((audioDelayMs + dir * 100L).coerceIn(-2_000L, 2_000L)) },
        onAdjustFocus = onAdjustFocus,
        adjustmentFraction = (audioDelayMs + 2_000L) / 4_000f,
        adjustmentCenterFraction = 0.5f,
    )
}

/** 复用抽屉的焦点/调节行；修改快照不触碰条目级轨道记忆。 */
@Composable
internal fun PlaybackSettingsTab(
    settings: AppSettings,
    showSeekSteps: Boolean,
    onChange: (AppSettings) -> Unit,
    onSeekForwardStepSecondsChanged: (Int) -> Unit,
    onSeekBackStepSecondsChanged: (Int) -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
    initialFocus: FocusRequester? = null,
) {
    NovumSwitchRow(
        text = stringResource(R.string.settings_auto_skip_markers),
        focusRequester = initialFocus,
        checked = settings.autoSkipMarkers,
        onCheckedChange = { onChange(settings.copy(autoSkipMarkers = it)) },
        consumeAtBoundary = true,
    )
    if (showSeekSteps) {
        SeekStepSettingRow(
            label = stringResource(R.string.settings_seek_back_step),
            seconds = settings.seekBackStepSeconds,
            onChanged = onSeekBackStepSecondsChanged,
            onAdjustFocus = onAdjustFocus,
        )
        SeekStepSettingRow(
            label = stringResource(R.string.settings_seek_forward_step),
            seconds = settings.seekForwardStepSeconds,
            onChanged = onSeekForwardStepSecondsChanged,
            onAdjustFocus = onAdjustFocus,
        )
    }
}

@Composable
private fun SeekStepSettingRow(
    label: String,
    seconds: Int,
    onChanged: (Int) -> Unit,
    onAdjustFocus: (Boolean) -> Unit,
) {
    val seekLevel = SEEK_STEP_STEPS.indexOfFirst { it >= seconds }
        .let { if (it >= 0) it else SEEK_STEP_STEPS.lastIndex }
    DrawerRow(
        label = label,
        value = stringResource(R.string.settings_seconds, seconds),
        selected = false,
        onClick = { onChanged(SEEK_STEP_STEPS.firstOrNull { it > seconds } ?: SEEK_STEP_STEPS.first()) },
        onStep = { direction ->
            val value = if (direction > 0) SEEK_STEP_STEPS.firstOrNull { it > seconds } ?: SEEK_STEP_STEPS.last()
                else SEEK_STEP_STEPS.lastOrNull { it < seconds } ?: SEEK_STEP_STEPS.first()
            onChanged(value)
        },
        segmentCount = SEEK_STEP_STEPS.size,
        segmentLevel = seekLevel,
        onAdjustFocus = onAdjustFocus,
    )
}

/**
 * 画质 tab：只读展示片源规格与实时播放状态。
 *
 * 画面尺寸优先使用解码器上报值，缺失时回落到服务端声明；显示模式和实时缓冲信息
 * 由播放器状态提供。
 *
 * @param liveStats 播放实时状态；null = 调用方未提供，实时行不渲染。
 */
@Composable
private fun QualityTab(
    plan: PlaybackPlan,
    subtitle: String,
    audioLabel: String,
    subtitleLabel: String,
    liveStats: PlayerLiveStats?,
) {
    // 页签就叫「信息」，页内不再重复小标题
    val spec = plan.videoSpec
    val channelsTemplate = stringResource(R.string.player_track_channels)
    // 画面尺寸优先使用解码器上报值，缺失时回落到服务端声明分辨率。
    val liveSize = liveStats
        ?.takeIf { it.videoWidth > 0 && it.videoHeight > 0 }
        ?.let { "${it.videoWidth}×${it.videoHeight}" }
    InfoLine(R.string.player_stats_video_size, liveSize ?: spec?.resolution)
    liveStats?.displayMode?.let { InfoLine(R.string.player_stats_reported_display_mode, it) }
    InfoLine(
        R.string.player_info_video,
        listOfNotNull(
            spec?.codec?.uppercase(),
            spec?.hdr ?: SPEC_SDR,
            spec?.frameRate?.let { "%.2f fps".format(it) },
        ).joinToString(" · ").ifBlank { null },
    )
    InfoLine(R.string.player_info_bitrate, spec?.bitrate?.let(::formatBitrate))
    InfoLine(R.string.player_info_container, spec?.container?.uppercase())
    InfoLine(R.string.player_info_method, subtitle.ifBlank { null })
    InfoLine(
        R.string.player_info_audio,
        drawerAudioSummary(audioLabel, spec?.audioChannels, channelsTemplate),
    )
    // 音频输出路径：PCM 解码 / bitstream 直通——「音画延迟是否生效」就看这一行
    // （延迟处理器只挂在 PCM 路径，bitstream 直通不经过，属预期行为）
    InfoLine(R.string.player_info_audio_output, liveStats?.audioOutput)
    InfoLine(R.string.player_info_subtitle, subtitleLabel.ifBlank { null })
    liveStats?.let { stats ->
        val measured = stats.runtime
        val unknown = stringResource(R.string.player_info_unknown)
        // -1 means no measurement yet. A measured zero is a valid idle sample.
        InfoLine(R.string.player_network_speed, stats.network.receivedBitsPerSecond
            .takeIf { it >= 0L }?.let(::formatSpeed))
        InfoLine(R.string.player_stats_engine, "Media3")
        InfoLine(R.string.player_stats_decoder, measured.decoderName ?: unknown)
        InfoLine(R.string.player_stats_runtime_codec, measured.videoCodec)
        InfoLine(R.string.player_stats_video_output, measured.videoOutput)
        InfoLine(R.string.player_stats_source_fps, measured.sourceFrameRate?.let {
            stringResource(R.string.player_stats_source_fps_fmt, it)
        })
        InfoLine(R.string.player_stats_decode_mode, when (measured.decoderMode) {
            com.novum.tv.core.player.VideoDecoderMode.Hardware -> listOfNotNull(stringResource(R.string.player_stats_hardware), measured.hardwareDecoder).joinToString(" · ")
            com.novum.tv.core.player.VideoDecoderMode.Software -> stringResource(R.string.player_stats_software)
            null -> unknown
        })
        InfoLine(
            R.string.player_stats_dropped,
            measured.droppedFrames?.let { stringResource(R.string.player_stats_dropped_fmt, it) } ?: unknown,
        )
        InfoLine(R.string.player_stats_decoder_dropped, measured.decoderDroppedFrames?.let { stringResource(R.string.player_stats_dropped_fmt, it) })
        InfoLine(R.string.player_stats_decoded_frames, measured.decodedFrames?.let { stringResource(R.string.player_stats_dropped_fmt, it) })
        InfoLine(R.string.player_stats_rendered_frames, measured.renderedFrames?.let { stringResource(R.string.player_stats_dropped_fmt, it) })
        InfoLine(R.string.player_stats_cache_wait, measured.pausedForCache?.let {
            stringResource(if (it) R.string.player_stats_cache_wait_yes else R.string.player_stats_cache_wait_no)
        })
        if (measured.pausedForCache == true) {
            InfoLine(R.string.player_stats_cache_fill, measured.cacheFillPercentage?.let {
                stringResource(R.string.player_stats_cache_fill_fmt, it)
            })
        }
        InfoLine(
            R.string.player_stats_buffer,
            measured.cacheAheadMs?.let { ahead ->
                measured.bufferedPercentage?.let { percent -> stringResource(R.string.player_stats_buffer_fmt, percent, ahead / 1_000) }
                    ?: stringResource(R.string.player_stats_cache_fmt, ahead / 1_000)
            } ?: unknown,
        )
        InfoLine(R.string.player_stats_runtime_platform, stringResource(
            R.string.player_stats_runtime_platform_fmt,
            android.os.Build.VERSION.SDK_INT,
            if (android.os.Process.is64Bit()) 64 else 32,
        ))
    }
}

/** 只读规格行：标签在上，完整规格在下，长轨道名与大字号不挤占彼此。 */
@Composable
private fun InfoLine(labelRes: Int, value: String?) {
    if (value.isNullOrBlank()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = stringResource(labelRes), style = NovumType.Caption, color = NovumPalette.PaperMuted)
        Text(
            text = value,
            style = NovumType.Caption,
            color = NovumPalette.Paper,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 没有 HDR 标记时按 SDR 展示。 */
private const val SPEC_SDR = "SDR"

/** 抽屉内的设置行复用 [NovumOptionRow]。获焦时显式滚入可视区：`clickable` 不会像 `focusable` 那样自动
 * bring-into-view，长列表（多字幕）下翻时焦点会落在看不见的行上
 * 因此使用 [BringIntoViewRequester]。
 */
@Composable
private fun DrawerRow(
    label: String,
    value: String?,
    selected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    /**
     * 左右键无级调节：非 null 时该行获焦会拦截左右键，按 [onStep] 步进
     * （`@OptIn(ExperimentalComposeUiApi)`），并上报焦点给父层放行左右键。
     * 传 `(-1/1)` 表示减/加一档。
     */
    onStep: ((Int) -> Unit)? = null,
    /** 调节行获焦状态回调（父层据此决定是否吞掉左右键）。 */
    onAdjustFocus: ((Boolean) -> Unit)? = null,
    /** 有限档位时传总档数：行尾画档位条（连续值不要传）。 */
    segmentCount: Int? = null,
    /** 档位条当前档（0 起）。 */
    segmentLevel: Int = 0,
    /** 连续数值的控制条位置；有限档位自动由档位数和当前档换算。 */
    adjustmentFraction: Float? = null,
    adjustmentCenterFraction: Float? = null,
    /** 是否可操作；false = 灰字、不聚焦（没有选择余地的行）。 */
    enabled: Boolean = true,
    played: Boolean = false,
) {
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val cycleOnly = segmentCount != null && segmentCount <= 3
    val usesBar = !cycleOnly && (adjustmentFraction != null || segmentCount != null)
    val step = onStep.takeIf { usesBar }
    val modifier = Modifier.bringIntoViewRequester(bringIntoView)
    if (onStep != null || segmentCount != null || adjustmentFraction != null) {
        PlayerDrawerAdjustmentRow(
            label = label,
            value = value.orEmpty(),
            onClick = onClick,
            onStep = step,
            fraction = if (!usesBar) null else adjustmentFraction ?: segmentCount?.takeIf { it > 3 }?.let {
                segmentLevel.toFloat() / (it - 1)
            },
            stepCount = segmentCount ?: 0,
            centerFraction = adjustmentCenterFraction,
            focusRequester = focusRequester,
            onFocused = { focused ->
                if (focused) scope.launch { bringIntoView.bringIntoView() }
                onAdjustFocus?.invoke(focused)
            },
            enabled = enabled,
            modifier = modifier,
        )
        return
    }
    NovumOptionRow(
        text = label,
        value = value,
        selected = selected && !cycleOnly,
        textMaxLines = Int.MAX_VALUE,
        played = played,
        onClick = onClick,
        focusRequester = focusRequester,
        onFocused = { focused ->
            if (focused) scope.launch { bringIntoView.bringIntoView() }
        },
        modifier = modifier,
        enabled = enabled,
    )
}

/** 抽屉内轻量分组标题复用 BodyStrong 字阶，保持层级清楚且不挤占调节空间。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = NovumType.BodyStrong,
        color = NovumPalette.Paper,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp, start = 4.dp),
    )
}

/** 空列表提示。 */
@Composable
private fun HintRow(text: String) {
    Text(
        text = text,
        style = NovumType.Caption,
        color = NovumPalette.PaperMuted,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** 延迟毫秒转为展示文案，零延迟同样显示数值。 */
private fun formatDelay(ms: Long): String = if (ms == 0L) {
    "0ms"
} else {
    val signed = if (ms > 0) "+$ms" else "$ms"
    "${signed}ms"
}

/** 播放面板限制在屏宽的 42%，大画布也不超过 420dp。 */
private val DRAWER_MAX_WIDTH = 420.dp

/** 右侧浮动安全区；面板高度为视口的 90%，上下留出画面。 */
private val DRAWER_EDGE_INSET = 24.dp

/** 只读页整页翻的比例：一屏 85%，留 15% 上下文。 */
private const val DRAWER_SCROLL_PAGE_RATIO = 0.85f

/** 翻页动画时长。 */
private const val DRAWER_SCROLL_ANIM_MS = 180

/** 滑入滑出时长。 */
private const val DRAWER_ANIM_MS = 220
