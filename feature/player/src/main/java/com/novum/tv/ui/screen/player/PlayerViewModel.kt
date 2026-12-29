package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.novum.tv.core.capability.CapabilityProvider
import com.novum.tv.core.cast.CastSession
import com.novum.tv.core.data.di.ApplicationScope
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.DanmuRepository
import com.novum.tv.data.repository.DanmuTarget
import com.novum.tv.data.repository.displayTitle
import com.novum.tv.data.repository.resolveDanmu
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.PlaybackRepository
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.DEFAULT_SEEK_BACK_STEP_SECONDS
import com.novum.tv.data.settings.DEFAULT_SEEK_FORWARD_STEP_SECONDS
import com.novum.tv.data.settings.clampedSeekStepSeconds
import com.novum.tv.data.settings.danmuConfig
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuComment
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.DanmuSize
import com.novum.tv.model.DanmuSpeed
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.navigation.PlayerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 换集弹窗需要同时拿到版本和记忆，不能等待下一帧重组后才设置首焦。 */
internal data class EpisodeVersionChoice(val episode: Episode, val rememberedSourceId: String?)

/**
 * 播放页 UI 状态。
 *
 * @param plan 播放计划三态。
 * @param title 顶部标题（剧集显示「剧名 · 集名」）。
 * @param subtitle 播放方式描述，在抽屉的画质 tab 展示。
 * @param subtitlesEnabled 设置里的「默认开启字幕」，决定外挂字幕是否默认选中。
 * @param subtitleSize 字幕字号档位（0 较小 – 4 大），驱动字幕层字号。
 * @param subtitleWeight 字幕粗细（0 细、1 标准、2 粗）。
 */
data class PlayerUiState(
    val plan: UiState<PlaybackPlan> = UiState.Loading,
    val title: String = "",
    /** 左上角 ClearLogo（标题位换透明底标题图）；无图为 null，界面回落文本标题。 */
    val logoUrl: String? = null,
    /** Landscape artwork for the full-screen playback exit alert. */
    val artworkUrl: String? = null,
    /** 分集名独立放在作品标题 / ClearLogo 下方。 */
    val episodeTitle: String? = null,
    val subtitle: String = "",
    val subtitlesEnabled: Boolean = true,
    val subtitleSize: Int = 2,
    val subtitleWeight: Int = 1,
    /** 字幕抬升档位（0=默认居中 1/2 往高 3/4 往低（五档双向，二次））。 */
    val subtitleOffsetLevel: Int = 0,
    /** 剧集共享（电影按条目）记忆的片头结束位置（毫秒）。 */
    val introEndMs: Long? = null,
    /** 剧集共享（电影按条目）记忆的片尾开始位置（毫秒）。 */
    val outroStartMs: Long? = null,
    /** 音频直通开关当前值（抽屉里展示与切换）。 */
    val audioPassthrough: Boolean = true,
    val playbackSettings: AppSettings = AppSettings(),
    /** 下一集 id；电影 / 定位失败时为 null（播放结束浮钮）。 */
    val nextEpisodeId: String? = null,
    /** 当前季分集列表（抽屉「选集」页数据）；电影/定位失败为空。 */
    val episodes: List<Episode> = emptyList(),
    /** 「每次询问」换集时，按目标分集恢复仍然可用的手选版本。 */
    val rememberedEpisodeVersions: Map<String, String> = emptyMap(),
    /** 当前播放条目的版本列表（电影或当前分集；抽屉「版本」页）。 */
    val versions: List<MediaVersionOption> = emptyList(),
    /** 当前播放的分集 id（抽屉选集页高亮当前集用）；电影为 null。 */
    val currentEpisodeId: String? = null,
    /** 影片/剧集简介（抽屉「简介」页兜底：电影只有它，分集缺简介时也用它）。 */
    val overview: String? = null,
    /** 记忆的倍速档：起播即应用、切换即持久化。 */
    val playbackSpeed: Float = 1f,
    /** 独立的快退、快进步长（秒）。 */
    val seekBackStepSeconds: Int = DEFAULT_SEEK_BACK_STEP_SECONDS,
    val seekForwardStepSeconds: Int = DEFAULT_SEEK_FORWARD_STEP_SECONDS,
    /** 音频能力位：允许渲染器按实际格式进一步查询 DSP offload 支持。 */
    val offloadCapable: Boolean = false,
    /** 首次读完本地输出设置后再创建播放引擎。 */
    val outputReady: Boolean = false,
    /** 音轨语言偏好（设置，空串=自动选最高规格；起播经 ExoPlayer 语言偏好消费）。 */
    val preferredAudioLanguage: String = "",
    /** 字幕语言偏好（设置，空串=跟随媒体默认轨）。 */
    val preferredSubtitleLanguage: String = "",
    /** 条目级手动记忆（抽屉切轨/详情选版本的持久化），起播时由界面恢复。 */
    val rememberedPrefs: ItemPlaybackPrefsStore.ItemPrefs? = null,
    /** 优先视频质量策略（设置）：抽屉换集在「每次询问」档先弹版本层。 */
    val versionStrategy: String = "",
    /** 自动连播固定开启：片尾 10 秒窗口开始后自动切集，用户交互可取消。 */
    val autoPlayNext: Boolean = true,
    /** 弹幕会话（配置 + 加载状态 + 数据 + 偏移 + 手动搜索流程）。 */
    val danmu: DanmuSession = DanmuSession(),
    val versionSwitching: Boolean = false,
    /** 自动换线期间保留报错位置，快进、快退时改为最新目标。 */
    val lineRetryPositionMs: Long? = null,
    val versionSwitchError: NovumError? = null,
    val versionSwitchFailureCount: Int = 0,
    /** A refreshed signed URL may be identical; still prepare a new media attempt. */
    val playbackAttempt: Int = 0,
) {

    /** 播放计划数据，非成功态为 null。 */
    val data: PlaybackPlan? get() = (plan as? UiState.Success)?.data
    internal val changingStream: Boolean get() = versionSwitching || lineRetryPositionMs != null
}

/**
 * 播放页 ViewModel。
 *
 * 只负责「取计划」和「上报进度」，播放器实例由界面持有：
 * 播放器是短生命周期、强绑定 Surface 的对象，放在 ViewModel 里反而会泄漏。
 *
 * @param playback 播放仓储。
 * @param media 媒体仓储，用于取标题与续播位置。
 * @param capability 设备能力：决定是否开启音频 offload。
 * @param logger 日志门面（偏好写入失败留痕）。
 * @param appScope 进程级作用域：保证有序播放上报不随页面离场被取消。
 * @param savedStateHandle 路由参数载体。
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val playback: PlaybackRepository,
    private val media: MediaRepository,
    private val settings: SettingsRepository,
    private val danmuRepository: DanmuRepository,
    private val capability: CapabilityProvider,
    private val playbackPrefs: ItemPlaybackPrefsStore,
    internal val sessionHolder: SessionHolder,
    private val logger: NovumLogger,
    @ApplicationContext private val appContext: Context,
    @ApplicationScope private val appScope: CoroutineScope,
    savedStateHandle: SavedStateHandle,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    /** 当前播放条目 id（剧集为具体分集）。 */
    private val route = savedStateHandle.toRoute<PlayerRoute>()
    internal val itemId: String = route.itemId
    internal val isExternalCast: Boolean get() = route.externalSessionId != null
    private var castSource: CastSession? = null

    /** 路由起播位置覆盖：详情页「从头播放」传 0；null 走默认续播/片头跳过规则。 */
    private val routeStartMs: Long? = route.startPositionMs
    /** 指定版本（详情页版本选择带入）。 */
    private val routeMediaSourceId: String? = route.mediaSourceId

    private val markerOwner = playbackPrefs.markerOwner()
    private var markerScope: ItemPlaybackPrefsStore.MarkerScope? = null
    /** A delayed plan response must not replace a marker changed while the request was pending. */
    private var markerRevision = 0L
    private var manualTrackRevision = 0L

    /** 设备是否声明音频直通能力，同时作为渲染器查询格式级 offload 支持的前提。 */
    val audioPassthroughAvailable: Boolean =
        capability.capabilities.audioPassthrough.isNotEmpty()

    private val _state = MutableStateFlow(PlayerUiState(offloadCapable = audioPassthroughAvailable))
    private val observedSettings = MutableStateFlow<AppSettings?>(null)
    // DataStore 按顺序提交。最新一步尚在写入时，上一档的回流不能覆盖遥控器预览。
    private var seekBackSave: Job? = null
    private var seekForwardSave: Job? = null
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    /** 绑定进入播放页时的服务端/账号，离场后的排队上报不能改投新登录会话。 */
    private val reporter = playback.sessionReporter()

    /** 记录当前播放方式，退出时上报要用。 */
    private var method: PlayMethod = PlayMethod.DirectPlay

    /** PlaybackInfo 会话 id，进度上报原样回传；重取播放计划后同步更新。 */
    private var playSessionId: String? = null
    private var stopped = false
    private var returnPositionMs: Long? = null
    internal var resumeWhenReady = true
        private set

    /** 当前计划的资源文件名（弹幕自动匹配锚点）。 */
    private var planFileName: String? = null

    /**
     * 本次播放生效的版本（路由显式 > 条目记忆）。重取播放计划时必须沿用：
     * 不传的话服务端会按默认/策略重新挑版本，用户在详情页选的「4K HDR」会在
     * 兜底重试时悄悄换成别的版本。
     */
    private var requestedMediaSourceId: String? = null

    /** 手动选定/记忆的弹幕分集（null = 自动匹配）。 */
    private var danmuEpisodeId: String? = null
    private var danmuSelectionAdopted = false
    private val playbackOwner = sessionHolder.capture()
    private fun ownsPlaybackSession() = isExternalCast || sessionHolder.capture() === playbackOwner
    private var danmuTarget: DanmuTarget? = null
    private var danmuSeason: ItemPlaybackPrefsStore.DanmuSeason? = null
    private var danmuSource: String? = null
    private var danmuSourceAdopted = false
    private var danmuResults: DanmuSearch.Results? = null
    private data class DanmuRequestKey(
        val fileName: String?, val manualId: String?, val target: DanmuTarget?, val source: String?,
    )
    private data class LoadedDanmu(val episodeId: String, val comments: List<DanmuComment>, val title: String?)
    private var danmuRequestKey: DanmuRequestKey? = null
    private var loadedDanmu: LoadedDanmu? = null

    private fun danmuRequest(fileName: String?, manualId: String?) = DanmuRequestKey(
        fileName.takeIf { manualId == null }, manualId,
        danmuTarget.takeIf { manualId == null }, danmuSource.takeIf { manualId == null },
    )

    /** 手动搜索任务（与弹幕加载任务分开取消，互不干扰）。 */
    private var danmuSearchJob: Job? = null
    private var danmuSearchRequest: Pair<String, String>? = null

    /**
     * 重入锁：首次加载、换线与重载共用同一个计划任务。
     * 并发请求会让"先发出的慢响应"覆盖"后发出的新计划"（例如换线后又被旧直连结果顶回），
     * 取消旧任务 + 协程协作式取消保证最后发起的计划才是生效计划。
     */
    private var planJob: Job? = null
    // A delayed settings write must not restart playback after a newer request, even
    // while that request is still loading and the previous plan is still visible.
    private var playbackRequestRevision = 0L
    // These item-level reads must survive a URL/version/renderer plan replacement.
    private var episodeListJob: Job? = null
    private var seriesDecorationJob: Job? = null
    private class EpisodeVersionRequest(val id: String, val result: Deferred<EpisodeVersionChoice>) {
        var waiters = 0
    }
    private var episodeVersionRequest: EpisodeVersionRequest? = null

    /**
     * 弹幕任务锁：加载/重试/换匹配共用，换集或重开时取消旧任务
     * 防止旧分集的慢响应覆盖新状态。
     */
    private var danmuJob: Job? = null

    /**
     * 倍速档是否已经采纳过设置快照。
     *
     * 只有首次取计划时从设置读倍速；之后重取计划（直通切换、换线或重载）
     * 一律沿用内存里的当前档。否则：用户在播放页调了倍速 → 设置写入尚未落盘（或
     * 快照仍是旧值）→ 切直通触发重载 → 倍速被回写成旧档，播放器按旧速度重建。
     */
    private var speedAdopted = false
    private var audioPassthroughAdopted = false

    /** 首次读取后沿用当前字幕样式，重取计划不覆盖尚未落盘的调节值。 */
    private var subtitleSizeAdopted = false
    private var subtitleWeightAdopted = false
    private var subtitleOffsetAdopted = false
    private var danmuEnabledAdopted = false
    private var danmuConfigAdopted = false
    private var danmuOffsetAdopted = false

    private fun replan(
        versionSwitching: Boolean = false,
        lineRetryPositionMs: Long? = null,
        block: suspend CoroutineScope.() -> Unit,
    ) {
        if (stopped || !ownsPlaybackSession()) return
        playbackRequestRevision++
        planJob?.cancel()
        _state.update {
            it.copy(
                versionSwitching = versionSwitching,
                lineRetryPositionMs = lineRetryPositionMs,
                versionSwitchError = null,
            )
        }
        planJob = viewModelScope.launch {
            if (ownsPlaybackSession()) block()
        }
    }

    /**
     * 倍速切换：立即持久化（跨片记忆）并同步 UiState。
     *
     * 播放器实例由界面持有——UI 层同时调 player.setPlaybackSpeed 生效
     * 这里只负责记忆与状态一致性（回退/重载后仍按记忆档恢复）。
     */
    fun setPlaybackSpeed(speed: Float) {
        if (!speed.isFinite()) return
        // A control interaction can happen while the first plan is still loading. Mark the
        // value adopted immediately; otherwise that pending plan would later copy the stale
        // settings snapshot over the user's current speed.
        speedAdopted = true
        val value = speed.coerceIn(0.75f, 2f)
        _state.update { it.copy(playbackSpeed = value) }
        persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(playbackSpeed = value) }
            }.onFailure { logger.w(TAG, "倍速偏好写入失败", it) }
        }
    }

    /**
     * 字幕字号切换（抽屉字幕 tab 加调节入口）：立即同步 UiState
     * （[com.novum.tv.ui.screen.player.SubtitleLayer] 响应式跟随）并持久化（跨片记忆）。
     */
    fun setSubtitleSize(level: Int) {
        val coerced = level.coerceIn(0, 4)
        subtitleSizeAdopted = true
        _state.update { it.copy(subtitleSize = coerced) }
        persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(subtitleSize = coerced) }
            }.onFailure { logger.w(TAG, "字幕字号偏好写入失败", it) }
        }
    }

    /** 字幕粗细立即更新渲染并持久化，跨片沿用。 */
    fun setSubtitleWeight(level: Int) {
        val coerced = level.coerceIn(0, 2)
        subtitleWeightAdopted = true
        _state.update { it.copy(subtitleWeight = coerced) }
        persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(subtitleWeight = coerced) }
            }.onFailure { logger.w(TAG, "字幕粗细偏好写入失败", it) }
        }
    }

    /**
     * 字幕抬升档位切换（抽屉字幕 tab 调节字幕高度）：
     * 立即同步 UiState（SubtitleLayer 底部留白响应式跟随）并持久化（跨片记忆）。
     */
    fun setSubtitleOffsetLevel(level: Int) {
        val coerced = level.coerceIn(0, 4)
        subtitleOffsetAdopted = true
        _state.update { it.copy(subtitleOffsetLevel = coerced) }
        persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(subtitleOffsetLevel = coerced) }
            }.onFailure { logger.w(TAG, "字幕高度偏好写入失败", it) }
        }
    }

    /** 调整快退单次步长。 */
    fun setSeekBackStepSeconds(seconds: Int) {
        val value = seconds.clampedSeekStepSeconds()
        _state.update { it.copy(seekBackStepSeconds = value, playbackSettings = it.playbackSettings.copy(seekBackStepSeconds = value)) }
        seekBackSave = persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(seekBackStepSeconds = value) }
            }.onFailure { logger.w(TAG, "快退步长偏好写入失败", it) }
        }
    }

    /** 调整快进单次步长。 */
    fun setSeekForwardStepSeconds(seconds: Int) {
        val value = seconds.clampedSeekStepSeconds()
        _state.update { it.copy(seekForwardStepSeconds = value, playbackSettings = it.playbackSettings.copy(seekForwardStepSeconds = value)) }
        seekForwardSave = persistManualSelection {
            runCatchingSuspend {
                settings.update { it.copy(seekForwardStepSeconds = value) }
            }.onFailure { logger.w(TAG, "快进步长偏好写入失败", it) }
        }
    }

    /** 将当前位置记为片头结束点；剧集各集共用，传 null 清除。 */
    fun setIntroEndMarker(positionMs: Long?) = updatePlaybackMarker(positionMs, intro = true)

    /** 将当前位置记为片尾开始点；剧集各集共用，传 null 清除。 */
    fun setOutroStartMarker(positionMs: Long?) = updatePlaybackMarker(positionMs, intro = false)

    private fun updatePlaybackMarker(positionMs: Long?, intro: Boolean) {
        val scope = markerScope ?: return
        val value = positionMs?.coerceAtLeast(0L)
        markerRevision++
        _state.update {
            if (intro) it.copy(introEndMs = value) else it.copy(outroStartMs = value)
        }
        // Finish an ordered save even when the user immediately moves to the next episode.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingSuspend {
                playbackPrefs.updateMarker(scope, value, intro)
            }.onFailure { logger.w(TAG, "片头片尾标记写入失败", it) }
        }
    }

    /**
     * 抽屉手动切轨记忆：按条目持久化，下次播放恢复。
     *
     * 只记改动的那类轨道（字幕/音轨互不覆盖）；「关闭字幕」记 disabled 位
     * 再选具体轨时自动清位。合并写由 [ItemPlaybackPrefsStore.update] 保证。
     */
    fun rememberManualTrack(
        isText: Boolean,
        label: String,
        language: String?,
        disabled: Boolean = false,
        rawLabel: String? = null,
        channels: Int? = null,
        formatId: String? = null,
    ) {
        if (!ownsPlaybackSession()) return
        manualTrackRevision++
        val ref = ItemPlaybackPrefsStore.TrackRef(label = label, language = language, rawLabel = rawLabel, channels = channels, formatId = formatId)
        // 轨道变更会立即触发 onTracksChanged。先更新恢复策略的快照，
        // 否则监听器还拿着起播时的旧记忆，会把用户刚选的轨道切回去。
        _state.update { state ->
            val previous = state.rememberedPrefs ?: ItemPlaybackPrefsStore.ItemPrefs(itemId = itemId)
            state.copy(
                rememberedPrefs = if (isText) {
                    previous.copy(subtitleTrack = ref.takeUnless { disabled }, subtitleDisabled = disabled)
                } else {
                    previous.copy(audioTrack = ref)
                },
            )
        }
        if (isExternalCast) return
        persistManualSelection {
            playbackPrefs.update(
                itemId = itemId,
                subtitleTrack = if (isText && !disabled) ref else null,
                audioTrack = if (!isText) ref else null,
                subtitleDisabled = if (isText) disabled else null,
                clearSubtitleTrack = isText && disabled,
                owner = markerOwner,
            )
        }
    }

    /** 刚选完轨道或版本就退出、换集，也要完成写入。切到 IO 之前先固定当前账号。 */
    private fun persistManualSelection(write: suspend () -> Unit): Job =
        appScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            runCatchingSuspend { write() }.onFailure { logger.w(TAG, "播放选择写入失败", it) }
        }

    // ---- 弹幕（UHDNOW 原生能力；非 UHD 服务器在鉴权处失败并静默降级）----

    /** 本集手选优先，随后检查同季来源、文件名候选和按剧名搜索的分集。 */
    private fun startDanmu(fileName: String?, manualEpisodeId: String?, title: String? = null, force: Boolean = false) {
        if (sessionHolder.capture() !== playbackOwner) {
            clearDanmu()
            return
        }
        if (!_state.value.danmu.config.enabled || isExternalCast) return
        val request = danmuRequest(fileName, manualEpisodeId)
        if (!force && request == danmuRequestKey &&
            (danmuJob?.isActive == true || _state.value.danmu.load is DanmuLoad.Loaded)) return
        danmuJob?.cancel()
        danmuRequestKey = request
        if (force) loadedDanmu = null
        _state.update { it.copy(danmu = it.danmu.copy(comments = emptyList(),
            canResetMatch = manualEpisodeId != null || danmuSource != null)) }
        danmuJob = viewModelScope.launch {
            if (manualEpisodeId != null) {
                loadDanmuComments(manualEpisodeId, manual = true, title)
                return@launch
            }
            _state.update { it.copy(danmu = it.danmu.copy(load = DanmuLoad.Matching)) }
            val season = danmuSeason
            if (!danmuSourceAdopted && season != null) {
                val saved = runCatchingSuspend { playbackPrefs.danmuSource(season) }.getOrNull()
                currentCoroutineContext().ensureActive()
                if (sessionHolder.capture() !== playbackOwner) return@launch
                danmuSource = saved
                danmuSourceAdopted = true
                _state.update { it.copy(danmu = it.danmu.copy(canResetMatch = saved != null)) }
            }
            // 个别分集详情没有剧名，复用已经发出的剧集请求，不影响播放计划或手动选择。
            if (danmuTarget != null && danmuTarget?.series.isNullOrBlank() && playbackOwner.serviceKind == ServiceKind.UhdNow) {
                seriesDecorationJob?.join()
            }
            if (sessionHolder.capture() !== playbackOwner) return@launch
            danmuRequestKey = danmuRequest(fileName, manualEpisodeId)
            val target = danmuTarget
            val source = danmuSource
            val result = withContext(dispatchers.default) {
                danmuRepository.resolveDanmu(fileName, target, source, playbackOwner.serviceKind == ServiceKind.UhdNow) {
                    sessionHolder.capture() === playbackOwner
                }
            }
            currentCoroutineContext().ensureActive()
            if (sessionHolder.capture() !== playbackOwner) return@launch
            when (result) {
                is NovumResult.Failure -> _state.update {
                    it.copy(danmu = it.danmu.copy(load = DanmuLoad.Failed(result.error)))
                }
                is NovumResult.Success -> {
                    val episode = result.value
                    if (episode == null) {
                        _state.update { it.copy(danmu = it.danmu.copy(load = DanmuLoad.Unmatched)) }
                    } else loadDanmuComments(episode.episodeId, manual = false, episode.displayTitle())
                }
            }
        }
    }

    private fun clearDanmu() {
        danmuJob?.cancel()
        danmuJob = null
        danmuSearchJob?.cancel()
        danmuSearchJob = null
        danmuResults = null
        danmuRequestKey = null
        loadedDanmu = null
        _state.update {
            it.copy(
                danmu = it.danmu.copy(
                    load = DanmuLoad.Idle,
                    comments = emptyList(),
                    search = DanmuSearch.Idle,
                ),
            )
        }
    }

    /** 拉取指定分集的弹幕并进入 Loaded 态。 */
    private suspend fun loadDanmuComments(episodeId: String, manual: Boolean, title: String? = null) {
        if (sessionHolder.capture() !== playbackOwner) return
        val cached = loadedDanmu?.takeIf { it.episodeId == episodeId }
        if (cached != null) {
            _state.update { it.copy(danmu = it.danmu.copy(
                load = DanmuLoad.Loaded(episodeId, cached.comments.size, title ?: cached.title, manual),
                comments = cached.comments,
            )) }
            return
        }
        _state.update { it.copy(danmu = it.danmu.copy(load = DanmuLoad.Loading, comments = emptyList())) }
        val result = danmuRepository.comments(episodeId)
        currentCoroutineContext().ensureActive()
        if (sessionHolder.capture() !== playbackOwner) return
        when (result) {
            is NovumResult.Success -> {
                loadedDanmu = LoadedDanmu(episodeId, result.value, title)
                _state.update { state ->
                    state.copy(
                        danmu = state.danmu.copy(
                            load = DanmuLoad.Loaded(episodeId, result.value.size, title, manual),
                            comments = result.value,
                        ),
                    )
                }
            }

            is NovumResult.Failure -> _state.update { state ->
                state.copy(danmu = state.danmu.copy(load = DanmuLoad.Failed(result.error)))
            }
        }
    }

    /**
     * 弹幕开关（抽屉）：立即生效并持久化为全局默认；开启时若尚未加载则启动加载，
     * 关闭时取消进行中的加载任务（否则抽屉会停在「正在匹配」）。
     */
    fun setDanmuEnabled(enabled: Boolean) {
        danmuEnabledAdopted = true
        _state.update { it.copy(danmu = it.danmu.copy(config = it.danmu.config.copy(enabled = enabled))) }
        if (!enabled) {
            clearDanmu()
        }
        persistManualSelection { settings.update { it.copy(danmuEnabled = enabled) } }
        if (enabled && _state.value.danmu.load == DanmuLoad.Idle) {
            startDanmu(planFileName, danmuEpisodeId)
        }
    }

    /**
     * 弹幕渲染参数调节（透明度/区域/字号/密度/速度）：立即生效并写回全局设置。
     */
    fun updateDanmuConfig(transform: (DanmuConfig) -> DanmuConfig) {
        danmuConfigAdopted = true
        val next = transform(_state.value.danmu.config)
        _state.update { it.copy(danmu = it.danmu.copy(config = next)) }
        persistManualSelection {
            settings.update { s ->
                s.copy(
                    danmuOpacity = next.opacity,
                    danmuDensity = next.density,
                    danmuArea = next.area,
                    danmuSize = when (next.size) {
                        DanmuSize.Smaller -> 1
                        DanmuSize.Small -> 2
                        DanmuSize.Medium -> 3
                        DanmuSize.Large -> 4
                        DanmuSize.Larger -> 5
                    },
                    danmuSpeed = when (next.speed) {
                        DanmuSpeed.Slow -> 1
                        DanmuSpeed.Fast -> 3
                        else -> 2
                    },
                )
            }
        }
    }

    /**
     * 弹幕时间偏移微调（±100ms 步进，范围 ±1 小时）：按条目持久化。
     *
     * @param deltaMs 偏移增量（正=弹幕延后）。
     */
    fun adjustDanmuOffset(deltaMs: Long) {
        if (sessionHolder.capture() !== playbackOwner) return
        danmuOffsetAdopted = true
        val next = (_state.value.danmu.offsetMs + deltaMs).coerceIn(-DANMU_OFFSET_LIMIT_MS, DANMU_OFFSET_LIMIT_MS)
        _state.update { it.copy(danmu = it.danmu.copy(offsetMs = next)) }
        persistManualSelection { playbackPrefs.update(itemId = itemId, danmuOffsetMs = next, owner = markerOwner) }
    }

    /** 重置弹幕偏移（回到 0，同样落盘记忆）。 */
    fun resetDanmuOffset() {
        if (sessionHolder.capture() !== playbackOwner) return
        danmuOffsetAdopted = true
        _state.update { it.copy(danmu = it.danmu.copy(offsetMs = 0L)) }
        persistManualSelection { playbackPrefs.update(itemId = itemId, danmuOffsetMs = 0L, owner = markerOwner) }
    }

    /** 弹幕重试（失败/未匹配后手动触发）。 */
    fun retryDanmu() {
        startDanmu(planFileName, danmuEpisodeId, force = true)
    }

    /** 手动搜索动画（搜索词为当前标题或用户输入）。 */
    fun searchDanmuAnime(keyword: String) {
        if (sessionHolder.capture() !== playbackOwner) return
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        val request = "search" to trimmed
        if (danmuSearchJob?.isActive == true && danmuSearchRequest == request) return
        danmuSearchJob?.cancel()
        danmuSearchRequest = request
        danmuResults = null
        danmuSearchJob = viewModelScope.launch {
            _state.update { it.copy(danmu = it.danmu.copy(search = DanmuSearch.Searching)) }
            val result = danmuRepository.searchAnime(trimmed)
            // Some repository implementations may complete a non-cancellable
            // adapter after the Job was cancelled. Do not let that stale result
            // reopen a dialog the user already closed.
            currentCoroutineContext().ensureActive()
            if (sessionHolder.capture() !== playbackOwner) return@launch
            when (result) {
                is NovumResult.Success -> _state.update { state ->
                    state.copy(danmu = state.danmu.copy(search = DanmuSearch.Results(trimmed, result.value)))
                }

                is NovumResult.Failure -> _state.update { state ->
                    state.copy(danmu = state.danmu.copy(search = DanmuSearch.Failed(result.error)))
                }
            }
        }
    }

    /** 展开动画的分集列表（手动搜索第二步）。 */
    fun openDanmuAnime(anime: DanmuAnime) {
        if (sessionHolder.capture() !== playbackOwner) return
        val request = "episodes" to anime.bangumiId
        if (danmuSearchJob?.isActive == true && danmuSearchRequest == request) return
        danmuSearchJob?.cancel()
        val results = _state.value.danmu.search as? DanmuSearch.Results
        if (results != null) danmuResults = results.copy(initialIndex = results.animes.indexOf(anime).coerceAtLeast(0))
        danmuSearchRequest = request
        danmuSearchJob = viewModelScope.launch {
            _state.update { it.copy(danmu = it.danmu.copy(search = DanmuSearch.Searching)) }
            val result = danmuRepository.episodes(anime.bangumiId)
            currentCoroutineContext().ensureActive()
            if (sessionHolder.capture() !== playbackOwner) return@launch
            when (result) {
                is NovumResult.Success -> {
                    val rows = result.value
                    val target = danmuTarget
                    val numbered = withContext(dispatchers.default) { target?.episodeIndex(rows) }
                    currentCoroutineContext().ensureActive()
                    if (sessionHolder.capture() !== playbackOwner) return@launch
                    val active = danmuEpisodeId ?: (_state.value.danmu.load as? DanmuLoad.Loaded)?.episodeId
                    val selected = rows.indexOfFirst { it.episodeId == active }.takeIf { it >= 0 }
                    val page = DanmuSearch.Episodes(anime, rows, selected ?: numbered ?: 0,
                        numbered?.takeIf { target?.sourceCompatible(anime) == true })
                    _state.update { it.copy(danmu = it.danmu.copy(search = page)) }
                }

                is NovumResult.Failure -> _state.update { state ->
                    state.copy(danmu = state.danmu.copy(search = DanmuSearch.Failed(result.error)))
                }
            }
        }
    }

    /** 本集始终尊重手选。只有编号与正片一一对应时，才在同季复用来源。 */
    fun selectDanmuEpisode(episode: DanmuEpisode) {
        if (sessionHolder.capture() !== playbackOwner) return
        val page = _state.value.danmu.search as? DanmuSearch.Episodes
        val reusable = page?.reusableIndex?.let { page.episodes.getOrNull(it) } == episode
        rememberDanmuSelection(episode.episodeId, if (reusable) page.anime.bangumiId else null)
        startDanmu(planFileName, episode.episodeId, episode.displayTitle())
    }

    private fun rememberDanmuSelection(episodeId: String?, source: String?) {
        dismissDanmuSearch()
        danmuEpisodeId = episodeId
        danmuSelectionAdopted = true
        danmuSource = source
        danmuSourceAdopted = true
        _state.update { it.copy(
            rememberedPrefs = (it.rememberedPrefs ?: ItemPlaybackPrefsStore.ItemPrefs(itemId)).copy(danmuEpisodeId = episodeId),
            danmu = it.danmu.copy(canResetMatch = episodeId != null),
        ) }
        val season = danmuSeason
        persistManualSelection { playbackPrefs.saveDanmuSelection(itemId, episodeId, season, source, markerOwner) }
    }

    fun dismissDanmuSearch() {
        danmuResults = null
        closeDanmuSearch()
    }

    /** 分集页退回已取得的搜索结果，再退回搜索表单。 */
    fun closeDanmuSearch() {
        danmuSearchJob?.cancel()
        danmuSearchJob = null
        val previous = danmuResults ?: DanmuSearch.Idle
        danmuResults = null
        _state.update { it.copy(danmu = it.danmu.copy(search = previous)) }
    }

    /** 恢复自动匹配时清除本集手选和本季来源。 */
    fun useDanmuAutoMatch() {
        if (sessionHolder.capture() !== playbackOwner) return
        rememberDanmuSelection(null, null)
        startDanmu(planFileName, null, force = true)
    }

    // 共用一次订阅。写入尚未完成时，其他设置的变化不能冲掉刚调整的步长。
    private fun applySettings(value: AppSettings) {
        val previous = observedSettings.value
        val back = value.seekBackStepSeconds.clampedSeekStepSeconds()
        val forward = value.seekForwardStepSeconds.clampedSeekStepSeconds()
        val backChanged = seekBackSave?.isActive != true && previous?.seekBackStepSeconds?.clampedSeekStepSeconds() != back
        val forwardChanged = seekForwardSave?.isActive != true && previous?.seekForwardStepSeconds?.clampedSeekStepSeconds() != forward
        if (previous == null || backChanged || forwardChanged || previous.parallelBuffering != value.parallelBuffering ||
            previous.autoSkipMarkers != value.autoSkipMarkers
        ) {
            _state.update { state ->
                val audio = if (!state.outputReady && !audioPassthroughAdopted && !isExternalCast) {
                    value.audioPassthrough
                } else state.audioPassthrough
                val nextBack = if (backChanged) back else state.seekBackStepSeconds
                val nextForward = if (forwardChanged) forward else state.seekForwardStepSeconds
                state.copy(
                    outputReady = true,
                    audioPassthrough = audio,
                    seekBackStepSeconds = nextBack,
                    seekForwardStepSeconds = nextForward,
                    playbackSettings = state.playbackSettings.copy(
                        audioPassthrough = audio,
                        seekBackStepSeconds = nextBack,
                        seekForwardStepSeconds = nextForward,
                        parallelBuffering = value.parallelBuffering,
                        autoSkipMarkers = value.autoSkipMarkers,
                    ),
                )
            }
        }
        observedSettings.value = value
    }

    init {
        viewModelScope.launch {
            runCatchingSuspend { settings.settings.collect(::applySettings) }
                .onFailure { logger.w(TAG, "播放设置读取失败", it) }
            // 读取失败或空流时仍可用默认配置起播。
            if (observedSettings.value == null) applySettings(AppSettings())
        }
        if (!isExternalCast) load()
    }

    /** Bind only the in-memory source for this route. A restored, expired route has no URL. */
    internal fun bindExternalCast(session: CastSession) {
        if (!session.started || route.externalSessionId != session.id) return
        if (castSource?.retryRevision == session.retryRevision) return
        castSource = session
        load(session.positionMs)
    }

    /**
     * 首次加载或错误态重试。
     *
     * @param startOverrideMs 指定起播位置（进度毫秒）。直通切换后重载时传入
     * 当前播放位置，避免从片头/续播点重来；为空时按续播与片头跳过规则计算。
     * 优先级：重载显式指定 > 路由「从头播放」 > 默认规则。
     */
    fun load(startOverrideMs: Long? = null) {
        cancelEpisodeVersionRequest()
        if (isExternalCast) {
            val source = castSource ?: return
            playbackRequestRevision++
            val plan = PlaybackPlan(
                url = source.url, method = PlayMethod.DirectPlay, audioTracks = emptyList(),
                subtitleTracks = emptyList(), subtitles = emptyList(), durationMs = null,
                startPositionMs = (startOverrideMs ?: source.positionMs).coerceAtLeast(0L),
                accountNamespace = null, authorizationOrigin = null,
                sourceMimeType = source.mimeType,
            )
            _state.update { it.copy(
                plan = UiState.Success(plan), title = source.title, logoUrl = null, artworkUrl = null,
                playbackAttempt = it.playbackAttempt + 1,
            ) }
            method = PlayMethod.DirectPlay
            playSessionId = null
            return
        }
        replan {
            _state.update { it.copy(plan = UiState.Loading) }
            // 条目偏好与网络详情互不依赖，随本次请求一起取消。
            val loadedTrackRevision = manualTrackRevision
            val itemPrefs = async {
                runCatchingSuspend { playbackPrefs.get(itemId, owner = markerOwner) }.getOrNull()
            }
            val detail = (media.detail(itemId) as? NovumResult.Success)?.value
            currentCoroutineContext().ensureActive()
            if (!ownsPlaybackSession()) return@replan
            val resumeMs = detail?.resumePositionMs ?: 0L
            loadItemMetadata(detail)
            var remembered = itemPrefs.await()
            val snapshot = observedSettings.filterNotNull().first()
            val subtitlesEnabled = snapshot.subtitleEnabledByDefault
            val loadedMarkerRevision = markerRevision
            markerScope = playbackPrefs.markerScope(
                itemId,
                detail?.takeIf { it.type == "Episode" }?.seriesId,
                markerOwner,
            )
            val markers = markerScope?.let { runCatchingSuspend { playbackPrefs.getMarkers(it) }.getOrNull() }
            // 仅按保存的标记跳过；显式重载位置不被片头规则覆盖。
            val markedIntro = markers?.introEndMs?.takeIf {
                it > 0L && (detail?.runtimeMinutes?.let { runtime -> it < runtime * 60_000L } ?: true)
            }
            val startMs = startOverrideMs
                ?: returnPositionMs
                ?: routeStartMs
                ?: when {
                    snapshot.autoSkipMarkers && markedIntro != null && resumeMs < markedIntro -> markedIntro
                    else -> resumeMs
                }
            // 本次播放已生效的版本优先；路由与条目记忆只决定首次起播版本。
            val savedVersion = remembered?.mediaSourceId?.takeIf { id ->
                val versions = detail?.versions.orEmpty()
                versions.isEmpty() || versions.any { it.sourceId == id }
            }
            val versionId = requestedMediaSourceId ?: routeMediaSourceId ?: savedVersion
            requestedMediaSourceId = versionId
            if (!ownsPlaybackSession()) return@replan
            val planResult = playback.plan(
                itemId = itemId,
                startPositionMs = startMs,
                mediaSourceId = versionId,
            )
            currentCoroutineContext().ensureActive()
            if (!ownsPlaybackSession()) return@replan
            when (val result = planResult) {
                is NovumResult.Success -> {
                    returnPositionMs = null
                    // A track choice may be made while plan() is suspended. Prefer the
                    // live in-memory preference so the delayed response cannot restore the
                    // snapshot captured before that user action.
                    if (loadedTrackRevision != manualTrackRevision) {
                        remembered = _state.value.rememberedPrefs ?: remembered
                    }
                    requestedMediaSourceId = result.value.mediaSourceId ?: versionId
                    method = result.value.method
                    playSessionId = result.value.playSessionId
                    planFileName = result.value.fileName
                    if (!danmuSelectionAdopted) {
                        danmuEpisodeId = remembered?.danmuEpisodeId
                        danmuSelectionAdopted = true
                    }
                    remembered = (remembered ?: ItemPlaybackPrefsStore.ItemPrefs(itemId))
                        .copy(danmuEpisodeId = danmuEpisodeId)
                    val speed = if (speedAdopted) _state.value.playbackSpeed else snapshot.playbackSpeed
                    speedAdopted = true
                    val subtitleSize = if (subtitleSizeAdopted) {
                        _state.value.subtitleSize
                    } else {
                        snapshot.subtitleSize.coerceIn(0, 4)
                    }
                    val subtitleWeight = if (subtitleWeightAdopted) {
                        _state.value.subtitleWeight
                    } else {
                        snapshot.subtitleWeight.coerceIn(0, 2)
                    }
                    val subtitleOffsetLevel = if (subtitleOffsetAdopted) {
                        _state.value.subtitleOffsetLevel
                    } else {
                        snapshot.subtitleOffsetLevel.coerceIn(0, 4)
                    }
                    subtitleSizeAdopted = true
                    subtitleWeightAdopted = true
                    subtitleOffsetAdopted = true
                    _state.update {
                        it.copy(
                            plan = UiState.Success(result.value),
                            subtitle = result.value.method.label(appContext),
                            subtitlesEnabled = subtitlesEnabled,
                            subtitleSize = subtitleSize,
                            subtitleWeight = subtitleWeight,
                            subtitleOffsetLevel = subtitleOffsetLevel,
                            introEndMs = if (loadedMarkerRevision == markerRevision) markers?.introEndMs else it.introEndMs,
                            outroStartMs = if (loadedMarkerRevision == markerRevision) markers?.outroStartMs else it.outroStartMs,
                            playbackSettings = snapshot.copy(
                                audioPassthrough = it.audioPassthrough,
                                seekBackStepSeconds = it.seekBackStepSeconds,
                                seekForwardStepSeconds = it.seekForwardStepSeconds,
                                parallelBuffering = it.playbackSettings.parallelBuffering,
                                autoSkipMarkers = it.playbackSettings.autoSkipMarkers,
                            ),
                            playbackSpeed = speed,
                            preferredAudioLanguage = snapshot.audioLanguage,
                            preferredSubtitleLanguage = snapshot.subtitleLanguage,
                            rememberedPrefs = remembered,
                            versionStrategy = snapshot.versionStrategy,
                            autoPlayNext = snapshot.autoPlayNext,
                            // The request can outlive drawer interactions. Preserve the live
                            // search and any adopted config/offset instead of restoring its old snapshot.
                            danmu = it.danmu.copy(
                                config = (if (danmuConfigAdopted) it.danmu.config else snapshot.danmuConfig())
                                    .copy(enabled = if (danmuEnabledAdopted) it.danmu.config.enabled else snapshot.danmuEnabled),
                                offsetMs = if (danmuOffsetAdopted) it.danmu.offsetMs else remembered.danmuOffsetMs,
                            ),
                        )
                    }
                    danmuEnabledAdopted = true
                    danmuConfigAdopted = true
                    danmuOffsetAdopted = true
                    // 在计划就绪后独立匹配弹幕，不阻塞视频起播。
                    startDanmu(result.value.fileName, remembered.danmuEpisodeId)
                }

                is NovumResult.Failure -> _state.update {
                    it.copy(plan = UiState.Error(result.error))
                }
            }

        }
    }

    private fun loadItemMetadata(detail: MediaDetail?) {
        episodeListJob?.cancel()
        seriesDecorationJob?.cancel()
        val episode = detail?.takeIf { it.type == "Episode" }
        danmuTarget = episode?.index?.takeIf { it > 0 }?.let { DanmuTarget(episode.seriesTitle, episode.seasonIndex, it) }
        danmuSeason = playbackPrefs.danmuSeason(episode?.seriesId, episode?.seasonIndex, markerOwner)
        _state.update { it.copy(
            title = episode?.seriesTitle ?: detail?.title.orEmpty(), logoUrl = detail?.logoUrl,
            artworkUrl = detail?.backdropUrl,
            episodeTitle = detail?.takeIf { it.type == "Episode" }?.let {
                drawerEpisodeLabel(it.seasonIndex ?: 1, it.index ?: 1, it.title)
            },
            overview = detail?.overview, versions = detail?.versions.orEmpty(),
        ) }
        episodeListJob = viewModelScope.launch { resolveEpisodeList(detail) }
        val seriesId = detail?.takeIf { it.type == "Episode" }?.seriesId ?: return
        seriesDecorationJob = viewModelScope.launch {
            if (!ownsPlaybackSession()) return@launch
            val series = (runCatchingSuspend { media.detail(seriesId) }.getOrNull() as? NovumResult.Success)?.value
                ?: return@launch
            currentCoroutineContext().ensureActive()
            if (!ownsPlaybackSession()) return@launch
            if (danmuTarget?.series.isNullOrBlank()) danmuTarget = danmuTarget?.copy(series = series.title)
            _state.update { it.copy(
                title = series.title, logoUrl = series.logoUrl ?: detail.logoUrl,
                artworkUrl = series.backdropUrl ?: detail.backdropUrl,
            ) }
        }
    }

    /**
     * 定位同季的上一集/下一集，并把该季分集整表交给抽屉「选集」页
     *
     * 只对分集生效：取剧集季列表 → 找到当前季 → 该季分集按集号取邻居。
     * 任一步失败就保持 null/空表，控制条按钮禁用占位、抽屉选集页为空提示
     * （规范 无列表时不给假入口）。
     */
    private suspend fun resolveEpisodeList(detail: MediaDetail?) {
        val seriesId = detail?.seriesId
        val seasonIndex = detail?.seasonIndex
        if (!ownsPlaybackSession() || detail?.type != "Episode" || seriesId == null || seasonIndex == null) return
        val previousRows = _state.value.episodes
        val seasons = (media.seasons(seriesId) as? NovumResult.Success)?.value ?: return
        currentCoroutineContext().ensureActive()
        if (!ownsPlaybackSession()) return
        val season = seasons.firstOrNull { it.index == seasonIndex } ?: return
        val episodes = (
            media.episodes(seriesId = seriesId, seasonId = season.id) as? NovumResult.Success
            )?.value ?: return
        currentCoroutineContext().ensureActive()
        if (!ownsPlaybackSession()) return
        val position = episodes.indexOfFirst { it.id == detail.id }
        if (position < 0) return
        // 分集列表单独加载，和记忆一起交给界面，避免版本弹窗先聚焦首行再跳走。
        val rememberedVersions = buildMap {
            if (!observedSettings.filterNotNull().first().versionStrategy.equals(ASK_STRATEGY, true)) return@buildMap
            for (episode in episodes) {
                if (episode.id == itemId || episode.versions.size < 2) continue
                rememberedEpisodeVersion(episode)?.let { put(episode.id, it) }
            }
        }
        currentCoroutineContext().ensureActive()
        if (!ownsPlaybackSession()) return
        _state.update { current ->
            // 整页重载期间旧列表仍可操作。保留请求发出后手动补齐的版本与首焦，
            // 分集标题、进度和顺序仍采用新列表，已不在这一季的条目不会被补回。
            val updated = if (current.episodes === previousRows) emptyMap() else current.episodes.associateBy { it.id }
            val merged = if (updated.isEmpty()) episodes else episodes.map { row ->
                val versions = updated[row.id]?.versions.orEmpty()
                if (row.versions.isEmpty() && versions.isNotEmpty()) row.copy(versions = versions) else row
            }
            current.copy(
                nextEpisodeId = episodes.getOrNull(position + 1)?.id,
                episodes = merged,
                rememberedEpisodeVersions = if (updated.isEmpty()) rememberedVersions else buildMap {
                    putAll(rememberedVersions)
                    for (row in merged) {
                        val saved = current.rememberedEpisodeVersions[row.id] ?: continue
                        if (row.versions.any { it.sourceId == saved }) put(row.id, saved)
                    }
                },
                currentEpisodeId = detail.id,
            )
        }
    }

    private suspend fun rememberedEpisodeVersion(episode: Episode): String? {
        val saved = runCatchingSuspend { playbackPrefs.get(episode.id, owner = markerOwner) }.getOrNull()?.mediaSourceId ?: return null
        return saved.takeIf { id -> episode.versions.any { it.sourceId == id } }
    }

    private fun cancelEpisodeVersionRequest() {
        val old = episodeVersionRequest
        episodeVersionRequest = null
        old?.result?.cancel()
    }

    /** UHDNOW 分集列表不带版本，仅在手动换集时补取目标集。查询失败仍允许正常换集。 */
    @androidx.annotation.MainThread
    internal suspend fun loadEpisodeVersionChoice(episodeId: String): EpisodeVersionChoice? {
        currentCoroutineContext().ensureActive()
        val state = _state.value
        if (stopped || !ownsPlaybackSession() || isExternalCast || episodeId == itemId || state.currentEpisodeId != itemId) return null
        val episode = state.episodes.firstOrNull { it.id == episodeId } ?: return null
        if (episodeVersionRequest?.id != episodeId) cancelEpisodeVersionRequest()
        if (episode.versions.isNotEmpty()) return EpisodeVersionChoice(episode, state.rememberedEpisodeVersions[episodeId])

        val request = episodeVersionRequest ?: EpisodeVersionRequest(episodeId, viewModelScope.async {
            if (!ownsPlaybackSession()) throw CancellationException("Playback session changed")
            val versions = runCatchingSuspend { media.episodeVersions(episodeId).valueOrNull() }
                .onFailure { logger.w(TAG, "分集版本读取失败", it) }.getOrNull().orEmpty()
            ensureActive()
            if (!ownsPlaybackSession()) throw CancellationException("Playback session changed")
            val loaded = episode.copy(versions = versions)
            EpisodeVersionChoice(loaded, if (versions.size > 1) rememberedEpisodeVersion(loaded) else null)
        }).also { episodeVersionRequest = it }
        request.waiters++
        try {
            val choice = request.result.await()
            currentCoroutineContext().ensureActive()
            if (stopped || !ownsPlaybackSession() || episodeVersionRequest !== request) return null
            val latest = _state.value
            val row = latest.episodes.firstOrNull { it.id == episodeId } ?: return null
            if (row.versions.isNotEmpty()) return EpisodeVersionChoice(row, latest.rememberedEpisodeVersions[episodeId])
            if (choice.episode.versions.isEmpty()) return EpisodeVersionChoice(row, null)
            val loaded = row.copy(versions = choice.episode.versions)
            _state.update {
                val saved = choice.rememberedSourceId
                it.copy(
                    episodes = it.episodes.map { entry -> if (entry.id == episodeId) loaded else entry },
                    rememberedEpisodeVersions = if (saved == null) it.rememberedEpisodeVersions - episodeId
                        else it.rememberedEpisodeVersions + (episodeId to saved),
                )
            }
            return EpisodeVersionChoice(loaded, choice.rememberedSourceId)
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive() // 调用页面被取消时继续传播取消信号。
            return null
        } finally {
            request.waiters--
            if (request.waiters == 0 && episodeVersionRequest === request) cancelEpisodeVersionRequest()
        }
    }

    /** 仅从换集版本列表的确认动作调用。自动连播和房间导航都不经过此处。 */
    internal fun rememberEpisodeVersion(episodeId: String, sourceId: String) {
        if (stopped || !ownsPlaybackSession() || isExternalCast || episodeId == itemId || sourceId.isBlank()) return
        val episode = _state.value.episodes.firstOrNull { it.id == episodeId } ?: return
        if (episode.versions.none { it.sourceId == sourceId }) return
        _state.update { it.copy(rememberedEpisodeVersions = it.rememberedEpisodeVersions + (episodeId to sourceId)) }
        persistManualSelection { playbackPrefs.update(itemId = episodeId, mediaSourceId = sourceId, owner = markerOwner) }
    }

    /**
     * 切换音频直通并用新 DeviceProfile 重新请求播放计划。
     *
     * 路径：写设置 → 重新请求 PlaybackInfo → 界面按新计划从 [resumeAtMs] 续播。
     * UI 按新直通设置重建播放器，让 AudioSink 的构造能力与新计划一致。
     *
     * @param enabled 是否开启直通。
     * @param resumeAtMs 切换前的播放位置，重载后从此处继续。
     */
    fun setAudioPassthrough(enabled: Boolean, resumeAtMs: Long, currentPositionMs: (() -> Long?)? = null) {
        if (stopped || !ownsPlaybackSession() || _state.value.changingStream) return
        val request = ++playbackRequestRevision
        audioPassthroughAdopted = true
        _state.update { it.copy(
            audioPassthrough = enabled,
            playbackSettings = it.playbackSettings.copy(audioPassthrough = enabled),
        ) }
        appScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            // 写失败不阻塞重载（设置落盘异常不应让页面崩掉），但要留痕
            runCatchingSuspend { settings.update { it.copy(audioPassthrough = enabled) } }
                .onFailure { logger.w(TAG, "音频直通设置写入失败", it) }
            if (stopped || !viewModelScope.isActive || !ownsPlaybackSession() || request != playbackRequestRevision) return@launch
            val previous = _state.value.data
            if (previous == null) load(startOverrideMs = resumeAtMs)
            else retryPlayback(resumeAtMs, previous, currentPositionMs = currentPositionMs)
        }
    }

    /**
     * 播放中切换当前条目的媒体版本。
     *
     * 版本属于当前 item（剧集场景下是具体分集），因此沿用当前播放会话的
     * 位置并重新取计划；轨道记忆由新版本中的实际轨道元数据重新匹配。
     */
    fun selectMediaVersion(
        sourceId: String,
        positionMs: Long,
        activePlan: PlaybackPlan? = null,
        rememberSelection: Boolean = true,
        currentPositionMs: (() -> Long?)? = null,
    ) {
        if (isExternalCast || !ownsPlaybackSession()) return
        val previous = activePlan ?: _state.value.data ?: return
        // Cancelling automatic recovery would leave a failed stream behind if the version switch fails.
        if (sourceId.isBlank() || sourceId == previous.mediaSourceId || _state.value.changingStream) return
        val position = positionMs.coerceAtLeast(0L)
        replan(versionSwitching = true) {
            val result = playback.plan(itemId = itemId, startPositionMs = position, mediaSourceId = sourceId)
            currentCoroutineContext().ensureActive()
            if (!ownsPlaybackSession()) return@replan
            when (result) {
                is NovumResult.Success -> {
                    // Local playback can continue or seek while the request is in flight. A party
                    // supplies its own room position and never samples the outgoing local clock.
                    val resumeAt = currentPositionMs?.invoke()?.coerceAtLeast(0L) ?: position
                    val next = if (resumeAt == position) result.value else result.value.copy(startPositionMs = resumeAt)
                    val resolvedId = next.mediaSourceId ?: sourceId
                    requestedMediaSourceId = resolvedId
                    method = next.method
                    playSessionId = next.playSessionId
                    planFileName = next.fileName
                    val previousPrefs = _state.value.rememberedPrefs
                    val prefs = if (rememberSelection) {
                        (previousPrefs ?: ItemPlaybackPrefsStore.ItemPrefs(itemId)).copy(mediaSourceId = resolvedId)
                    } else previousPrefs
                    _state.update { it.copy(
                        plan = UiState.Success(next), subtitle = next.method.label(appContext),
                        versionSwitching = false,
                        playbackAttempt = it.playbackAttempt + 1, rememberedPrefs = prefs,
                    ) }
                    startDanmu(next.fileName, prefs?.danmuEpisodeId)
                    if (previous.playSessionId != next.playSessionId) {
                        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
                            reporter.reportStopped(itemId, resumeAt, previous.method, previous.playSessionId)
                        }
                    }
                    if (rememberSelection) persistManualSelection {
                        playbackPrefs.update(itemId = itemId, mediaSourceId = resolvedId, owner = markerOwner)
                    }
                }
                is NovumResult.Failure -> _state.update {
                    it.copy(versionSwitching = false, versionSwitchError = result.error,
                        versionSwitchFailureCount = it.versionSwitchFailureCount + 1)
                }
            }
        }
    }

    /** Keep Stage mounted during automatic recovery so its retry budget and controls survive. */
    fun retryNextLine(positionMs: Long, activePlan: PlaybackPlan? = null) =
        retryPlayback(positionMs, activePlan, excludeCurrentLine = true)

    /** 新线路尚未返回时直接更新起播位置，无需另发请求或等待新播放器可跳转。 */
    internal fun seekDuringLineRetry(targetMs: Long): Boolean {
        _state.update {
            if (it.lineRetryPositionMs == null) return false
            it.copy(lineRetryPositionMs = targetMs.coerceAtLeast(0L))
        }
        return true
    }

    fun retryPlayback(
        positionMs: Long,
        activePlan: PlaybackPlan? = null,
        showLoading: Boolean = false,
        excludeCurrentLine: Boolean = false,
        currentPositionMs: (() -> Long?)? = null,
    ) {
        if (isExternalCast) return load(positionMs)
        val previous = activePlan ?: _state.value.data ?: return
        val sourceId = previous.mediaSourceId ?: requestedMediaSourceId
        // 切换输出设置时原片可以继续播放或跳转，保存设置和取计划都可能有延迟。
        val position = (currentPositionMs?.invoke() ?: positionMs).coerceAtLeast(0L)
        replan(lineRetryPositionMs = position.takeIf { excludeCurrentLine }) {
            if (showLoading) _state.update { it.copy(plan = UiState.Loading) }
            val result = playback.plan(
                itemId = itemId, startPositionMs = position, mediaSourceId = sourceId,
                excludeLine = if (excludeCurrentLine) previous.lineBaseUrl else null,
            )
            currentCoroutineContext().ensureActive()
            if (!ownsPlaybackSession()) return@replan
            when (result) {
                is NovumResult.Success -> {
                    requestedMediaSourceId = result.value.mediaSourceId ?: sourceId
                    // 新线路可能首次提供总时长。对起播位置和旧会话上报使用同一上限。
                    val target = _state.value.lineRetryPositionMs ?: currentPositionMs?.invoke()?.coerceAtLeast(0L) ?: position
                    val duration = result.value.durationMs?.takeIf { it > 0L }
                    val resumeAt = if (duration == null) target else minOf(target, duration)
                    val next = if (resumeAt == position) result.value else result.value.copy(startPositionMs = resumeAt)
                    method = next.method
                    playSessionId = next.playSessionId
                    _state.update { it.copy(
                        plan = UiState.Success(next), subtitle = next.method.label(appContext),
                        playbackAttempt = it.playbackAttempt + 1, lineRetryPositionMs = null,
                    ) }
                    if (previous.playSessionId != next.playSessionId) {
                        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
                            reporter.reportStopped(itemId, resumeAt, previous.method, previous.playSessionId)
                        }
                    }
                }
                is NovumResult.Failure -> _state.update { it.copy(plan = UiState.Error(result.error), lineRetryPositionMs = null) }
            }
        }
    }

    /** Persist only playback settings exposed in the local playback drawer. */
    fun setPlaybackSettings(
        next: AppSettings,
        positionMs: Long,
        activePlan: PlaybackPlan?,
        currentPositionMs: (() -> Long?)? = null,
    ) {
        // The settings observer may publish the saved value before update() resumes. Capture
        // the active stream's policy now so that observation cannot hide a required reload.
        val previous = _state.value.playbackSettings
        val bufferChanged = previous.parallelBuffering != next.parallelBuffering
        val skipChanged = previous.autoSkipMarkers != next.autoSkipMarkers
        if (!bufferChanged && !skipChanged) return
        val request = playbackRequestRevision
        appScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            val saved = runCatchingSuspend {
                settings.update { current -> current.copy(
                    parallelBuffering = if (bufferChanged) next.parallelBuffering else current.parallelBuffering,
                    autoSkipMarkers = if (skipChanged) next.autoSkipMarkers else current.autoSkipMarkers,
                ) }
                settings.settings.first()
            }.getOrElse {
                logger.w(TAG, "播放设置写入失败", it)
                return@launch
            }
            if (stopped || !viewModelScope.isActive || !ownsPlaybackSession()) return@launch
            _state.update { it.copy(playbackSettings = it.playbackSettings.copy(
                parallelBuffering = saved.parallelBuffering,
                autoSkipMarkers = saved.autoSkipMarkers,
            )) }
            if (bufferChanged && previous.parallelBuffering != saved.parallelBuffering &&
                request == playbackRequestRevision && !_state.value.changingStream &&
                (activePlan == null || activePlan === _state.value.data)
            ) retryPlayback(positionMs, activePlan, currentPositionMs = currentPositionMs)
        }
    }

    /**
     * 上报开始播放。
     *
     * @param positionMs 真实起播位置：续播、跳过片头都可能不是 0，
     *   写死 0 会把服务端「继续观看」进度先打回开头。
     */
    fun onStarted(positionMs: Long) {
        if (stopped || isExternalCast) return
        val eventMethod = method
        val eventSessionId = playSessionId
        // Register the write before returning to Compose/navigation. The data-layer
        // barrier then orders it with progress, final stop and subsequent media reads.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportStarted(itemId, positionMs, eventMethod, eventSessionId) }
    }

    /**
     * 上报播放进度。
     *
     * @param positionMs 当前位置。
     */
    fun onProgress(positionMs: Long, isPaused: Boolean = false, activePlan: PlaybackPlan? = null) {
        // The outgoing Compose screen may stay alive for a navigation animation.
        // A late timer/seek/pause callback must never overwrite its final stop.
        if (stopped || isExternalCast || _state.value.lineRetryPositionMs != null) return
        // A version or line switch can retire the old session before Compose replaces
        // its MediaItem. The item tag is the exact plan passed to preparePlayback.
        if (activePlan != null && activePlan !== _state.value.data) return
        val eventMethod = activePlan?.method ?: method
        val eventSessionId = if (activePlan != null) activePlan.playSessionId else playSessionId
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            reporter.reportState(itemId, positionMs, eventMethod, eventSessionId, isPaused)
        }
    }

    // Casting can cover a local destination without removing its ViewModel. Its old
    // server session has ended, so never prepare that plan again on the way back.
    internal fun onScreenDetached(positionMs: Long, playWhenReady: Boolean) {
        if (stopped || isExternalCast) return
        onStopped(positionMs)
        returnPositionMs = positionMs.coerceAtLeast(0L)
        resumeWhenReady = playWhenReady
        _state.update { it.copy(plan = UiState.Loading, versionSwitching = false, versionSwitchError = null) }
    }

    internal fun onScreenAttached() {
        if (!stopped || returnPositionMs == null) return
        stopped = false
        load()
    }

    // A late plan response would stop the old session at the earlier switch position,
    // overwriting the terminal position while the outgoing screen is still composed.
    private fun endSession(): Boolean {
        if (stopped || isExternalCast) return false
        stopped = true
        planJob?.cancel()
        episodeListJob?.cancel()
        cancelEpisodeVersionRequest()
        seriesDecorationJob?.cancel()
        clearDanmu()
        _state.update { it.copy(lineRetryPositionMs = null, versionSwitching = false) }
        return true
    }

    /**
     * 上报停止播放。
     *
     * 换集/退出的同一帧内播放页就会被替换或销毁，`viewModelScope` 随之取消——
     * 挂在它上面的请求会在 `withContext(io)` 边界被中断，服务端收不到本集结束
     * 位置（该集永远停在"看到一半"，继续观看/NextUp 不前进）。因此停止上报走
     * 进程级 [appScope]：页面没了请求也要送达。
     *
     * @param positionMs 退出位置（片尾附近由界面传完整时长，见 PlayerScreen）。
     */
    fun onStopped(positionMs: Long) {
        if (!endSession()) return
        // appScope 在 IO 线程执行前可能已经重取计划；事件属于调用瞬间的会话。
        val eventMethod = method
        val eventSessionId = playSessionId
        appScope.launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportStopped(itemId, positionMs, eventMethod, eventSessionId) }
    }

    /** A player end callback is distinct from a user leaving or changing episodes. */
    fun onFinished(positionMs: Long) {
        if (!endSession()) return
        val eventMethod = method
        val eventSessionId = playSessionId
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            reporter.reportFinished(itemId, positionMs, eventMethod, eventSessionId)
        }
    }
}

/** 弹幕偏移上限（±1 小时，协议口径）。 */
internal const val DANMU_OFFSET_LIMIT_MS = 3_600_000L

/** 日志标签（偏好/记忆写入失败留痕）。 */
private const val TAG = "PlayerVM"

/** 播放方式的中文描述（资源化，与其它文案同一出处）。 */
private fun PlayMethod.label(context: Context): String = when (this) {
    PlayMethod.DirectPlay -> context.getString(R.string.play_method_direct_play)
    PlayMethod.DirectStream -> context.getString(R.string.play_method_direct_stream)
}
