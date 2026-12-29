package com.novum.tv.ui.screen.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.text.Cue
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.player.seekStepMs
import com.novum.tv.core.player.audioLabel
import com.novum.tv.core.player.audioOutputLabel
import com.novum.tv.core.player.LibassSession
import com.novum.tv.feature.player.BuildConfig
import com.novum.tv.data.settings.SEEK_STEP_STEPS
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.displayLine
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumOptionListDialog
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumShapes

/**
 * 播放舞台：视频、字幕与控制层，以及遥控器按键状态机。
 *
 * 层级（从下到上，全部常驻）：
 * 1. `EngineVideoSurface` —— 视频画面
 * 2. 字幕层 —— 跟随控制条上移，避免被进度条压住
 * 3. `GradientScrim` —— 渐变遮罩，alpha 跟随控制条
 * 4. `PlayerControlOverlay` —— 顶栏 / 进度条 / 按钮行，alpha 显隐、不销毁
 * 5. 「下一集」浮钮 —— 临近结束自动浮出并落焦
 * 6. `NoticeBanner` / 信息面板 / 退出确认 —— 临时浮层。
 *
 * 按键仲裁顺序（关键，改之前先看 [resolvePlayerCommand]）：
 * 1. 退出确认打开 → 全部交给焦点系统
 * 2. 信息面板打开 → 自绘索引处理
 * 3. 控制条隐藏 → 父层接管（OK 播放暂停、左右 seek、上下呼出）
 * 4. 进度条聚焦 → 父层只截左右键做精细 seek，上下交给焦点系统
 * 5. 其余情况 → 全部交给 Compose 焦点系统。
 *
 * @param player 播放器实例。
 * @param plan 播放计划。
 * @param videoAspectRatio 视频显示宽高比（onVideoSizeChanged + SAR/DAR；null 回落满屏）。
 *   部分设备会忽略 Surface 的等比声明并拉伸解码帧，因此 Surface 按显示比例定型。
 * @param title 标题。
 * @param overview 影片/剧集简介（抽屉「简介」页；分集缺简介时兜底）。
 * @param subtitle 播放方式描述（控制条标题下不再常驻展示，仅抽屉·画质 tab 消费）。
 * @param subtitleSize 字幕字号档位。
 * @param subtitleOffsetLevel 字幕抬升档位（0=默认居中 1/2 往高 3/4 往低（五档双向））。
 * @param subtitlesEnabled 是否默认开启字幕。
 * @param nextEpisodeId 下一集 id（播放结束浮钮；null 不显示）。
 * @param onOpenEpisode 换集（下一集浮钮/抽屉选集/自动连播）：第二参数 = 本次播放版本
 *   null = 按画质策略/服务端默认；第三参数 `finished` = 本集是否已播完（自动连播、
 *   片尾浮钮、自然播完为 true；抽屉中途选集为 false），供收尾上报区分「看完」与
 *   「看一半换集」。
 * @param onExit 退出播放。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PlayerStage(
    player: Player,
    watchPartyAvailable: Boolean = false,
    watchPartyActive: Boolean = false,
    timelineLocked: Boolean = false,
    audioDelayMs: Long,
    onAudioDelayChanged: (Long) -> Unit,
    subtitleDelayMs: Long,
    onSubtitleDelayChanged: (Long) -> Unit,
    onRememberTrack: (TrackOption, isText: Boolean) -> Unit,
    plan: PlaybackPlan,
    videoAspectRatio: Float?,
    title: String,
    /** 左上角 ClearLogo（标题位换透明底标题图）；null 回落文本标题。 */
    logoUrl: String?,
    artworkUrl: String? = null,
    episodeTitle: String? = null,
    overview: String? = null,
    subtitle: String,
    subtitleSize: Int,
    /** 字幕字号切换回调（抽屉字幕 tab 的调节入口）。 */
    onSubtitleSizeChanged: (Int) -> Unit = {},
    /** 字幕粗细：0 细、1 标准、2 粗。 */
    subtitleWeight: Int = 1,
    preferredSubtitleLanguage: String = "",
    onSubtitleWeightChanged: (Int) -> Unit = {},
    /** 字幕抬升切换回调（抽屉字幕 tab）。 */
    onSubtitleOffsetLevelChanged: (Int) -> Unit = {},
    subtitleOffsetLevel: Int = 0,
    introEndMs: Long? = null,
    outroStartMs: Long? = null,
    seekForwardStepSeconds: Int = 10,
    seekBackStepSeconds: Int = 5,
    onSeekForwardStepSecondsChanged: (Int) -> Unit = {},
    onSeekBackStepSecondsChanged: (Int) -> Unit = {},
    onSetIntroEndMarker: (Long?) -> Unit = {},
    onSetOutroStartMarker: (Long?) -> Unit = {},
    subtitlesEnabled: Boolean,
    nextEpisodeId: String?,
    /**
     * 换集：第二参数 = 本次播放版本（MediaSource id），null = 按画质策略/服务端默认；
     * 第三参数 = 本集是否已播完（见 KDoc）。
     */
    onOpenEpisode: (itemId: String, mediaSourceId: String?, finished: Boolean) -> Unit,
    /** 当前季分集（抽屉「选集」页）；电影为空。 */
    episodes: List<Episode> = emptyList(),
    rememberedEpisodeVersions: Map<String, String> = emptyMap(),
    onRememberEpisodeVersion: (episodeId: String, sourceId: String) -> Unit = { _, _ -> },
    onLoadEpisodeVersionChoice: suspend (episodeId: String) -> EpisodeVersionChoice? = { null },
    /** 当前播放分集 id（抽屉选集页高亮）；电影为 null。 */
    currentEpisodeId: String? = null,
    /** 当前播放条目的版本（剧集按当前分集）；抽屉「版本」页使用。 */
    versions: List<MediaVersionOption> = emptyList(),
    versionTitlePrefix: String = "",
    selectedVersionId: String? = null,
    onSelectVersion: (String) -> Unit = {},
    versionSwitching: Boolean = false,
    lineRetryPositionMs: Long? = null,
    onLineRetrySeek: (Long) -> Boolean = { false },
    /** 优先视频质量策略（「每次询问」时抽屉换集先弹版本层）。 */
    versionStrategy: String = "",
    onExit: () -> Unit,
    onPlaybackCompleted: () -> Unit = onExit,
    /** Report natural media completion when autoplay advances without leaving the screen. */
    onPlaybackFinished: () -> Unit = {},
    audioPassthrough: Boolean,
    /** 设备是否具备压缩音频直通能力（信息面板判定音频输出路径用）。 */
    passthroughCapable: Boolean = false,
    onSetPassthrough: (Boolean) -> Unit,
    initialSpeed: Float = 1f,
    onSpeedChanged: (Float) -> Unit = {},
    /** 带宽估计（bps）：信息页中的网络诊断回退值。 */
    bandwidthEstimate: () -> Long = { 0L },
    networkSample: (() -> NetworkTransferSample)? = null,
    videoOutput: RenderedVideoFormat? = null,
    /** 系统报告的显示模式文本（null = 拿不到 Display）。 */
    displayModeText: () -> String? = { null },
    /** 自动连播固定开启：片尾 10 秒窗口开始后自动切集，用户交互可取消。 */
    autoPlayNext: Boolean = true,
    /** 弹幕会话（配置/加载状态/数据/偏移/搜索流程）。 */
    danmu: DanmuSession = DanmuSession(),
    /** 弹幕操作回调束（抽屉交互 → ViewModel）。 */
    danmuActions: DanmuActions? = null,
    /** 弹幕手动搜索的预填关键词（当前标题）。 */
    danmuSearchPrefill: String = "",
    onRetryPlayback: (Long, PlaybackPlan) -> Unit = { _, _ -> },
    onRetryFailedPlayback: (Long, PlaybackPlan) -> Unit = onRetryPlayback,
    playbackAttempt: Int = 0,
    playbackItemId: String = currentEpisodeId ?: plan.url,
    checkpoints: PlaybackCheckpoints? = null,
    onPlaybackFailed: (PlaybackCheckpoint) -> Unit = {},
    engine: com.novum.tv.core.player.IEmbyPlayerEngine? = null,
    playbackSettings: com.novum.tv.data.settings.AppSettings? = null,
    onPlaybackSettingsChanged: (com.novum.tv.data.settings.AppSettings) -> Unit = {},
    onTryLocalFallback: (PlaybackException, Long) -> Boolean = { _, _ -> false },
    passthroughRecovery: PassthroughRecovery? = null,
    markerSkipState: PlayerMarkerAutoSkip? = null,
) {
    var playWhenReady by remember(player) { mutableStateOf(player.playWhenReady) }
    var buffering by remember { mutableStateOf(false) }
    var playbackState by remember(player) { mutableIntStateOf(player.playbackState) }
    var subtitleCues by remember(player) { mutableStateOf<List<Cue>>(emptyList()) }
    val libassSession = remember(player) { (player as? ExoPlayer)?.let(LibassSession::forPlayer) }
    var assSelected by remember(player) { mutableStateOf(LibassSession.isAssSelected(player.currentTracks)) }
    // The scheduler callback captures this player's cue state. Recreate both together so a
    // new player cannot deliver into the detached player's remembered state or pending queue.
    val cueHandler = remember(player) { android.os.Handler(android.os.Looper.getMainLooper()) }
    val cueScheduler = remember(cueHandler) { CueDelayScheduler(cueHandler) { subtitleCues = it } }
    var audioLabel by remember { mutableStateOf("") }
    // 音频输出路径文案（信息面板实时展示）；取好在协程里捕获，避免 Composable 上下文外调用
    val audioPcmText = stringResource(R.string.player_audio_out_pcm)
    val audioBitstreamText = stringResource(R.string.player_audio_out_bitstream)
    val audioPcmFallbackText = stringResource(R.string.player_audio_out_pcm_fallback)
    var subtitleLabel by remember(player) { mutableStateOf("") }
    // 倍速：初始值来自设置记忆（跨片沿用），切档经回调持久化。
    // 仅把值写进 State 不够——播放器实例不会自己套用记忆档，必须显式 setPlaybackSpeed。
    val speed = rememberPlaybackSpeed(player)
    LaunchedEffect(player, initialSpeed) {
        player.setPlaybackSpeed(initialSpeed)
    }
    // 画面缩放模式：按片源重置——切集/换片回到默认「适应」
    var scaleMode by remember(currentEpisodeId) { mutableStateOf(VideoScaleMode.Fit) }
    // 刷新同一版本的线路或重建音频输出时保留正在浏览的菜单层级。
    var osdMenuState by remember(playbackItemId, plan.mediaSourceId, plan.accountNamespace) {
        mutableStateOf<PlayerOsdMenuState?>(null)
    }
    var manualDanmuSearch by remember(osdMenuState?.page) { mutableStateOf(false) }
    val activeSearch by rememberUpdatedState(danmuActions?.takeIf {
        manualDanmuSearch && danmu.config.enabled && danmu.search != DanmuSearch.Idle
    })
    var notice by remember { mutableStateOf<String?>(null) }
    val partyControlLocked = stringResource(R.string.party_control_locked)
    val timelineLockedLive by rememberUpdatedState(timelineLocked)
    val watchPartyActiveLive by rememberUpdatedState(watchPartyActive)

    // 控制层状态
    var controlsVisible by remember { mutableStateOf(true) }
    var peeked by remember { mutableStateOf(false) }
    var focusedItem by remember { mutableStateOf(ControlItem.PlayPause) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var confirmExit by remember { mutableStateOf(false) }
    // A retry can replace the player or signed URL while the same title is still seeking.
    val pendingSeek = remember(playbackItemId, plan.mediaSourceId, plan.accountNamespace) { mutableStateOf<Long?>(null) }
    var scrubTarget by pendingSeek
    // 播放设置抽屉。
    // 文案在组合期解析（供回调里使用，避免在非组合上下文读资源）
    val reloadingNotice = stringResource(R.string.player_drawer_reloading)
    val subtitleOffLabel = stringResource(R.string.player_drawer_subtitle_off)
    // 兜底提示与轨道展示名的文案也在组合期解析（回调/非组合函数里直接用局部值）
    val audioTrackFallback = stringResource(R.string.player_track_audio)
    val textTrackFallback = stringResource(R.string.player_track_subtitle)
    val seekUnavailableText = stringResource(R.string.error_playback_seek_unavailable)
    val channelsTemplate = stringResource(R.string.player_track_channels)
    var drawerVisible by remember { mutableStateOf(false) }
    // 选集菜单和下一集弹窗分别保留本次选择的快照。空版本表示正在按需补查。
    var versionPickEpisode by remember(playbackItemId, plan.mediaSourceId, plan.accountNamespace) {
        mutableStateOf<EpisodeVersionChoice?>(null)
    }
    val loadingEpisode = (osdMenuState?.episodeChoice ?: versionPickEpisode)?.takeIf { it.episode.versions.isEmpty() }
    val loadingFromControls = versionPickEpisode?.episode?.versions?.isEmpty() == true
    var versionLookupSequence by remember { mutableIntStateOf(0) }
    var versionPickFinished by remember { mutableStateOf(false) }
    // 结束事件可能在本次按键引起重组前到达，直接读取弹层状态。
    fun modalPlaybackBlocked() = confirmExit || osdMenuState != null || versionPickEpisode != null
    // 仅吞掉抽屉内容区未被开关和调节行处理的左右键，标签行仍可横向移焦。
    var drawerTabsFocused by remember { mutableStateOf(false) }
    // 抽屉调节行（延迟/字号/高度）是否获焦：获焦时根节点放行左右键给无级调节
    var drawerAdjusting by remember { mutableStateOf(false) }
    var audioTracks by remember(player) { mutableStateOf<List<TrackOption>>(emptyList()) }
    var textTracks by remember(player) { mutableStateOf<List<TrackOption>>(emptyList()) }
    var activePlan by remember(player, plan) { mutableStateOf(plan) }
    val libassActive = usesLibassSubtitles(libassSession != null, assSelected)
    val subtitlePlanLive by rememberUpdatedState(activePlan)

    var playbackFailed by remember(player, plan, playbackAttempt) { mutableStateOf(false) }
    var failedPositionMs by remember(player, plan, playbackAttempt) { mutableLongStateOf(plan.startPositionMs) }
    var failedPlan by remember(player, plan, playbackAttempt) { mutableStateOf(plan) }
    var recoveringFromMs by remember(player, plan, playbackAttempt) { mutableStateOf<Long?>(null) }
    var pendingFailure by remember(player) { mutableStateOf<PendingPlaybackFailure?>(null) }
    val liveAttempt by rememberUpdatedState(playbackAttempt)
    // A local output replacement or signed URL refresh must not grant another network retry.
    var networkRetryUsed by remember(playbackItemId, plan.mediaSourceId, plan.accountNamespace) {
        mutableStateOf(false)
    }
    var displayedErrorCode by remember(player) { mutableIntStateOf(0) }
    var displayedNetworkError by remember(player) { mutableStateOf<NovumError?>(null) }
    val livePlayer by rememberUpdatedState(player)

    // 播放时钟：只在这里写入，读取点下沉到进度条，避免整页每 500ms 重组
    val position = remember { mutableLongStateOf(plan.startPositionMs) }
    val duration = remember { mutableLongStateOf(0L) }
    val buffered = remember { mutableLongStateOf(0L) }
    val bandwidthEstimateLive by rememberUpdatedState(bandwidthEstimate)
    val networkSampleLive by rememberUpdatedState(networkSample)

    // 播放实时状态：listener 写画面尺寸，轮询读取内核运行状态与显示
    // 模式/带宽。OSD 的网速读数单独订阅，详细诊断仅在抽屉中刷新。
    val liveStats = remember(player) { PlayerLiveStats() }
    var videoBadge by remember(player) { mutableStateOf<VideoBadge?>(null) }
    var atmosTrack by remember(player) { mutableStateOf(false) }
    DisposableEffect(player, videoOutput) {
        val exoPlayer = player as? ExoPlayer
        if (videoOutput != null) exoPlayer?.setVideoFrameMetadataListener(videoOutput)
        onDispose {
            if (videoOutput != null) exoPlayer?.clearVideoFrameMetadataListener(videoOutput)
        }
    }

    // 临近结束「下一集」浮钮：最后 60 秒且确有下一集时浮出
    // 出现即落焦（OK 直接切集）；Back 收起后本集不再弹出（片尾仍会自动退出）。
    // 位置/时长是 500ms 高频 State，包 derivedStateOf——只在布尔翻转时才重组本层
    // 自动连播（固定开启 / 10 秒 / 季末回详情）状态先行声明。
    // nextEpisodeId 由 ViewModel 按同季分集推导，季末为 null → 不自动切集 → 播放
    // 结束走既有退出链路回详情页。归零换集走 onOpenEpisode（与浮钮/抽屉选集同
    // 链路，替换当前播放页）；任意键取消且键照常生效。
    var autoNextCancelled by remember { mutableStateOf(false) }
    var autoNextFired by remember { mutableStateOf(false) }

    /** 内部自动切集计时剩余秒数（0 = 未开始）。暂停时冻结，不在画面上展示。 */
    val autoNextSecondsLeft = remember { mutableIntStateOf(0) }
    // 采集闭包经 rememberUpdatedState 取最新参数（LaunchedEffect(plan.url) 不随参数重启）
    val autoNextEnabledLive by rememberUpdatedState(autoPlayNext)
    val nextEpisodeIdLive by rememberUpdatedState(nextEpisodeId)
    val introEndMsLive by rememberUpdatedState(introEndMs)
    val outroStartMsLive by rememberUpdatedState(outroStartMs)
    val autoSkipMarkersLive by rememberUpdatedState(playbackSettings?.autoSkipMarkers != false && !watchPartyActive)
    val markerAutoSkip = markerSkipState ?: remember { PlayerMarkerAutoSkip() }
    // A previous timeline can still report READY or ENDED while its replacement is loading.
    val lineRetryTarget by rememberUpdatedState(lineRetryPositionMs)
    val updateLineRetry by rememberUpdatedState(onLineRetrySeek)
    val recoveryPositionMs by rememberUpdatedState(lineRetryPositionMs ?: recoveringFromMs ?: pendingFailure?.positionMs)
    val seekBlocked by rememberUpdatedState(recoveryPositionMs != null || playbackFailed)
    val transitionPending by rememberUpdatedState(versionSwitching || seekBlocked)
    val openEpisodeLive by rememberUpdatedState(onOpenEpisode)
    val playbackCompletedLive by rememberUpdatedState(onPlaybackCompleted)
    val playbackFinishedLive by rememberUpdatedState(onPlaybackFinished)
    // 字幕延迟在抽屉里实时变化，listener 只随 player 注册，必须读最新值
    val subtitleDelayLive by rememberUpdatedState(subtitleDelayMs)
    var nextEpisodeDismissed by remember { mutableStateOf(false) }
    var nextEpisodeFocused by remember { mutableStateOf(false) }
    val nextEpisodeRequester = remember { FocusRequester() }
    val nearEpisodeEnd by remember {
        derivedStateOf {
            duration.longValue > 0 &&
                duration.longValue - position.longValue in 1..NEXT_EPISODE_WINDOW_MS
        }
    }
    val showNextEpisode = nextEpisodeId != null && !nextEpisodeDismissed && nearEpisodeEnd &&
        !transitionPending && !autoNextFired && scrubTarget == null
    val nextEpisodeFocusWindow by remember(showNextEpisode) {
        derivedStateOf {
            // The floating action is available for the full 60-second visibility
            // window. Keep its focus timing aligned with that window, while the
            // independent automatic-advance countdown remains at 10 seconds.
            showNextEpisode && duration.longValue - position.longValue in 1..NEXT_EPISODE_WINDOW_MS
        }
    }

    val rootRequester = remember { FocusRequester() }
    val progressRequester = remember { FocusRequester() }
    val requesters = remember {
        ControlItem.entries.associateWith { FocusRequester() }
    }
    val currentEpisodeIndex = remember(episodes, currentEpisodeId) { episodes.indexOfFirst { it.id == currentEpisodeId } }
    val previousEpisodeId = episodes.getOrNull(currentEpisodeIndex - 1)?.id
    // 轨道列表以 Media3 当前 Tracks 为权威，确保切换与实际解码选择一致。
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val audio = buildTrackOptions(
                    tracks, C.TRACK_TYPE_AUDIO, audioTrackFallback, textTrackFallback, channelsTemplate,
                )
                val text = buildTrackOptions(
                    tracks, C.TRACK_TYPE_TEXT, audioTrackFallback, textTrackFallback, channelsTemplate,
                )
                // 字幕列表首位是「关闭字幕」：没有任何字幕轨道被选中时它高亮
                val textOffSelected = text.none { it.selected }
                textTracks = listOf(
                    TrackOption(id = TEXT_OFF_ID, label = subtitleOffLabel, selected = textOffSelected),
                ) + text
                audioTracks = audio
                liveStats.videoFormat = tracks.selectedVideoFormat((player as? ExoPlayer)?.videoFormat)
                videoBadge = videoOutput?.badgeFor(liveStats.videoFormat)
                atmosTrack = tracks.hasSelectedAtmos((player as? ExoPlayer)?.audioFormat)
            }
        }
        player.addListener(listener)
        listener.onTracksChanged(player.currentTracks)
        onDispose { player.removeListener(listener) }
    }

    /** Preserve the selected tracks and position before replacing the output or retrying the stream. */
    fun handlePlaybackFailure(positionMs: Long, error: PlaybackException) {
        if (recoveringFromMs != null || lineRetryPositionMs != null || playbackFailed) return
        val networkError = playbackNetworkError(error)
        fun showFailure() {
            displayedNetworkError = networkError
            displayedErrorCode = error.errorCode
            failedPositionMs = positionMs
            failedPlan = player.activePlaybackPlan() ?: activePlan
            player.activePlaybackPlan()?.let { failed ->
                val checkpoint = PlaybackCheckpoint(failed, positionMs, player.mediaDurationMs())
                onPlaybackFailed(checkpoint)
            }
            // Save intent/tracks before clearing the item. A late READY event must
            // never restart the failed stream behind its error overlay.
            player.stopFailedPlayback()
            playbackFailed = true
            controlsVisible = false
            drawerVisible = false
            confirmExit = false
            osdMenuState = null
            versionPickEpisode = null
        }
        val current = player.activePlaybackPlan() ?: activePlan
        val recoveryAction = resolvePlaybackRecovery(
            networkError, networkRetryUsed,
        )
        if (networkError == null && onTryLocalFallback(error, positionMs)) {
            // The replacement output starts at this target. Only later key presses need a seek.
            checkpoints?.holdFailedPosition(player, positionMs)
            recoveringFromMs = positionMs
            scrubTarget = null
            return
        }
        when (recoveryAction) {
            PlaybackRecoveryAction.RetryPlayback -> {
                networkRetryUsed = true
                recoveringFromMs = positionMs
                // 待跳转位置已成为新线路的起播点，恢复后不再向播放器重复发送。
                scrubTarget = null
                onRetryPlayback(positionMs, current)
            }
            PlaybackRecoveryAction.ShowFailure -> showFailure()
        }
    }

    // 自动退出回调用 rememberUpdatedState 兜底：listener 闭包捕获首帧实例，
    // onExit 若随重组变化会调到旧实现
    DisposableEffect(player) {
        val listener = object : PlaybackUiListener(
            onPlaying = { playing ->
                cueScheduler.setRunning(playing)
            },
            onBuffering = { buffering = it },
            onPlayIntent = { playWhenReady = it },
        ) {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                (mediaItem?.localConfiguration?.tag as? PlaybackPlan)?.let {
                    activePlan = it
                }
                videoOutput?.reset()
                videoBadge = null
                atmosTrack = false
                liveStats.videoWidth = 0
                liveStats.videoHeight = 0
                liveStats.videoFormat = null
                cueScheduler.cancel()
                subtitleCues = emptyList()
                assSelected = false
                subtitleLabel = currentSubtitleLabel(player)
            }

            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                cueScheduler.cancel()
                subtitleCues = emptyList()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                cueScheduler.setPlaybackSpeed(playbackParameters.speed)
            }

            override fun onCues(cueGroup: CueGroup) {
                // Read the current track synchronously: a cue may arrive before Compose observes
                // the track-change state. ASS is clocked/rendered only by the native session.
                if (usesLibassSubtitles(libassSession != null,
                    LibassSession.isAssSelected(player.currentTracks))
                ) {
                    cueScheduler.cancel()
                    subtitleCues = emptyList()
                    return
                }
                // 同一延迟下逐条排队，保留短字幕及其清除事件。
                cueScheduler.submit(cueGroup.cues, subtitleDelayLive)
                // 字幕是外挂文件，出问题时（轨已选中但屏幕没字）没有别的观测点，
                // 这条日志是排查「字幕轨通、渲染不通」的唯一线索；Release 自动静默。
                if (BuildConfig.DEBUG && cueGroup.cues.isNotEmpty()) {
                    android.util.Log.d(CUE_LOG_TAG, "cues=${cueGroup.cues.size}, bitmap=${cueGroup.cues.count { it.bitmap != null }}")
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                cueScheduler.onTracksChanged(tracks)
                assSelected = LibassSession.isAssSelected(tracks)
                if (usesLibassSubtitles(libassSession != null, assSelected)) {
                    cueScheduler.cancel()
                    subtitleCues = emptyList()
                }
                audioLabel = player.audioLabel()
                subtitleLabel = currentSubtitleLabel(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                // Media3/OkHttp messages and stack traces can include private server URLs,
                // media identifiers and api_key query parameters. Log only the code and media clock.
                // A pending version choice may defer recovery until the old clock has reset.
                val eventPositionMs = checkpoints?.failedPositionFor(player) ?: player.mediaPositionMs()
                android.util.Log.e(
                    "NovumPlayer",
                    "player error ${error.errorCodeName}(${error.errorCode}) positionMs=$eventPositionMs",
                )
                // 回到主线程后再交给最新的页面处理，避免使用注册监听时的旧状态。
                val eventItem = player.currentMediaItem
                val eventAttempt = liveAttempt
                // Save before the clock resets, even if navigation runs before the posted handler.
                if (livePlayer === player) {
                    player.mediaDurationMs().takeIf { it > 0L }?.let { duration.longValue = it }
                    checkpoints?.holdFailedPosition(player, eventPositionMs)
                }
                cueHandler.post {
                    // A same-plan/same-URL refresh still creates a new MediaItem.
                    // Do not replay a queued error from the replaced attempt.
                    if (livePlayer === player && eventAttempt == liveAttempt && eventItem != null &&
                        eventItem === player.currentMediaItem) {
                        pendingFailure = PendingPlaybackFailure(eventItem, eventAttempt, eventPositionMs, error)
                    }
                }
            }

            // 实时状态的画面尺寸（画质 tab）：与 PlayerScreen 里算显示比例的
            // 监听并存——那边要 SAR/DAR，这边只要原始宽高
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                liveStats.videoWidth = videoSize.width.coerceAtLeast(0)
                liveStats.videoHeight = videoSize.height.coerceAtLeast(0)
            }
        }
        cueScheduler.setPlaybackSpeed(player.playbackParameters.speed)
        listener.synchronize(player)
        cueScheduler.onTracksChanged(player.currentTracks)
        assSelected = LibassSession.isAssSelected(player.currentTracks)
        player.addListener(listener)
        onDispose {
            cueScheduler.cancel()
            // 尺寸/错误等回调投递到主线程的写 State 任务随页面一起清掉，
            // 避免已退出播放页后仍有积压任务写 Compose State
            cueHandler.removeCallbacksAndMessages(null)
            player.removeListener(listener)
        }
    }

    // 播放器报错即尝试兜底
    LaunchedEffect(player, pendingFailure, versionSwitching) {
        val failure = pendingFailure ?: return@LaunchedEffect
        // Retrying the outgoing stream would cancel the user's version selection.
        // Recover it only if the switch failed and left the old attempt in place.
        if (versionSwitching) return@LaunchedEffect
        pendingFailure = null
        if (livePlayer === player && failure.attempt == playbackAttempt && failure.item === player.currentMediaItem) {
            handlePlaybackFailure(scrubTarget ?: failure.positionMs, failure.error)
        }
    }

    // Slow startup alone is not a playback failure. OkHttp/Media3 enforce actual
    // network timeouts; only their error callback may spend the recovery budget.

    // 位置与时长轮询：Compose 不订阅播放器内部时钟，用 500ms 采样换来稳定的重组频率
    LaunchedEffect(player, pendingSeek, passthroughRecovery, playbackAttempt) {
        // 同一次播放中，报错回调和异步恢复之间可能先采到空时间轴。仅在新尝试开始时清空片长。
        duration.longValue = 0L
        while (isActive) {
            position.longValue = player.mediaPositionMs()
            val total = player.mediaDurationMs()
            if (total > 0) {
                duration.longValue = total
                if ((scrubTarget ?: 0L) > total) scrubTarget = total
                // 换线时待跳转位置已交给新线路，片长晚到也要同步起播与退出位置。
                val retry = lineRetryTarget
                if (retry != null && (recoveringFromMs ?: retry) > total && updateLineRetry(total)) {
                    recoveringFromMs = total
                }
            }
            buffered.longValue = player.mediaBufferedPositionMs()
            if (passthroughRecovery != null) {
                when {
                    player.playbackState == Player.STATE_BUFFERING -> passthroughRecovery.sampleBuffer(player.totalBufferedDuration)
                    player.isPlaying -> passthroughRecovery.samplePlayingBuffer(player.totalBufferedDuration)
                }
            }
            val sample = networkSampleLive?.invoke()
            liveStats.network = sample ?: NetworkTransferSample(receivedBitsPerSecond = bandwidthEstimateLive())
            val tracks = player.currentTracks
            val exo = player as? ExoPlayer
            liveStats.videoFormat = tracks.selectedVideoFormat(exo?.videoFormat)
            videoBadge = videoOutput?.badgeFor(liveStats.videoFormat)
            atmosTrack = tracks.hasSelectedAtmos(exo?.audioFormat)
            // Diagnostics are only visible in the drawer. Keep network sampling continuous,
            // but avoid decoder snapshots and Display queries during ordinary playback.
            if (drawerVisible) {
                liveStats.runtime = engine?.runtimeStats() ?: com.novum.tv.core.player.EngineRuntimeStats.EMPTY
                liveStats.displayMode = displayModeText()
                liveStats.audioOutput = (player as? ExoPlayer)?.audioFormat?.let { format -> audioOutputLabel(
                    codec = format.sampleMimeType ?: format.codecs,
                    passthrough = audioPassthrough,
                    deviceSupports = passthroughRecovery?.encodedOutput ?: passthroughCapable,
                    pcmText = audioPcmText,
                    bitstreamText = audioBitstreamText,
                    pcmFallbackText = audioPcmFallbackText,
                ) }
            }
            if (player.playbackState == Player.STATE_READY && player.playWhenReady &&
                scrubTarget == null && !autoNextFired && !drawerVisible && !modalPlaybackBlocked() && !transitionPending
            ) {
                val action = markerAutoSkip.nextAction(
                    position.longValue, duration.longValue, introEndMsLive, outroStartMsLive,
                    autoSkipMarkersLive,
                )
                when (action) {
                    is MarkerSkipAction.Intro -> player.seekToMediaPosition(action.targetPositionMs)
                    is MarkerSkipAction.Outro -> if (!autoNextEnabledLive || nextEpisodeIdLive == null) {
                        // A non-seekable server stream must not request a new stream
                        // at its end. Finish through the normal progress-report path.
                        autoNextFired = true
                        playbackCompletedLive()
                    }
                    null -> Unit
                }
            }
            delay(POSITION_TICK_MS)
        }
    }

    // 自动连播触发：位置越过切换点即换集。snapshotFlow 订阅位置/时长
    // 状态驱动——暂停即冻结（不偷跑），快进跳出窗口即退场；回调经
    // rememberUpdatedState 读最新值，闭包不持旧参数
    LaunchedEffect(player, plan.url, pendingSeek) {
        snapshotFlow {
            AutoNextPlaybackSample(
                positionMs = position.longValue,
                durationMs = duration.longValue,
                canAdvance = scrubTarget == null && playWhenReady && !buffering && !watchPartyActiveLive &&
                    (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) &&
                    !drawerVisible && !modalPlaybackBlocked() && !transitionPending,
                ended = playbackState == Player.STATE_ENDED,
                enabled = autoNextEnabledLive,
                cancelled = autoNextFired || autoNextCancelled && playbackState != Player.STATE_ENDED,
                nextEpisodeId = nextEpisodeIdLive,
                introEndMs = introEndMsLive,
                outroStartMs = outroStartMsLive,
                autoSkipMarkers = autoSkipMarkersLive,
            )
        }.collect { sample ->
                if (!sample.canAdvance || sample.cancelled) {
                    autoNextSecondsLeft.intValue = 0
                    return@collect
                }
                val pos = sample.positionMs
                val nextId = sample.nextEpisodeId
                if (sample.ended) {
                    autoNextFired = true
                    autoNextSecondsLeft.intValue = 0
                    if (sample.enabled && !autoNextCancelled && nextId != null) {
                        playbackFinishedLive()
                        openEpisodeLive(nextId, null, false)
                    }
                    else playbackCompletedLive()
                    return@collect
                }
                if (!sample.enabled) {
                    autoNextSecondsLeft.intValue = 0
                    return@collect
                }
                val switchAt = computeAutoNextSwitchAt(
                    sample.durationMs, sample.outroStartMs, sample.autoSkipMarkers, sample.introEndMs,
                )
                if (nextId == null || switchAt == null) {
                    autoNextSecondsLeft.intValue = 0
                    return@collect
                }
                val windowStart = (switchAt - AUTO_NEXT_COUNTDOWN_MS).coerceAtLeast(0L)
                when {
                    // 归零换集：与「下一集」浮钮/抽屉选集同链路（替换当前播放页）
                    pos >= switchAt -> {
                        autoNextFired = true
                        autoNextSecondsLeft.intValue = 0
                        // 倒计时归零 = 按「看完」收尾
                        openEpisodeLive(nextId, null, true)
                    }

                    pos >= windowStart -> autoNextSecondsLeft.intValue =
                        (((switchAt - pos) + 999) / 1000).toInt().coerceIn(1, AUTO_NEXT_COUNTDOWN_S)

                    else -> autoNextSecondsLeft.intValue = 0
                }
            }
    }

    // 兜底提示自动消失
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        delay(NOTICE_DURATION_MS)
        notice = null
    }

    // 控制条透明度：显隐只改 alpha，节点不销毁
    val controlsAlpha = animateFloatAsState(
        targetValue = if (controlsVisible || peeked) 1f else 0f,
        animationSpec = tween(CONTROLS_FADE_MS),
        label = "playerControlsAlpha",
    )

    val windowInfo = LocalWindowInfo.current
    val inputModeManager = LocalInputModeManager.current
    var restoringFocus by remember { mutableStateOf(false) }
    // 缓冲或换线可能超过预览时限。实际跳转完成后再计时，仍允许按返回主动收起。
    val previewPending = scrubTarget != null || recoveryPositionMs != null
    LaunchedEffect(controlsVisible, peeked, interactionTick, focusedItem, osdMenuState, versionPickEpisode,
        restoringFocus, windowInfo.isWindowFocused, previewPending) {
        if (!controlsVisible && !peeked) return@LaunchedEffect
        if (previewPending) return@LaunchedEffect
        if (osdMenuState != null || versionPickEpisode != null) return@LaunchedEffect
        if (restoringFocus || !windowInfo.isWindowFocused) return@LaunchedEffect
        if (controlsVisible && focusedItem == ControlItem.Progress) return@LaunchedEffect
        delay(if (controlsVisible) CONTROLS_HIDE_MS else CONTROLS_PEEK_MS)
        controlsVisible = false
        peeked = false
    }

    // 统一管理弹层关闭后的焦点，避免根节点和片尾浮钮在同一帧争抢焦点。
    fun requestPlayerFocus(requester: FocusRequester) {
        runCatching { requester.requestFocus() }
    }

    val dialogVisible = playbackFailed || confirmExit || (versionPickEpisode != null && !loadingFromControls)
    LaunchedEffect(player, controlsVisible, focusedItem, dialogVisible, drawerVisible, osdMenuState,
        nextEpisodeFocusWindow, peeked, windowInfo.isWindowFocused) {
        if (drawerVisible || osdMenuState != null || dialogVisible) return@LaunchedEffect
        withFrameNanos { }
        val requester = when {
            controlsVisible && focusedItem == ControlItem.Progress -> progressRequester
            controlsVisible -> requesters.getValue(focusedItem)
            nextEpisodeFocusWindow && !peeked -> nextEpisodeRequester
            else -> rootRequester
        }
        restoringFocus = true
        try {
            // Popup removal and Android window focus restoration can span several frames.
            repeat(30) {
                withFrameNanos { }
                inputModeManager.requestInputMode(InputMode.Keyboard)
                if (windowInfo.isWindowFocused && runCatching { requester.requestFocus() }.getOrDefault(false)) {
                    interactionTick++
                    return@LaunchedEffect
                }
            }
            if (controlsVisible && windowInfo.isWindowFocused) {
                focusedItem = ControlItem.PlayPause
                requestPlayerFocus(requesters.getValue(ControlItem.PlayPause))
            }
        } finally {
            restoringFocus = false
        }
    }

    /**
     * 快进/快退共用待跳转位置，连续按键先累计目标再合并请求。
     * 本地跳转确认前仍可能读取到先前位置，不能以它计算下一次跳转。
     *
     * @param deltaMs 相对位移。
     */
    fun seekBy(deltaMs: Long) {
        if (timelineLockedLive) { notice = partyControlLocked; return }
        // A failed media item can report zero while its replacement is loading.
        // A burst can arrive before Compose receives the ViewModel's updated position.
        val start = recoveringFromMs ?: recoveryPositionMs ?: checkpoints?.failedPositionFor(player) ?: player.mediaPositionMs()
        // Read the player's live timeline before every key. The 500 ms progress sampler
        // can lag behind Media3 when a stream first exposes its duration, which used to
        // let a fast-forward burst overshoot the end and make the following rewind use
        // a stale unbounded target. Keep the displayed progress on the same duration.
        val liveDuration = player.mediaDurationMs()
        val seekDuration = liveDuration.takeIf { it > 0 } ?: duration.longValue
        if (liveDuration > 0) duration.longValue = liveDuration
        val target = playbackSeekTarget(start, scrubTarget, deltaMs, seekDuration)
        if ((recoveringFromMs != null || lineRetryPositionMs != null) && onLineRetrySeek(target)) {
            recoveringFromMs = target
            scrubTarget = null
        } else scrubTarget = target
        if (!controlsVisible) peeked = true
        interactionTick++
    }

    // Keep one consumer per playback attempt. A completed seek and the next key can share a
    // frame, so recomposition may never see the intermediate null target.
    LaunchedEffect(player, plan, playbackAttempt, pendingSeek, timelineLocked, seekBlocked) {
        // A renderer or URL change can reattach the same pending seek to a new media item.
        checkpoints?.trackSeek(plan, pendingSeek)
        if (seekBlocked) return@LaunchedEffect
        if (timelineLocked) {
            if (scrubTarget != null) {
                scrubTarget = null
                notice = partyControlLocked
            }
            return@LaunchedEffect
        }
        while (isActive) {
            if (scrubTarget == null) snapshotFlow { scrubTarget }.first { it != null }
            // A fixed window merges quick taps without starving a held key.
            delay(SCRUB_THROTTLE_MS)
            val target = scrubTarget ?: continue
            val reached = player.confirmLocalSeek(target) {
                scrubTarget == target && !timelineLockedLive && !seekBlocked
            }
            if (scrubTarget != target) continue
            if (reached == null || timelineLockedLive || seekBlocked) return@LaunchedEffect
            // Only the confirmed clock may feed marker skipping and automatic episode changes.
            position.longValue = player.mediaPositionMs()
            scrubTarget = null
            if (!reached) notice = seekUnavailableText
        }
    }

    /** 呼出控制条并把焦点放到播放键。 */
    fun showControls() {
        controlsVisible = true
        peeked = false
        focusedItem = ControlItem.PlayPause
        interactionTick++
    }

    /**
     * 打开播放设置抽屉：
     * 控制条**立即收起**——它留在屏上会照常走 5 秒自动隐藏，计时一到
     * 焦点跟随副作用就把焦点从抽屉拽到根节点（表现为「抽屉弹出后焦点被抢走」）。
     * 抽屉自己管理焦点（tab 芯片），控制条收起后 canFocus=false 不可能抢焦。
     */
    fun openDrawer() {
        osdMenuState = null
        drawerVisible = true
        controlsVisible = false
        peeked = false
    }

    fun openOsdMenu(anchor: ControlItem) {
        val page = when (anchor) {
            ControlItem.Subtitle -> PlayerOsdMenuPage.Subtitles
            ControlItem.Audio -> PlayerOsdMenuPage.Audio
            ControlItem.Danmaku -> PlayerOsdMenuPage.Danmaku
            ControlItem.Version -> PlayerOsdMenuPage.Versions
            ControlItem.More -> PlayerOsdMenuPage.More
            else -> return
        }
        focusedItem = anchor
        osdMenuState = PlayerOsdMenuState(anchor, page)
        controlsVisible = true
        peeked = false
        interactionTick++
    }

    fun closeMenu() {
        val state = osdMenuState ?: return
        activeSearch?.dismissSearch()
        focusedItem = state.anchor
        osdMenuState = null
        interactionTick++
    }

    fun backOsdMenu() {
        activeSearch?.let {
            it.closeSearch()
            return
        }
        val parent = osdMenuState?.parentForBack() ?: return closeMenu()
        osdMenuState = parent
        interactionTick++
    }

    fun Episode.shouldAskVersion() = id != currentEpisodeId && versions.size != 1 &&
        versionStrategy.equals(ASK_STRATEGY, ignoreCase = true)

    fun Episode.versionChoice(): EpisodeVersionChoice {
        // 同一帧内取消再点同一集也应重启查询，不能只按分集内容区分请求。
        if (versions.isEmpty()) versionLookupSequence++
        return EpisodeVersionChoice(this, rememberedEpisodeVersions[id])
    }

    fun EpisodeVersionChoice.versionPickIndex(): Int =
        episode.versions.indexOfFirst { it.sourceId == rememberedSourceId }.coerceAtLeast(0)

    fun openManualEpisode(id: String, sourceId: String?, finished: Boolean) {
        // 关掉选集浮层时旧页面仍在退出动画中，不能再让其片尾逻辑覆盖手动选择。
        if (autoNextFired) return
        if (!watchPartyActiveLive) autoNextFired = true
        if (sourceId != null) onRememberEpisodeVersion(id, sourceId)
        openEpisodeLive(id, sourceId, finished)
    }

    // 只在用户确认目标集后补查。退出菜单、返回或离开播放页会取消当前查询。
    if (loadingEpisode != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val fromMenu = osdMenuState != null
        fun isCurrentLookup() = (if (fromMenu) osdMenuState?.episodeChoice else versionPickEpisode) === loadingEpisode
        fun dismissLookup() {
            if (fromMenu) backOsdMenu() else versionPickEpisode = null
        }
        // 暂停与恢复可能发生在两帧之间，在暂停事件到达时就撤销换集意图。
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
            if (isCurrentLookup()) dismissLookup()
        }
        LaunchedEffect(versionLookupSequence, fromMenu, timelineLocked, lifecycle) {
            val id = loadingEpisode.episode.id
            val choice = if (timelineLockedLive || lifecycle.currentState != Lifecycle.State.RESUMED) null
                else onLoadEpisodeVersionChoice(id)
            if (!isActive || !isCurrentLookup()) return@LaunchedEffect
            when {
                choice == null || choice.episode.id != id || timelineLockedLive ||
                    lifecycle.currentState != Lifecycle.State.RESUMED -> {
                    dismissLookup()
                    if (timelineLockedLive) notice = partyControlLocked
                }
                choice.episode.versions.size < 2 -> {
                    if (fromMenu) closeMenu() else versionPickEpisode = null
                    openManualEpisode(id, null, finished = !fromMenu && versionPickFinished)
                }
                fromMenu -> osdMenuState = osdMenuState?.copy(episodeChoice = choice)
                else -> versionPickEpisode = choice
            }
        }
    }

    fun chooseEpisode(id: String, finished: Boolean = false) {
        if (id == currentEpisodeId || versionPickEpisode != null) return
        if (timelineLockedLive) {
            notice = partyControlLocked
            return
        }
        val target = episodes.firstOrNull { it.id == id }
        if (target != null && target.shouldAskVersion()) {
            versionPickFinished = finished
            versionPickEpisode = target.versionChoice()
        } else {
            openManualEpisode(id, null, finished)
        }
    }

    val osdMenuContent = osdMenuState?.let { state ->
        fun menu(title: String, rows: List<PlayerOsdMenuOption>) =
            PlayerOsdMenuContent(
                state.page, title, rows, state.restoreIndex,
                restoreKey = state.restoreKey, focusEpoch = state.focusEpoch,
            )

        fun MutableList<PlayerOsdMenuOption>.child(label: String, page: PlayerOsdMenuPage, value: String? = null) {
            val index = size
            add(PlayerOsdMenuOption(label, value, opensPage = true, key = page.name) {
                osdMenuState = state.push(page, index, page.name)
            })
        }

        @Composable
        fun scaleLabel(mode: VideoScaleMode) = stringResource(when (mode) {
            VideoScaleMode.Fit -> R.string.player_scale_fit
            VideoScaleMode.Stretch -> R.string.player_scale_stretch
            VideoScaleMode.Crop -> R.string.player_scale_crop
        })

        when (state.page) {
            PlayerOsdMenuPage.More -> {
                val rows = mutableListOf<PlayerOsdMenuOption>()
                rows.child(stringResource(R.string.player_osd_speed), PlayerOsdMenuPage.Speed, speedLabel(speed))
                rows.child(stringResource(R.string.player_control_scale), PlayerOsdMenuPage.Scale, scaleLabel(scaleMode))
                rows.child(stringResource(R.string.settings_seek_back_step), PlayerOsdMenuPage.SeekBack,
                    stringResource(R.string.settings_seconds, seekBackStepSeconds))
                rows.child(stringResource(R.string.settings_seek_forward_step), PlayerOsdMenuPage.SeekForward,
                    stringResource(R.string.settings_seconds, seekForwardStepSeconds))
                if (episodes.isNotEmpty()) rows.child(stringResource(R.string.detail_episodes), PlayerOsdMenuPage.Episodes)
                rows.child(stringResource(R.string.player_osd_advanced_settings), PlayerOsdMenuPage.Advanced)
                menu(stringResource(R.string.player_control_more), rows)
            }
            PlayerOsdMenuPage.Advanced -> {
                val rows = mutableListOf<PlayerOsdMenuOption>()
                if (playbackSettings != null) rows.child(stringResource(R.string.player_drawer_playback), PlayerOsdMenuPage.Playback)
                rows.child(stringResource(R.string.player_drawer_overview), PlayerOsdMenuPage.Overview)
                if (watchPartyAvailable) rows.child(stringResource(R.string.party_title), PlayerOsdMenuPage.WatchParty)
                menu(stringResource(R.string.player_osd_advanced_settings), rows)
            }
            PlayerOsdMenuPage.Playback -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.player_drawer_title), focusEpoch = state.focusEpoch,
            ) { focus ->
                PlayerOsdSettingsList {
                    playbackSettings?.let {
                        PlaybackSettingsTab(
                            settings = it, showSeekSteps = false, onChange = onPlaybackSettingsChanged,
                            onSeekForwardStepSecondsChanged = onSeekForwardStepSecondsChanged,
                            onSeekBackStepSecondsChanged = onSeekBackStepSecondsChanged,
                            onAdjustFocus = {}, initialFocus = focus,
                        )
                    }
                    PlaybackMarkerRows(
                        introEndMs, outroStartMs,
                        onSetIntroEndMarker = { onSetIntroEndMarker(player.mediaPositionMs()) },
                        onSetOutroStartMarker = { onSetOutroStartMarker(player.mediaPositionMs()) },
                        onClearIntroEndMarker = { onSetIntroEndMarker(null) },
                        onClearOutroStartMarker = { onSetOutroStartMarker(null) },
                        onAdjustFocus = {},
                    )
                }
            }
            PlayerOsdMenuPage.Overview -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.player_drawer_overview), focusEpoch = state.focusEpoch,
            ) { focus ->
                PlayerOsdSettingsList(readingFocus = focus) {
                    OverviewTab(title, episodes.firstOrNull { it.id == currentEpisodeId }, overview)
                }
            }
            PlayerOsdMenuPage.WatchParty -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.party_title), focusEpoch = state.focusEpoch,
            ) { focus ->
                PlayerOsdSettingsList {
                    WatchPartyPanel(
                        createAssetId = activePlan.mediaSourceId,
                        introFocus = focus,
                        onOpenMedia = { item, asset, _ -> closeMenu(); onOpenEpisode(item, asset, false) },
                    )
                }
            }
            PlayerOsdMenuPage.Speed -> menu(stringResource(R.string.player_osd_speed), PLAYBACK_SPEEDS.map { candidate ->
                PlayerOsdMenuOption(speedLabel(candidate), selected = candidate == speed) {
                    closeMenu()
                    if (timelineLockedLive) notice = partyControlLocked else {
                        player.setPlaybackSpeed(candidate)
                        onSpeedChanged(candidate)
                    }
                }
            })
            PlayerOsdMenuPage.Scale -> menu(stringResource(R.string.player_control_scale), VideoScaleMode.entries.map { mode ->
                PlayerOsdMenuOption(scaleLabel(mode), selected = mode == scaleMode) {
                    scaleMode = mode
                    closeMenu()
                }
            })
            PlayerOsdMenuPage.SeekBack, PlayerOsdMenuPage.SeekForward -> {
                val back = state.page == PlayerOsdMenuPage.SeekBack
                val current = if (back) seekBackStepSeconds else seekForwardStepSeconds
                menu(stringResource(if (back) R.string.settings_seek_back_step else R.string.settings_seek_forward_step),
                    SEEK_STEP_STEPS.map { step ->
                        PlayerOsdMenuOption(stringResource(R.string.settings_seconds, step), selected = step == current) {
                            if (back) onSeekBackStepSecondsChanged(step) else onSeekForwardStepSecondsChanged(step)
                            closeMenu()
                        }
                    })
            }
            PlayerOsdMenuPage.Subtitles, PlayerOsdMenuPage.Audio -> {
                val text = state.page == PlayerOsdMenuPage.Subtitles
                val tracks = if (text) textTracks.takeIf { list -> list.any { it.id != TEXT_OFF_ID } }.orEmpty() else audioTracks
                val trackKeys = remember(tracks) { osdTrackKeys(tracks) }
                val rows = tracks.mapIndexed { index, option ->
                    PlayerOsdMenuOption(option.label, option.codec, option.selected, option.supported, key = trackKeys[index]) {
                        if (selectManualTrack(player, option, text) { onRememberTrack(option, text) }) closeMenu()
                    }
                }.toMutableList()
                if (tracks.isNotEmpty()) {
                    if (text) rows.child(stringResource(R.string.player_osd_subtitle_settings), PlayerOsdMenuPage.SubtitleSettings)
                    else rows.child(stringResource(R.string.player_osd_audio_settings), PlayerOsdMenuPage.AudioSettings)
                }
                menu(stringResource(if (text) R.string.player_drawer_subtitle else R.string.player_drawer_audio), rows)
            }
            PlayerOsdMenuPage.SubtitleSettings -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.player_osd_subtitle_settings),
                focusEpoch = state.focusEpoch,
            ) { focus ->
                PlayerOsdSettingsList {
                    SubtitleSettings(
                        libassActive, textTracks, subtitleDelayMs, onSubtitleDelayChanged, subtitleSize, onSubtitleSizeChanged,
                        subtitleWeight, onSubtitleWeightChanged, subtitleOffsetLevel, onSubtitleOffsetLevelChanged,
                        initialFocus = focus,
                    )
                }
            }
            PlayerOsdMenuPage.AudioSettings -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.player_osd_audio_settings),
                focusEpoch = state.focusEpoch,
            ) { focus ->
                PlayerOsdSettingsList {
                    AudioSettings(
                        audioPassthrough, audioDelayMs, onAudioDelayChanged,
                        passthroughEnabled = !transitionPending,
                        onTogglePassthrough = {
                            closeMenu()
                            onSetPassthrough(!audioPassthrough)
                            notice = reloadingNotice
                        },
                        initialFocus = focus,
                    )
                }
            }
            PlayerOsdMenuPage.Danmaku -> {
                val rows = mutableListOf<PlayerOsdMenuOption>()
                if (danmuActions != null) {
                    rows += PlayerOsdMenuOption(stringResource(R.string.player_osd_danmu_toggle), checked = danmu.config.enabled) {
                        danmuActions.setEnabled(!danmu.config.enabled)
                        closeMenu()
                    }
                    rows.child(stringResource(R.string.player_osd_danmu_settings), PlayerOsdMenuPage.DanmakuSettings)
                }
                menu(stringResource(R.string.player_drawer_danmaku), rows)
            }
            PlayerOsdMenuPage.DanmakuSettings -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.player_osd_danmu_settings),
                focusEpoch = state.focusEpoch,
            ) { focus ->
                val list = rememberLazyListState()
                val searchFocus = rememberDanmuSearchUiState(danmu.search.takeIf { manualDanmuSearch && danmu.config.enabled }, list)
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.onPreviewKeyEvent { event ->
                        // 分集行先处理返回，避免列表或外层菜单直接关闭整个弹幕设置页。
                        if (event.key != Key.Back || activeSearch == null) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) backOsdMenu()
                        true
                    },
                ) {
                    danmakuItems(danmu, danmuActions, danmuSearchPrefill, manualDanmuSearch,
                        onManualSearchChanged = { manualDanmuSearch = it }, searchFocus = searchFocus, initialFocus = focus)
                }
            }
            PlayerOsdMenuPage.Versions, PlayerOsdMenuPage.EpisodeVersions -> {
                val target = state.episodeChoice?.episode
                if (loadingEpisode != null) {
                    return@let PlayerOsdMenuContent(state.page, stringResource(R.string.player_episode_versions_loading)) { focus ->
                        NovumOptionRow(
                            text = stringResource(R.string.action_cancel), selected = false,
                            focusRequester = focus, onClick = ::backOsdMenu, modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                val choices = target?.versions ?: versions
                val enabled = if (target == null) !transitionPending else !versionSwitching
                val prefix = if (target == null) versionTitlePrefix.ifBlank { title } else title.ifBlank { target.title }
                val pickedIndex = state.episodeChoice?.versionPickIndex()
                menu(stringResource(R.string.player_drawer_versions), choices.mapIndexed { index, version ->
                    val selected = if (pickedIndex != null) index == pickedIndex
                        else version.sourceId == (activePlan.mediaSourceId ?: selectedVersionId)
                    PlayerOsdMenuOption(
                        version.displayLine(titlePrefix = prefix),
                        selected = selected, enabled = enabled,
                        key = version.sourceId,
                        onDetails = { osdMenuState = state.push(PlayerOsdMenuPage.VersionDetails, index, version.sourceId).copy(versionId = version.sourceId) },
                    ) {
                        closeMenu()
                        if (timelineLockedLive) notice = partyControlLocked
                        else if (target != null) openManualEpisode(target.id, version.sourceId, finished = false)
                        else if (!selected && !transitionPending) onSelectVersion(version.sourceId)
                    }
                })
            }
            PlayerOsdMenuPage.VersionDetails -> PlayerOsdMenuContent(
                state.page, stringResource(R.string.version_details_title),
                focusEpoch = state.focusEpoch,
            ) { focus ->
                val choices = state.episodeChoice?.episode?.versions ?: versions
                PlayerOsdSettingsList(readingFocus = focus) {
                    Text(
                        text = choices.firstOrNull { it.sourceId == state.versionId }?.detailsText()
                            ?: stringResource(R.string.player_drawer_no_versions),
                        style = NovumType.Body, color = NovumPalette.Paper,
                    )
                }
            }
            PlayerOsdMenuPage.Episodes -> menu(stringResource(R.string.detail_episodes), episodes.mapIndexed { index, episode ->
                val askVersion = episode.shouldAskVersion()
                PlayerOsdMenuOption(
                    drawerEpisodeLabel(episode.seasonIndex, episode.index, episode.title),
                    value = episode.runtimeMinutes?.let { stringResource(R.string.detail_minutes, it) },
                    selected = episode.id == currentEpisodeId,
                    opensPage = askVersion,
                    key = episode.id,
                ) {
                    if (askVersion && !timelineLockedLive) {
                        osdMenuState = state.push(PlayerOsdMenuPage.EpisodeVersions, index, episode.id)
                            .copy(episodeChoice = episode.versionChoice())
                    } else {
                        closeMenu()
                        chooseEpisode(episode.id)
                    }
                }
            })
        }
    }

    /** 激活控制条上的某个控件（按钮行扩展）。 */
    fun activate(item: ControlItem) {
        // 保留原按钮焦点，阻止鼠标和无障碍点击在查询期间打开另一组菜单。
        if (versionPickEpisode != null) return
        when (item) {
            ControlItem.PlayPause -> {
                if (timelineLockedLive) notice = partyControlLocked
                else if (player.playWhenReady) player.pause() else player.play()
            }

            ControlItem.SeekBack -> return seekBy(-seekStepMs(0, seekBackStepSeconds * 1_000L))
            ControlItem.SeekFwd -> return seekBy(seekStepMs(0, seekForwardStepSeconds * 1_000L))

            ControlItem.PreviousEpisode -> previousEpisodeId?.let { chooseEpisode(it) }
            ControlItem.NextEpisode -> nextEpisodeId?.let { chooseEpisode(it, finished = nearEpisodeEnd) }
            ControlItem.Subtitle, ControlItem.Audio, ControlItem.Danmaku, ControlItem.Version, ControlItem.More ->
                openOsdMenu(item)

            // 进度条本身没有「点击动作」，OK 键留给播放暂停会误触，直接忽略
            ControlItem.Progress -> Unit
        }
        interactionTick++
    }

    // 遥控器按键与系统返回共用一条分层逻辑。按键管线同时消费松键与长按重复，
    // 避免一次返回先收起控制条又被系统处理为退出。
    // 关闭弹层后由焦点副作用把焦点交还原来的入口。
    fun handleBackKey(): Boolean {
        if (versionPickEpisode?.episode?.versions?.isEmpty() == true) {
            versionPickEpisode = null
            return true
        }
        if (osdMenuState != null) {
            backOsdMenu()
            return true
        }
        if (playbackFailed) {
            onExit()
            return true
        }
        if (autoNextSecondsLeft.intValue > 0) autoNextCancelled = true
        when {
            drawerVisible -> {
                drawerVisible = false
                controlsVisible = true
                focusedItem = ControlItem.More
            }

            // 浮钮聚焦时 Back 继续进入退出确认，避免用户先隐藏控制条后
            // 因自动落焦到浮钮而需要额外按一次 Back。
            nextEpisodeFocused -> {
                nextEpisodeDismissed = true
                requestPlayerFocus(rootRequester)
                confirmExit = true
            }

            controlsVisible || peeked -> {
                controlsVisible = false
                peeked = false
            }

            else -> confirmExit = true
        }
        return true
    }
    // Gesture/system Back can bypass Compose's key pipeline. Independent Dialog
    // windows keep their own dismissal behavior and must close before this layer.
    BackHandler(enabled = !dialogVisible && !drawerVisible) { handleBackKey() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootRequester)
            .focusable()
            .onKeyEvent { event ->
                drawerVisible && !drawerTabsFocused && !drawerAdjusting &&
                    (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
            }
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Back && !dialogVisible) {
                    if (drawerVisible) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) handleBackKey()
                    return@onPreviewKeyEvent true
                }
                if (osdMenuState != null || versionPickEpisode != null) return@onPreviewKeyEvent true
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // The failure dialog owns all input; no playback/menu actions can
                // be triggered behind it even by an explicitly routed key event.
                if (playbackFailed) return@onPreviewKeyEvent true

                // 自动切集计时：任意键取消且键照常生效——放在管线
                // 最前，返回键也先取消再走确认退出（倒计时不会在确认框在场时悄悄触发）
                if (autoNextSecondsLeft.intValue > 0) autoNextCancelled = true

                // 确认框打开：按键全部交给它的焦点系统（左右切按钮、OK 激活）
                if (confirmExit) return@onPreviewKeyEvent false

                // 「下一集」浮钮持有焦点（临近结束自动落焦）：OK 交给按钮激活，
                // 根节点绝不能在这里消费成播放暂停；方向键交还根节点后按隐藏态
                // 语义继续（Up/Down 呼出控制条、左右 seek）
                if (nextEpisodeFocused) {
                    when (event.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter ->
                            return@onPreviewKeyEvent false

                        Key.DirectionUp, Key.DirectionDown -> {
                            requestPlayerFocus(rootRequester)
                            showControls()
                            return@onPreviewKeyEvent true
                        }

                        Key.DirectionLeft, Key.DirectionRight -> requestPlayerFocus(rootRequester)

                        else -> {}
                    }
                }

                if (drawerVisible) return@onPreviewKeyEvent false

                val command = resolvePlayerCommand(
                    key = event.key,
                    repeatCount = event.nativeKeyEvent.repeatCount,
                    controlsVisible = controlsVisible,
                    progressFocused = focusedItem == ControlItem.Progress,
                    confirmVisible = confirmExit,
                    overlayActionFocused = playbackFailed,
                    coarseBackStepMs = seekBackStepSeconds * 1_000L,
                    coarseForwardStepMs = seekForwardStepSeconds * 1_000L,
                    fineBackStepMs = seekBackStepSeconds * 1_000L,
                    fineForwardStepMs = seekForwardStepSeconds * 1_000L,
                )

                // 可见态下任何按键都重置自动隐藏计时（包括交给焦点系统处理的那些）
                if (command == null) {
                    if (controlsVisible) interactionTick++
                    return@onPreviewKeyEvent false
                }

                when (command) {
                    PlayerCommand.TogglePlay -> {
                        if (timelineLockedLive) notice = partyControlLocked
                        else if (player.playWhenReady) player.pause() else player.play()
                        peeked = true
                        interactionTick++
                    }

                    is PlayerCommand.SeekBy -> seekBy(command.deltaMs)
                    PlayerCommand.ShowControls -> showControls()
                    PlayerCommand.OpenSettings -> openDrawer()

                    is PlayerCommand.FineSeek -> seekBy(command.deltaMs)
                }
                true
            },
    ) {
        // 使用 SurfaceView 保留 Dolby Vision/HDR 元数据。
        //
        // 缩放模式：
        // 默认（自适应）：按显示比例等比呈现，短边填满、留黑边——忠实还原画幅
        // 拉伸（全屏拉伸）：Surface 按比例定型，两轴分别放大强行铺满整屏
        //   允许变形（解码器按 SCALE_TO_FIT 在 Surface 内先行等比留边，故必须
        //   用 graphicsLayer 缩放而非只改 View 尺寸）
        // 裁剪（全屏裁剪）：等比定型后均匀放大铺满，出界部分居中裁掉
        // 比例未知（null）：一律铺满（无比例可依据）。
        // 选定比例后只更新显示几何，保留解码会话。
        //
        // 源画幅与屏幕一致时，三种模式的几何结果相同；非 16:9 源才会显示差异。
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                // 视频画布底：纯黑是播放语义（非皮肤令牌），非 16:9 片源留边即黑边
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val boxAspect = maxWidth / maxHeight
            val videoAspect = videoAspectRatio
            val surfaceModifier = when {
                videoAspect == null -> Modifier.fillMaxSize()
                scaleMode == VideoScaleMode.Stretch -> Modifier
                    .aspectRatio(videoAspect)
                    .graphicsLayer {
                        // 画面比例与容器比例之差转成两轴分别放大：短边方向拉伸填满
                        scaleX = maxOf(1f, boxAspect / videoAspect)
                        scaleY = maxOf(1f, videoAspect / boxAspect)
                    }
                scaleMode == VideoScaleMode.Fit -> Modifier.aspectRatio(videoAspect)
                else -> {
                    // 裁剪：取「画面比例/容器比例」与倒数中较大者，保证短边铺满
                    val zoom = maxOf(videoAspect / boxAspect, boxAspect / videoAspect)
                    Modifier
                        .aspectRatio(videoAspect)
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                        }
                }
            }
            EngineVideoSurface(
                player = player,
                modifier = surfaceModifier,
            )
        }

        // 弹幕层：视频之上、字幕与控制层之下（默认上半屏，不与字幕抢位）
        DanmuOverlay(
            comments = danmu.comments,
            config = danmu.config,
            offsetMs = danmu.offsetMs,
            player = player,
            modifier = Modifier.fillMaxSize(),
        )

        if (libassActive && libassSession != null) {
            LibassSubtitleLayer(
                session = libassSession,
                sizeLevel = subtitleSize,
                offsetLevel = subtitleOffsetLevel,
                controlsShown = controlsVisible || peeked,
                subtitleDelayMs = subtitleDelayMs,
                videoAspectRatio = videoAspectRatio,
                scaleMode = scaleMode,
                weightLevel = subtitleWeight,
                primaryLanguage = preferredSubtitleLanguage,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SubtitleLayer(
                cues = subtitleCues,
                sizeLevel = subtitleSize,
                weightLevel = subtitleWeight,
                primaryLanguage = preferredSubtitleLanguage,
                offsetLevel = subtitleOffsetLevel,
                controlsShown = controlsVisible || peeked,
                videoAspectRatio = videoAspectRatio,
                scaleMode = scaleMode,
                modifier = Modifier.fillMaxSize(),
            )
        }

        BufferingIndicator(
            visible = buffering,
            modifier = Modifier.align(Alignment.Center),
        )

        // 渐变遮罩：单独一层，只跟随控制条 alpha
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = controlsAlpha.value }
                .background(ControlScrimBrush),
        )

        PlayerControlOverlay(
            title = title,
            logoUrl = logoUrl,
            episodeTitle = episodeTitle,
            isPlaying = playWhenReady,
            interactive = controlsVisible && !dialogVisible,
            allowHiddenTransport = !drawerVisible && !dialogVisible && !loadingFromControls && osdMenuState == null,
            focusedItem = focusedItem,
            seekForwardStepSeconds = seekForwardStepSeconds,
            seekBackStepSeconds = seekBackStepSeconds,
            alpha = controlsAlpha,
            position = position,
            duration = duration,
            buffered = buffered,
            // 恢复位置和快进预览直接驱动进度条，避免旧播放器的定时采样覆盖最新按键。
            scrubTarget = scrubTarget ?: recoveryPositionMs,
            requesters = requesters,
            progressRequester = progressRequester,
            onFocusedItemChange = { if (osdMenuState == null) focusedItem = it },
            onActivate = ::activate,
            playbackInfo = remember(activePlan.videoSpec, liveStats.videoFormat, liveStats.videoHeight) {
                playbackInfoFields(activePlan.videoSpec, liveStats.videoFormat, liveStats.videoHeight)
            },
            videoBadge = videoBadge,
            atmosTrack = atmosTrack,
            networkSpeedText = { if (controlsVisible || peeked) osdNetworkSpeed(liveStats.network.receivedBitsPerSecond) else null },
            canSkipPrevious = previousEpisodeId != null,
            canSkipNext = nextEpisodeId != null,
            menuAnchor = osdMenuState?.anchor,
            menuContent = osdMenuContent,
            onMenuBack = ::backOsdMenu,
            onMenuDismiss = ::closeMenu,
        )

        // 临近结束时显示「下一集」浮钮；控制条呼出时浮钮让位。
        val floatingNextVisible = showNextEpisode && !controlsVisible && !peeked && !drawerVisible && !dialogVisible
        AnimatedVisibility(
            visible = floatingNextVisible,
            enter = fadeIn(),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.BottomEnd).testTag("player-next-episode-fade"),
        ) {
            NovumButton(
                // AnimatedVisibility retains the action during fade-out. Reject stale OK events.
                enabled = floatingNextVisible,
                onClick = { if (floatingNextVisible) chooseEpisode(nextEpisodeId, finished = true) },
                modifier = Modifier
                    // 淡入图层需要容纳聚焦放大的浮钮，右下两侧已有定位留白。
                    .padding(
                        start = NovumDimens.FocusBleed,
                        top = NovumDimens.FocusBleed,
                        end = NovumDimens.SafeHorizontal,
                        bottom = NEXT_EPISODE_BOTTOM_PAD,
                    )
                    .focusRequester(nextEpisodeRequester)
                    .focusProperties { canFocus = floatingNextVisible }
                    .onFocusChanged { nextEpisodeFocused = it.isFocused },
            ) {
                Text(
                    text = stringResource(R.string.player_control_next),
                    style = NovumType.ButtonLg,
                )
                Icon(
                    imageVector = NovumIcons.SkipNext,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        NoticeBanner(
            notice = if (loadingFromControls) stringResource(R.string.player_episode_versions_loading) else notice,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // 只有遥控器菜单键打开完整抽屉，OSD 子页始终留在原图标上方。
        // 横向标签不使用全局滚动死区，纵向内容在抽屉内单独设置焦点边距。
        NovumNoScrollDeadZone {
            PlayerSettingsDrawer(
                watchPartyAvailable = watchPartyAvailable,
                onPartyOpenMedia = { item, asset -> onOpenEpisode(item, asset, false) },
                visible = drawerVisible,
                onClose = { handleBackKey() },
                playbackSettings = playbackSettings,
                onPlaybackSettingsChanged = onPlaybackSettingsChanged,
                onSeekForwardStepSecondsChanged = onSeekForwardStepSecondsChanged,
                onSeekBackStepSecondsChanged = onSeekBackStepSecondsChanged,
                initialTab = DrawerTab.Episodes,
                onTabsFocusChanged = { drawerTabsFocused = it },
                onAdjustFocusChanged = { drawerAdjusting = it },
                audioTracks = audioTracks,
                textTracks = textTracks,
                passthrough = audioPassthrough,
                plan = activePlan,
                title = title,
                subtitle = subtitle,
                overview = overview,
                audioLabel = audioLabel,
                subtitleLabel = subtitleLabel,
                liveStats = liveStats,
                audioDelayMs = audioDelayMs,
                onAudioDelayChanged = onAudioDelayChanged,
                subtitleDelayMs = subtitleDelayMs,
                libassActive = libassActive,
                onSubtitleDelayChanged = onSubtitleDelayChanged,
                subtitleSize = subtitleSize,
                onSubtitleSizeChanged = onSubtitleSizeChanged,
                subtitleWeight = subtitleWeight,
                onSubtitleWeightChanged = onSubtitleWeightChanged,
                subtitleOffsetLevel = subtitleOffsetLevel,
                onSubtitleOffsetLevelChanged = onSubtitleOffsetLevelChanged,
                introEndMs = introEndMs,
                outroStartMs = outroStartMs,
                onSetIntroEndMarker = { onSetIntroEndMarker(player.mediaPositionMs()) },
                onSetOutroStartMarker = { onSetOutroStartMarker(player.mediaPositionMs()) },
                onClearIntroEndMarker = { onSetIntroEndMarker(null) },
                onClearOutroStartMarker = { onSetOutroStartMarker(null) },
                danmu = danmu,
                danmuActions = danmuActions,
                danmuSearchPrefill = danmuSearchPrefill,
                onSelectAudio = { option ->
                    selectManualTrack(player, option, isText = false) { onRememberTrack(option, false) }
                },
                onSelectText = { option ->
                    selectManualTrack(player, option, isText = true) { onRememberTrack(option, true) }
                },
                onTogglePassthrough = {
                    drawerVisible = false
                    onSetPassthrough(!audioPassthrough)
                    notice = reloadingNotice
                },
                episodes = episodes,
                currentEpisodeId = currentEpisodeId,
                versions = versions,
                versionTitlePrefix = versionTitlePrefix,
                selectedVersionId = activePlan.mediaSourceId ?: selectedVersionId,
                onSelectVersion = { sourceId ->
                    drawerVisible = false
                    if (timelineLockedLive) notice = partyControlLocked else onSelectVersion(sourceId)
                },
                changingStream = transitionPending,
                onSelectEpisode = { episodeId ->
                    drawerVisible = false
                    chooseEpisode(episodeId)
                },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        // 抽屉选集换版本的浮层（多版本 + 每次询问）：选完按该版本换集起播
        versionPickEpisode?.takeIf { it.episode.versions.isNotEmpty() }?.let { choice ->
            val episode = choice.episode
            val prefix = title.ifBlank { episode.title }
            NovumOptionListDialog(
                title = stringResource(R.string.detail_pref_dialog_version),
                options = episode.versions.map { it.displayLine(titlePrefix = prefix) },
                optionDetails = episode.versions.map { it.detailsText() },
                selectedIndex = choice.versionPickIndex(),
                onSelect = { index ->
                    val version = episode.versions.getOrNull(index)
                    versionPickEpisode = null
                    if (timelineLockedLive) notice = partyControlLocked
                    else if (version != null) openManualEpisode(episode.id, version.sourceId, versionPickFinished)
                },
                onDismiss = { versionPickEpisode = null },
            )
        }

        if (confirmExit) {
            PlayerExitAlert(
                artworkUrl = artworkUrl,
                logoUrl = logoUrl,
                title = title,
                episodeTitle = episodeTitle,
                onExit = onExit,
                onCancel = { confirmExit = false },
            )
        }

        if (playbackFailed) {
            PlaybackFailureDialog(
                title = stringResource(R.string.player_error_title),
                message = displayedNetworkError?.userMessage() ?: stringResource(R.string.player_error_hint, displayedErrorCode),
                onRetry = {
                    networkRetryUsed = false
                    onRetryFailedPlayback(failedPositionMs, failedPlan)
                },
                onReturn = onExit,
            )
        }
    }
}

/** Retried items can be structurally equal while identifying different attempts. */
private class PendingPlaybackFailure(
    val item: MediaItem,
    val attempt: Int,
    val positionMs: Long,
    val error: PlaybackException,
)

/** Playback-specific entry point for the shared, focus-contained error menu. */
@Composable
internal fun PlaybackFailureDialog(
    title: String,
    message: String,
    onRetry: () -> Unit,
    onReturn: () -> Unit,
) = com.novum.tv.ui.component.NovumRetryDialog(
    title = title,
    message = message,
    onRetry = onRetry,
    onReturn = onReturn,
)

/** Every control that can suspend an automatic episode transition participates in observation. */
private data class AutoNextPlaybackSample(
    val positionMs: Long,
    val durationMs: Long,
    val canAdvance: Boolean,
    val ended: Boolean,
    val enabled: Boolean,
    val cancelled: Boolean,
    val nextEpisodeId: String?,
    val introEndMs: Long?,
    val outroStartMs: Long?,
    val autoSkipMarkers: Boolean,
)

/** Playback intent can change while the player stays in BUFFERING; synchronize after each event batch. */
internal open class PlaybackUiListener(
    private val onPlaying: (Boolean) -> Unit,
    private val onBuffering: (Boolean) -> Unit,
    private val onPlayIntent: (Boolean) -> Unit = {},
) : Player.Listener {
    fun synchronize(player: Player) {
        onPlaying(player.isPlaying)
        onPlayIntent(player.playWhenReady)
        updateBuffering(player)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = onPlaying(isPlaying)

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = onPlayIntent(playWhenReady)

    override fun onEvents(player: Player, events: Player.Events) = updateBuffering(player)

    private fun updateBuffering(player: Player) {
        onBuffering(player.playbackState == Player.STATE_BUFFERING && player.playWhenReady)
    }
}

/**
 * 同一延迟下保留全部 cue，短于延迟的字幕也按原顺序显示和清除。
 * 延迟使用媒体时间，倍速变化时重排；暂停或缓冲时冻结，跳转时撤销旧任务。
 */
internal class CueDelayScheduler(
    private val handler: android.os.Handler,
    private val onCues: (List<Cue>) -> Unit,
) {
    private class PendingCue(val cues: List<Cue>, var remainingMediaMs: Double) {
        var scheduledAtMs: Long = 0L
        lateinit var task: Runnable
    }

    private val pending = mutableSetOf<PendingCue>()
    private var activeDelayMs: Long? = null
    private var running = true
    private var playbackSpeed = 1f
    private var textSelection = emptyList<Pair<androidx.media3.common.TrackGroup, Int>>()

    /** 换字幕轨立即撤销旧轨延迟队列；只换音轨时保留正在显示的字幕。 */
    fun onTracksChanged(tracks: Tracks) {
        val selection = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
            .flatMap { group ->
                (0 until group.length).filter(group::isTrackSelected).map { group.mediaTrackGroup to it }
            }
        if (selection == textSelection) return
        textSelection = selection
        cancel()
        onCues(emptyList())
    }

    fun setRunning(value: Boolean) {
        if (running == value) return
        running = value
        if (value) {
            pending.forEach(::schedule)
        } else {
            freezePending()
        }
    }

    /** Match native ASS's media-time delay, including cues queued before a speed change. */
    fun setPlaybackSpeed(value: Float) {
        if (!value.isFinite() || value <= 0f || playbackSpeed == value) return
        if (running) freezePending()
        playbackSpeed = value
        if (running) pending.forEach(::schedule)
    }

    private fun freezePending() {
        val now = android.os.SystemClock.uptimeMillis()
        pending.forEach { event ->
            handler.removeCallbacks(event.task)
            val elapsedMediaMs = (now - event.scheduledAtMs).coerceAtLeast(0L) * playbackSpeed.toDouble()
            event.remainingMediaMs = (event.remainingMediaMs - elapsedMediaMs).coerceAtLeast(0.0)
        }
    }

    fun submit(cues: List<Cue>, delayMs: Long) {
        val delay = delayMs.coerceAtLeast(0L)
        if (activeDelayMs != delay) cancel()
        activeDelayMs = delay
        if (delay == 0L) {
            onCues(cues)
            return
        }
        val event = PendingCue(cues, delay.toDouble())
        event.task = Runnable {
            if (pending.remove(event)) onCues(event.cues)
        }
        pending += event
        if (running) schedule(event)
    }

    private fun schedule(event: PendingCue) {
        event.scheduledAtMs = android.os.SystemClock.uptimeMillis()
        handler.postDelayed(event.task, kotlin.math.ceil(event.remainingMediaMs / playbackSpeed).toLong())
    }

    fun cancel() {
        pending.forEach { handler.removeCallbacks(it.task) }
        pending.clear()
        activeDelayMs = null
    }
}

/** 进度采样间隔。 */
private const val POSITION_TICK_MS = 500L

/** 控制条无操作后自动隐藏时间。 */
private const val CONTROLS_HIDE_MS = 5_000L

/** 隐藏态「亮一下」的停留时间。 */
private const val CONTROLS_PEEK_MS = 2_500L

/** 控制条显隐动画时长。 */
private const val CONTROLS_FADE_MS = 200

/** 精细 seek 的合并窗口：连续按键只发一次 seekTo。 */
private const val SCRUB_THROTTLE_MS = 120L

/** 临近结束浮出「下一集」按钮的窗口：最后 60 秒。 */
private const val NEXT_EPISODE_WINDOW_MS = 60_000L

/** 「下一集」浮钮的底部让位：坐进控制条上方的空档，控制条呼出时不与按钮行重叠。 */
private val NEXT_EPISODE_BOTTOM_PAD = 140.dp

/** 可选倍速档位。 */
private val PLAYBACK_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/** 「优先视频质量」策略值：每次询问（抽屉换集先弹版本选择层）。 */
internal const val ASK_STRATEGY = "ask"
