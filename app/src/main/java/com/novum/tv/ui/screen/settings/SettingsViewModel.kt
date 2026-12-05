package com.novum.tv.ui.screen.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.common.feedback.ToastSink
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.data.settings.STREAMING_BITRATE_STEPS
import com.novum.tv.data.settings.SEEK_STEP_STEPS
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.homeHeroSourceIdFor
import com.novum.tv.model.DanmuArea
import com.novum.tv.model.MediaLibrary
import com.novum.tv.update.AppUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 片头时长可选档位（秒）。 */
internal val SKIP_INTRO_STEPS = listOf(30, 60, 90, 120)

/** 「界面大小」可选档位（0.85 = 更紧凑，1.5 = 大画布电视恢复设计尺寸）。 */
internal val UI_SCALE_STEPS = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f)

/**
 * 字幕字号档位 → 文案资源。Toast 与行内值共用，保证两处说法一致。
 */
internal fun Int.labelRes(): Int = when (this) {
    1 -> R.string.subtitle_size_small
    3 -> R.string.subtitle_size_large
    4 -> R.string.subtitle_size_xlarge
    else -> R.string.subtitle_size_medium
}

/** 设置状态、持久化更新与退出登录；读取失败可通过 [reload] 重新订阅。 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val authRepository: AuthRepository,
    private val sessionHolder: SessionHolder,
    private val toast: ToastSink,
    private val logger: NovumLogger,
    @ApplicationContext private val appContext: Context,
    private val appUpdater: AppUpdater = AppUpdater(appContext),
    private val mediaRepository: MediaRepository? = null,
) : ViewModel() {

    val updateState = appUpdater.state
    fun checkForUpdate() = appUpdater.check()
    fun downloadUpdate() = appUpdater.download()
    fun cancelUpdateDownload() = appUpdater.cancelDownload()

    private val _homeHeroSources = MutableStateFlow<UiState<List<MediaLibrary>>>(UiState.Loading)
    val homeHeroSources = _homeHeroSources.asStateFlow()
    private var homeHeroSourcesJob: Job? = null
    private var homeHeroSourcesOwner: SessionSnapshot? = null

    fun loadHomeHeroSources(retry: Boolean = false) {
        val owner = sessionHolder.capture()
        if (homeHeroSourcesOwner !== owner) {
            homeHeroSourcesJob?.cancel()
            homeHeroSourcesJob = null
            homeHeroSourcesOwner = owner
            _homeHeroSources.value = UiState.Loading
        }
        if (homeHeroSourcesJob?.isActive == true ||
            (!retry && _homeHeroSources.value is UiState.Success)
        ) return
        _homeHeroSources.value = UiState.Loading
        homeHeroSourcesJob = viewModelScope.launch {
            val result = runCatchingSuspend { mediaRepository?.libraries() }
            if (sessionHolder.capture() !== owner) return@launch
            result.onSuccess { response ->
                when (response) {
                    is NovumResult.Success -> {
                        val libraries = response.value.filter {
                            it.kind == "movies" || it.kind == "tvshows" ||
                                it.kind.isNullOrBlank() || it.kind == "mixed" || it.isRecentUpdatesSource
                        }
                        _homeHeroSources.value = UiState.Success(libraries)
                    }
                    is NovumResult.Failure ->
                        _homeHeroSources.value = UiState.Error(response.error)
                    null -> _homeHeroSources.value = UiState.Success(emptyList())
                }
            }.onFailure { _homeHeroSources.value = UiState.Error(NovumError.Unknown(it)) }
        }
    }

    fun homeHeroSourceId(settings: AppSettings): String =
        settings.homeHeroSourceIdFor(sessionHolder.playbackPrefsNamespace()).orEmpty()

    fun setHomeHeroSource(sourceId: String) {
        val owner = sessionHolder.capture()
        val accountKey = owner.playbackPrefsNamespace() ?: return
        update {
            if (sessionHolder.capture() !== owner) it else it.copy(
                homeHeroSourceId = sourceId,
                homeHeroSourceAccountKey = if (sourceId.isBlank()) "" else accountKey,
            )
        }
    }

    fun setHomeHeroIncludeWatched(enabled: Boolean) {
        update { it.copy(homeHeroIncludeWatched = enabled) }
    }

    private val reloadTrigger = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

    /**
     * 设置页状态。
     *
     * 采用 `WhileSubscribed(5s)`：页面退到后台 5 秒后停止订阅，
     * 避免 TV 待机时仍在监听磁盘。
     */
    val uiState: StateFlow<UiState<AppSettings>> = reloadTrigger
        .flatMapLatest {
            settingsRepository.settings
                .map<AppSettings, UiState<AppSettings>> { UiState.Success(it) }
                .catch { throwable -> emit(UiState.Error(NovumError.Unknown(throwable))) }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading,
        )

    private val _sessionLabel = MutableStateFlow(sessionHolder.userName)
    val sessionLabel: StateFlow<String> = _sessionLabel.asStateFlow()

    private val _loggingOut = MutableStateFlow(false)
    val loggingOut: StateFlow<Boolean> = _loggingOut.asStateFlow()

    /** 重新订阅设置流；用于错误态的「重试」。 */
    fun reload() {
        reloadTrigger.tryEmit(Unit)
    }

    /** 切换「优先直连播放」。 */
    fun setPreferDirect(enabled: Boolean) {
        update { it.copy(preferDirect = enabled, playbackMode = if (enabled) PlaybackMode.LocalDirect else PlaybackMode.Auto) }
        toastPref(R.string.settings_prefer_direct, enabled)
    }

    fun setPlaybackMode(mode: PlaybackMode) {
        update { it.copy(playbackMode = mode, preferDirect = mode != PlaybackMode.ForceTranscode) }
    }

    fun setPlayerEngine(engine: PlayerEngineType) {
        update { it.copy(playerEngine = engine) }
    }

    fun setMaxStreamingBitrateLevel(level: Int) {
        update { it.copy(maxStreamingBitrate = STREAMING_BITRATE_STEPS[level.coerceIn(0, STREAMING_BITRATE_STEPS.lastIndex)]) }
    }

    fun setFrameRateMatching(enabled: Boolean) {
        update { it.copy(frameRateMatching = enabled) }
    }

    fun setMpvHighQuality(enabled: Boolean) {
        update { it.copy(mpvHighQuality = enabled) }
    }

    fun setParallelBuffering(enabled: Boolean) {
        update { it.copy(parallelBuffering = enabled) }
    }

    fun setMpvDecodeMode(mode: MpvDecodeMode) {
        update { it.copy(mpvDecodeMode = mode) }
    }

    fun setMpvVideoOutput(output: com.novum.tv.data.settings.MpvVideoOutput) {
        update { it.copy(mpvVideoOutput = output) }
    }

    /** 切换「音频直通」。 */
    fun setAudioPassthrough(enabled: Boolean) {
        update { it.copy(audioPassthrough = enabled) }
        toastPref(R.string.settings_audio_passthrough, enabled)
    }

    /** 字幕语言偏好，下一次起播生效。 */
    fun setSubtitleLanguage(language: String) {
        update { it.copy(subtitleLanguage = language) }
    }

    /** 音轨语言偏好。 */
    fun setAudioLanguage(language: String) {
        update { it.copy(audioLanguage = language) }
    }

    /** 版本画质策略（highest/fhd/空=跟随默认）。 */
    fun setVersionStrategy(strategy: String) {
        update { it.copy(versionStrategy = strategy) }
    }

    fun setSubtitleEnabled(enabled: Boolean) {
        update { it.copy(subtitleEnabledByDefault = enabled) }
        toastPref(R.string.settings_subtitle_default, enabled)
    }

    /** 未标记片头时，是否使用固定时长作为自动跳过片头的后备规则。 */
    fun setSkipIntro(enabled: Boolean) {
        update { it.copy(skipIntro = enabled) }
        toastPref(R.string.settings_skip_intro, enabled)
    }

    fun setAutoSkipIntro(enabled: Boolean) {
        update { it.copy(autoSkipIntro = enabled) }
    }

    fun setAutoSkipOutro(enabled: Boolean) {
        update { it.copy(autoSkipOutro = enabled) }
    }

    /** 自动连播开关：默认开启，片尾倒计时 10 秒，任意键取消。 */
    fun setAutoPlayNext(enabled: Boolean) {
        update { it.copy(autoPlayNext = enabled) }
        toastPref(R.string.settings_autoplay_next, enabled)
    }

    /** 界面传入绝对档位，避免持久化回写延迟导致连续按键丢步。 */
    fun setUiScaleLevel(level: Int) {
        val next = UI_SCALE_STEPS[level.coerceIn(0, UI_SCALE_STEPS.lastIndex)]
        update { it.copy(uiScale = next) }
    }

    /** 字幕字号档位（0 起，对应 subtitleSize 1–4）。 */
    fun setSubtitleSizeLevel(level: Int) {
        val next = (level + 1).coerceIn(MIN_SUBTITLE_SIZE, MAX_SUBTITLE_SIZE)
        update { it.copy(subtitleSize = next) }
    }

    /** 字幕粗细：0=细，1=标准，2=粗。 */
    fun setSubtitleWeightLevel(level: Int) {
        update { it.copy(subtitleWeight = level.coerceIn(0, 2)) }
    }

    /** 片头时长档位（0 起，对应 SKIP_INTRO_STEPS）。 */
    fun setSkipIntroSecondsLevel(level: Int) {
        val next = SKIP_INTRO_STEPS[level.coerceIn(0, SKIP_INTRO_STEPS.lastIndex)]
        update { it.copy(skipIntroSeconds = next) }
    }

    /** 设置遥控器快进/快退的单次步长；长按加速档按三倍计算。 */
    fun setSeekStepSecondsLevel(level: Int) {
        val next = SEEK_STEP_STEPS[level.coerceIn(0, SEEK_STEP_STEPS.lastIndex)]
        update { it.copy(seekStepSeconds = next) }
    }

    /** 弹幕显示区域档位：0=仅顶部，1=上半屏，2=全屏。 */
    fun setDanmuAreaLevel(level: Int) {
        val area = DanmuArea.entries[level.coerceIn(0, DanmuArea.entries.lastIndex)]
        update { it.copy(danmuArea = area) }
    }

    /** 弹幕字号档位（0 起，对应 danmuSize 1–3）。 */
    fun setDanmuSizeLevel(level: Int) {
        update { it.copy(danmuSize = (level + 1).coerceIn(1, 3)) }
    }

    /** 弹幕速度档位（0 起，对应 danmuSpeed 1–3）。 */
    fun setDanmuSpeedLevel(level: Int) {
        update { it.copy(danmuSpeed = (level + 1).coerceIn(1, 3)) }
    }

    /** 弹幕透明度档位（0 起，对应 10%–100%）。 */
    fun setDanmuOpacityLevel(level: Int) {
        update { it.copy(danmuOpacity = ((level + 1).coerceIn(1, 10)) / 10f) }
    }

    /** 弹幕密度档位（0 起，对应 10%–100%）。 */
    fun setDanmuDensityLevel(level: Int) {
        update { it.copy(danmuDensity = ((level + 1).coerceIn(1, 10)) / 10f) }
    }

    /** 弹幕开关（UHDNOW 原生能力；播放抽屉的即时调节也写回同一存储）。 */
    fun setDanmuEnabled(enabled: Boolean) {
        update { it.copy(danmuEnabled = enabled) }
        toastPref(R.string.danmu_enabled, enabled)
    }

    /**
     * 退出登录：只有本地会话真正清除后才导航回登录页。
     *
     * 清理失败却跳走会让用户以为已退出，下次启动又用磁盘上的旧 token 自动登录。
     *
     * @param onDone 会话清理成功后的导航回调。
     */
    fun logout(onDone: () -> Unit) {
        if (_loggingOut.value) return
        _loggingOut.value = true
        viewModelScope.launch {
            val result = runCatchingSuspend { authRepository.logout() }
            _loggingOut.value = false
            result.onFailure {
                logger.w(TAG, "退出登录清理失败", it)
                toast.show(appContext.getString(R.string.settings_logout_failed))
            }.onSuccess { onDone() }
        }
    }

    /** 统一的写回入口：所有设置变更都走 DataStore 事务。 */
    private fun update(
        transform: (AppSettings) -> AppSettings,
    ) {
        viewModelScope.launch {
            runCatchingSuspend { settingsRepository.update(transform) }
                .onFailure { logger.w(TAG, "设置写入失败", it) }
        }
    }

    /** 开关类设置的 Toast：文案行内标签 + 开/关状态。 */
    private fun toastPref(labelRes: Int, enabled: Boolean) {
        val template = if (enabled) R.string.toast_pref_on else R.string.toast_pref_off
        toast.show(appContext.getString(template, appContext.getString(labelRes)))
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val MIN_SUBTITLE_SIZE = 1
        const val MAX_SUBTITLE_SIZE = 4

        /** 退出登录日志标签。 */
        const val TAG = "SettingsVM"

        // 片头时长档位见文件顶部的 SKIP_INTRO_STEPS（界面档位条也要用）
    }
}
