package com.novum.tv.ui.screen.settings

import androidx.activity.compose.BackHandler
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import coil3.SingletonImageLoader
import com.novum.tv.BuildConfig
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SEEK_STEP_STEPS
import com.novum.tv.model.DanmuArea
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.currentLine
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.LineOption
import com.novum.tv.ui.component.NovumLinePickerDialog
import com.novum.tv.ui.component.NovumOptionListDialog
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.update.installedAppArchitecture
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 分类入口；旧 Data 分区迁移到 About。 */
enum class SettingsSection(val labelRes: Int) {
    Account(R.string.settings_group_account),
    Appearance(R.string.settings_group_appearance),
    Playback(R.string.settings_group_playback),
    Subtitle(R.string.settings_group_subtitle),
    Network(R.string.settings_group_network),
    Team(R.string.uhd_team_title),
    About(R.string.settings_group_about),
}

/** 分类列表进入详情；Back 回到原入口，分类首页 Back 返回上页。 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
    linePickerViewModel: LinePickerViewModel = hiltViewModel(),
) {
    val state: UiState<AppSettings> by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionLabel by viewModel.sessionLabel.collectAsStateWithLifecycle()
    val loggingOut by viewModel.loggingOut.collectAsStateWithLifecycle()
    val toast = LocalNovumToast.current
    val lineSaveError = stringResource(R.string.error_unknown)

    // 播放线路选择弹窗。
    var linePickerOpen by rememberSaveable { mutableStateOf(false) }
    var pendingCleartextLine by remember { mutableStateOf<LineOption?>(null) }
    val pickerState by linePickerViewModel.pickerState.collectAsStateWithLifecycle()
    val pinnedLine by linePickerViewModel.pinned.collectAsStateWithLifecycle()

    var selected by rememberSaveable { mutableStateOf(SettingsSection.Account.name) }
    val selectedSection = SettingsSection.entries.firstOrNull { it.name == selected }
        ?.takeUnless { it == SettingsSection.Team && !viewModel.nativeFeaturesAvailable }
        ?: SettingsSection.Account
    val sectionFocusers = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val detailFocus = remember { FocusRequester() }
    var contentHasFocus by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(selectedSection) {
        if (selectedSection == SettingsSection.Network && viewModel.supportsLinePicker) linePickerViewModel.ensureLoaded()
    }
    val currentLine = pickerState.currentLine(pinnedLine)
    val currentLineName = currentLine?.value?.displayName?.takeIf { it.isNotBlank() }
        ?: pinnedLine.displayLabel.takeIf { it.isNotBlank() }
        ?: currentLine?.let { stringResource(R.string.line_picker_unnamed, it.index + 1) }
        ?: if (pinnedLine.isPinned) stringResource(R.string.settings_playback_line_current) else ""
    BackHandler {
        if (contentHasFocus) {
            val requester = sectionFocusers.getValue(selectedSection)
            if (!runCatching { requester.requestFocus() }.getOrDefault(false)) {
                focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left)
            }
        } else onBack()
    }

    NovumContentScaffold(modifier = modifier) {
        if (linePickerOpen) {
            NovumLinePickerDialog(
                lines = pickerState.lines,
                pinnedUrl = pinnedLine.url.takeIf { it.isNotBlank() },
                currentUrl = pickerState.currentUrl,
                onSelectLine = { option ->
                    if (option?.cleartextNeedsConfirmation == true) {
                        pendingCleartextLine = option
                    } else {
                        linePickerViewModel.select(option, onFailure = { toast.show(lineSaveError) })
                        linePickerOpen = false
                    }
                },
                loading = pickerState.lines == null && !pickerState.failed,
                failed = pickerState.failed,
                onRetry = linePickerViewModel::refresh,
                onDismiss = { linePickerOpen = false },
            )
        }
        pendingCleartextLine?.let { option ->
            NovumConfirmDialog(
                title = stringResource(R.string.line_picker_cleartext_title),
                message = stringResource(R.string.line_picker_cleartext_message, option.displayName),
                confirmText = stringResource(R.string.line_picker_cleartext_confirm),
                cancelText = stringResource(R.string.line_picker_cleartext_cancel),
                onConfirm = {
                    linePickerViewModel.select(
                        option,
                        cleartextConfirmed = true,
                        onFailure = { toast.show(lineSaveError) },
                    )
                    pendingCleartextLine = null
                    linePickerOpen = false
                },
                onCancel = { pendingCleartextLine = null },
            )
        }
        when (val current = state) {
            UiState.Loading -> {
                NovumStateView(state = UiState.Loading, onRetry = {})
            }

            is UiState.Empty -> {
                NovumStateView(state = current, onRetry = {})
            }

            is UiState.Error -> {
                NovumStateView(state = current, onRetry = viewModel::reload, onReturn = onBack)
            }

            is UiState.Success -> {
                Row(
                    Modifier.align(Alignment.TopCenter).widthIn(max = 1200.dp).fillMaxWidth().fillMaxHeight(),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                ) {
                    SettingsCategoryHub(
                        nativeFeaturesAvailable = viewModel.nativeFeaturesAvailable,
                        selectedSection = selectedSection,
                        sectionFocusers = sectionFocusers,
                        onSectionFocused = { selected = it.name },
                        contentFocus = detailFocus,
                        modifier = Modifier.fillMaxWidth(0.32f),
                    )
                    Box(
                        Modifier.weight(1f).fillMaxHeight().focusRequester(detailFocus)
                            .onFocusChanged { contentHasFocus = it.hasFocus }
                            .onKeyEvent { event ->
                                // Let the focused preference handle Left first
                                // (steppers and text cursors), then leave the
                                // right pane for its selected category. A focus
                                // exit hook would also override explicit focus
                                // requests to a different sidebar category.
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                                    runCatching { sectionFocusers.getValue(selectedSection).requestFocus() }
                                        .getOrDefault(false)
                                } else false
                            }.focusGroup(),
                    ) {
                        CompositionLocalProvider(LocalNovumTabNavigation provides null) {
                        key(selectedSection) {
                            SectionContent(
                                section = selectedSection, settings = current.data, viewModel = viewModel,
                                sessionLabel = sessionLabel, loggingOut = loggingOut, onLoggedOut = onLoggedOut,
                                pinnedLineLabel = currentLineName,
                                onOpenLinePicker = { linePickerViewModel.refresh(); linePickerOpen = true },
                                contentHasFocus = contentHasFocus,
                            )
                        }
                        }
                    }
                }
            }
        }
    }
}

/** 偏好浮层种类（字幕/音轨共用浮层结构；画质独立选项）。 */
private enum class LangPrefKind { Subtitle, Audio, Quality }

/** 偏好选项：资源标签与持久化值。 */
private data class PrefOption(val value: String, val labelRes: Int)

/**
 * 首选字幕语言选项，值遵循 Emby Language。
 * 默认使用服务端默认轨道；zhdual 没有 ISO 码，播放侧按轨道标题匹配。
 */
private val SUBTITLE_LANG_OPTIONS = listOf(
    PrefOption("", R.string.settings_option_default),
    PrefOption("chi", R.string.settings_option_zh_cn),
    PrefOption("zht", R.string.settings_option_zh_tw),
    PrefOption("zhdual", R.string.settings_option_zh_dual),
    PrefOption("eng", R.string.settings_option_english),
    PrefOption("jpn", R.string.settings_option_japanese),
    PrefOption("kor", R.string.settings_option_korean),
)

/** 首选音频语言选项（无双语项——音频不存在「中英双语」轨型）。 */
private val AUDIO_LANG_OPTIONS = listOf(
    PrefOption("", R.string.settings_option_default),
    PrefOption("chi", R.string.settings_option_zh_cn),
    PrefOption("zht", R.string.settings_option_zh_tw),
    PrefOption("eng", R.string.settings_option_english),
    PrefOption("jpn", R.string.settings_option_japanese),
    PrefOption("kor", R.string.settings_option_korean),
)

/**
 * 优先视频质量选项，值写入 AppSettings.versionStrategy。
 * 默认取服务端首选版本；杜比视界/HDR/SDR 优先匹配对应片源；码率优先取高码率版本。
 * 每次询问会在播放前打开版本层，长按播放按钮也可手动选择。
 */
private val QUALITY_OPTIONS = listOf(
    PrefOption("", R.string.settings_option_default),
    PrefOption("dolby", R.string.settings_option_quality_dolby),
    PrefOption("hdr", R.string.settings_option_quality_hdr),
    PrefOption("sdr", R.string.settings_option_quality_sdr),
    PrefOption("bitrate", R.string.settings_option_quality_bitrate),
    PrefOption("ask", R.string.settings_option_quality_ask),
)

/** 字幕语言偏好展示名：命中选项用其标签，未设置显示「默认」。 */
@Composable
private fun langLabel(language: String): String =
    SUBTITLE_LANG_OPTIONS.firstOrNull { it.value == language }?.let { stringResource(it.labelRes) }
        ?: stringResource(R.string.settings_lang_default)

/** 画质策略展示名：命中选项用其标签，未设置显示「默认」。 */
@Composable
private fun strategyLabel(strategy: String): String =
    QUALITY_OPTIONS.firstOrNull { it.value == strategy }?.let { stringResource(it.labelRes) }
        ?: stringResource(R.string.settings_lang_default)

/** 通用选项偏好浮层（NovumOptionRow 统一语义；初始焦点落当前生效项）。 */
@Composable
private fun OptionPrefDialog(
    title: String,
    options: List<PrefOption>,
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // 复用通用单选浮层：标题/行距/选中标记/初始焦点只有一处实现，
    // 各页浮层不会再各自长成不同样子
    val labels = options.map { stringResource(it.labelRes) }
    NovumOptionListDialog(
        title = title,
        options = labels,
        selectedIndex = options.indexOfFirst { it.value == current }.takeIf { it >= 0 },
        onSelect = { index -> onSelect(options[index].value) },
        onDismiss = onDismiss,
    )
}

/**
 * 分类详情：按分区归位既有设置项。
 *
 * 用可滚动列而非 LazyColumn：项数很少且需要「整页焦点顺序稳定」，
 * LazyColumn 的回收会让焦点在滚动时丢失。
 */
@Composable
private fun SectionContent(
    section: SettingsSection,
    settings: AppSettings,
    viewModel: SettingsViewModel,
    sessionLabel: String,
    loggingOut: Boolean,
    onLoggedOut: () -> Unit,
    pinnedLineLabel: String,
    onOpenLinePicker: () -> Unit,
    contentHasFocus: Boolean,
) {
    val scrollState = rememberScrollState()
    val firstFocus = remember(section) { FocusRequester() }

    // 语言与画质偏好浮层。
    var langPrefDialog by remember { mutableStateOf<LangPrefKind?>(null) }
    langPrefDialog?.let { kind ->
        val prefTitle: String = when (kind) {
            LangPrefKind.Subtitle -> stringResource(R.string.settings_pref_subtitle)
            LangPrefKind.Audio -> stringResource(R.string.settings_pref_audio)
            LangPrefKind.Quality -> stringResource(R.string.settings_pref_quality)
        }
        val prefOptions: List<PrefOption> = when (kind) {
            LangPrefKind.Subtitle -> SUBTITLE_LANG_OPTIONS
            LangPrefKind.Audio -> AUDIO_LANG_OPTIONS
            LangPrefKind.Quality -> QUALITY_OPTIONS
        }
        val prefCurrent: String = when (kind) {
            LangPrefKind.Subtitle -> settings.subtitleLanguage
            LangPrefKind.Audio -> settings.audioLanguage
            LangPrefKind.Quality -> settings.versionStrategy
        }
        OptionPrefDialog(
            title = prefTitle,
            options = prefOptions,
            current = prefCurrent,
            onSelect = { value ->
                when (kind) {
                    LangPrefKind.Subtitle -> viewModel.setSubtitleLanguage(value)
                    LangPrefKind.Audio -> viewModel.setAudioLanguage(value)
                    LangPrefKind.Quality -> viewModel.setVersionStrategy(value)
                }
                langPrefDialog = null
            },
            onDismiss = { langPrefDialog = null },
        )
    }
    var confirmLogout by remember { mutableStateOf(false) }
    if (confirmLogout) {
        NovumConfirmDialog(
            title = stringResource(R.string.settings_logout_confirm_title),
            message = stringResource(R.string.settings_logout_confirm_message),
            confirmText = stringResource(R.string.settings_logout_confirm),
            cancelText = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmLogout = false
                viewModel.logout(onLoggedOut)
            },
            onCancel = { confirmLogout = false },
            scrimAlpha = 0.45f,
        )
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // CompositionLocal 只能在组合期读取，协程里用这个局部引用发消息
    val toastSink = LocalNovumToast.current

    // 设置页没有缩放卡片，死区只会吞掉"把最后一行滚完整"的小修正：
    // 作用域内关闭死区，顶/底行不再停在半截
    NovumNoScrollDeadZone {
        SettingsDetailLayout(section) { contentModifier ->
            Column(
                modifier = contentModifier
                    .focusRestorer().focusGroup()
                    .verticalScroll(scrollState)
                    .padding(top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (section) {
                    SettingsSection.Account -> {
                        InfoRow(
                            label = stringResource(if (viewModel.sessionLabelIsId) R.string.settings_account_id else R.string.settings_connection),
                            value = sessionLabel.ifBlank {
                                stringResource(if (viewModel.loggedIn) R.string.settings_connection_signed_in else R.string.settings_connection_unknown)
                            },
                        )
                        if (viewModel.nativeFeaturesAvailable) UhdAccountSettings()
                        SettingRow(
                            label = stringResource(R.string.settings_logout),
                            value = if (loggingOut) {
                                stringResource(R.string.settings_logging_out)
                            } else {
                                stringResource(R.string.settings_logout_action)
                            },
                            onAction = { if (!loggingOut) confirmLogout = true },
                        )
                    }

                    SettingsSection.Team -> {
                        if (viewModel.nativeFeaturesAvailable) {
                            UhdTeamSettings(
                                onPageChanged = { scope.launch { scrollState.scrollTo(0) } },
                                allowInitialFocus = contentHasFocus,
                            )
                        }
                    }

                    SettingsSection.Appearance -> {
                        // 整体缩放置换（视口层订阅同一设置流，改完整屏立即重算）：
                        // 不同电视上报的画布差异极大，归一化只保证"不比设计画布更局促"，
                        // 最终疏密仍由观看距离决定，所以留一档给用户。
                        SettingsStepperRow(
                            label = stringResource(R.string.settings_ui_scale),
                            focusRequester = firstFocus,
                            value = "${(settings.uiScale * 100).roundToInt()}%",
                            level = UI_SCALE_STEPS.indexOfFirst { it >= settings.uiScale - 0.001f }
                                .coerceAtLeast(0),
                            levelCount = UI_SCALE_STEPS.size,
                            onLevelChange = viewModel::setUiScaleLevel,
                        )
                        SettingsGroupHeading(stringResource(R.string.settings_home_recommendations))
                        HomeRecommendationSettings(settings, viewModel)
                        if (viewModel.nativeFeaturesAvailable) UhdCollectionSettings(
                            onCollectionsChanged = { viewModel.loadHomeHeroSources(retry = true) },
                        )
                    }

                    SettingsSection.Network -> {
                        // 播放线路置顶；锁定时展示线路名，未锁定时自动选取延迟最低的线路。
                        if (viewModel.supportsLinePicker) SettingRow(
                            label = stringResource(R.string.settings_playback_line),
                            value = pinnedLineLabel.ifBlank {
                                stringResource(R.string.settings_playback_line_auto)
                            },
                            onAction = onOpenLinePicker,
                        )
                        com.novum.tv.cast.LocalCastReceiver.current?.let { receiver ->
                            SettingsSwitchRow(
                                text = stringResource(R.string.cast_receiver_option),
                                checked = receiver.enabled,
                                onCheckedChange = receiver.onChange,
                            )
                        }
                        if (viewModel.nativeFeaturesAvailable) UhdSpeedTestSettings()
                    }

                    SettingsSection.Playback -> {
                        SettingRow(
                            label = stringResource(R.string.settings_pref_quality),
                            value = strategyLabel(settings.versionStrategy),
                            onAction = { langPrefDialog = LangPrefKind.Quality },
                        )
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_parallel_buffering),
                            checked = settings.parallelBuffering,
                            onCheckedChange = viewModel::setParallelBuffering,
                        )

                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_audio_passthrough),
                            checked = settings.audioPassthrough,
                            onCheckedChange = viewModel::setAudioPassthrough,
                        )
                        SettingsGroupHeading(stringResource(R.string.settings_playback_controls))
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_auto_skip_markers),
                            checked = settings.autoSkipMarkers,
                            onCheckedChange = viewModel::setAutoSkipMarkers,
                        )
                        SettingsStepperRow(
                            label = stringResource(R.string.settings_seek_step),
                            value = stringResource(R.string.settings_seconds, settings.seekStepSeconds),
                            level = SEEK_STEP_STEPS.indexOf(settings.seekStepSeconds).coerceAtLeast(0),
                            levelCount = SEEK_STEP_STEPS.size,
                            onLevelChange = viewModel::setSeekStepSecondsLevel,
                        )
                        // 自动连播默认开启，片尾倒计时 10 秒，任意键取消。
                        // 季末 nextEpisodeId 为 null，播放结束返回详情页。
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_autoplay_next),
                            checked = settings.autoPlayNext,
                            onCheckedChange = viewModel::setAutoPlayNext,
                        )
                    }

                    SettingsSection.Subtitle -> {
                        SettingsGroupHeading(stringResource(R.string.settings_subtitle_tab))
                        SettingRow(
                            label = stringResource(R.string.settings_pref_subtitle),
                            value = langLabel(settings.subtitleLanguage),
                            onAction = { langPrefDialog = LangPrefKind.Subtitle },
                        )
                        SettingRow(
                            label = stringResource(R.string.settings_pref_audio),
                            value = langLabel(settings.audioLanguage),
                            onAction = { langPrefDialog = LangPrefKind.Audio },
                        )
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_subtitle_default),
                            checked = settings.subtitleEnabledByDefault,
                            onCheckedChange = viewModel::setSubtitleEnabled,
                        )
                        SettingsStepperRow(
                            label = stringResource(R.string.settings_subtitle_size),
                            value = stringResource(settings.subtitleSize.labelRes()),
                            level = settings.subtitleSize - 1,
                            levelCount = 4,
                            onLevelChange = viewModel::setSubtitleSizeLevel,
                        )
                        SettingsStepperRow(
                            label = stringResource(R.string.settings_subtitle_weight),
                            value = stringResource(
                                when (settings.subtitleWeight) {
                                    0 -> R.string.subtitle_weight_thin
                                    2 -> R.string.subtitle_weight_bold
                                    else -> R.string.subtitle_weight_normal
                                },
                            ),
                            level = settings.subtitleWeight,
                            levelCount = 3,
                            onLevelChange = viewModel::setSubtitleWeightLevel,
                        )
                        SettingsGroupHeading(stringResource(R.string.settings_danmu_tab))
                        SettingsSwitchRow(
                            text = stringResource(R.string.danmu_enabled),
                            checked = settings.danmuEnabled,
                            onCheckedChange = viewModel::setDanmuEnabled,
                        )
                        if (settings.danmuEnabled) {
                            SettingsStepperRow(
                                label = stringResource(R.string.danmu_area),
                                value = stringResource(
                                    when (settings.danmuArea) {
                                        DanmuArea.Top -> R.string.danmu_area_top
                                        DanmuArea.Half -> R.string.danmu_area_half
                                        DanmuArea.Full -> R.string.danmu_area_full
                                    },
                                ),
                                level = settings.danmuArea.ordinal,
                                levelCount = DanmuArea.entries.size,
                                onLevelChange = viewModel::setDanmuAreaLevel,
                            )
                            SettingsStepperRow(
                                label = stringResource(R.string.danmu_size),
                                value = stringResource(
                                    when (settings.danmuSize) {
                                        1 -> R.string.subtitle_size_small
                                        3 -> R.string.subtitle_size_large
                                        else -> R.string.subtitle_size_medium
                                    },
                                ),
                                level = settings.danmuSize - 1,
                                levelCount = 3,
                                onLevelChange = viewModel::setDanmuSizeLevel,
                            )
                            SettingsStepperRow(
                                label = stringResource(R.string.danmu_speed),
                                value = stringResource(
                                    when (settings.danmuSpeed) {
                                        1 -> R.string.danmu_speed_slow
                                        3 -> R.string.danmu_speed_fast
                                        else -> R.string.danmu_speed_normal
                                    },
                                ),
                                level = settings.danmuSpeed - 1,
                                levelCount = 3,
                                onLevelChange = viewModel::setDanmuSpeedLevel,
                            )
                            SettingsStepperRow(
                                label = stringResource(R.string.danmu_opacity),
                                value = "${(settings.danmuOpacity * 100).roundToInt()}%",
                                level = (settings.danmuOpacity * 10).roundToInt() - 1,
                                levelCount = 10,
                                onLevelChange = viewModel::setDanmuOpacityLevel,
                            )
                            SettingsStepperRow(
                                label = stringResource(R.string.danmu_density),
                                value = "${(settings.danmuDensity * 100).roundToInt()}%",
                                level = (settings.danmuDensity * 10).roundToInt() - 1,
                                levelCount = 10,
                                onLevelChange = viewModel::setDanmuDensityLevel,
                            )
                        }
                    }

                    SettingsSection.About -> {
                        InfoRow(
                            label = stringResource(R.string.settings_app_name),
                            value = stringResource(R.string.app_name),
                        )
                        InfoRow(
                            label = stringResource(R.string.settings_version),
                            value = BuildConfig.VERSION_NAME,
                        )
                        InfoRow(
                            label = stringResource(R.string.settings_architecture),
                            value = installedAppArchitecture(context.applicationInfo.nativeLibraryDir, Build.SUPPORTED_ABIS.toList()),
                        )
                        val updateState by viewModel.updateState.collectAsStateWithLifecycle()
                        SettingsUpdate(
                            state = updateState,
                            onCheck = viewModel::checkForUpdate,
                            onDownload = viewModel::downloadUpdate,
                            onCancelDownload = viewModel::cancelUpdateDownload,
                        )
                        // 文案在组合期解析，配置变化会自动重读；回调里只做展示
                        val clearCacheToast = stringResource(R.string.toast_cache_cleared)
                        SettingRow(
                            label = stringResource(R.string.settings_clear_cache),
                            value = "",
                            onAction = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        val loader = SingletonImageLoader.get(context)
                                        loader.memoryCache?.clear()
                                        loader.diskCache?.clear()
                                    }
                                    toastSink.show(clearCacheToast)
                                }
                            },
                        )
                    }

                }
            }
        }
    }
}

@Composable
internal fun SettingsGroupHeading(text: String) {
    Text(
        text = text,
        style = NovumType.BodyStrong,
        color = NovumPalette.PaperMuted,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

/**
 * 单行设置（动作/枚举类）：左侧文案，右侧显示当前值，点击进入下一态或打开选择层。
 *
 * 动作、布尔和档位行共用同一个官方 TV ListItem 焦点目标。
 */
@Composable
internal fun SettingRow(
    label: String,
    value: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsRow(label = label, value = value, onAction = onAction, modifier = modifier)
}

/** 只读信息行：标签与尾值均沿用设置行的 20dp 水平内边距。 */
@Composable
internal fun InfoRow(
    label: String,
    value: String? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 只读行同样恒 100% 不透明（与可聚焦行一致）
        Text(
            text = label,
            modifier = Modifier.weight(1f).padding(end = 16.dp),
            style = NovumType.Body,
            color = NovumPalette.Paper,
        )
        if (trailingContent != null) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                trailingContent()
            }
        } else if (value != null) {
            Text(
                text = value,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                style = NovumType.Caption,
                color = NovumPalette.Paper,
            )
        }
    }
}
