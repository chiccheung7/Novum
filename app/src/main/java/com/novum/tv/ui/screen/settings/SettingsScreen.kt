package com.novum.tv.ui.screen.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.currentLine
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.LineOption
import com.novum.tv.ui.component.NovumLinePickerDialog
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
    val sessionLabel = viewModel.sessionLabel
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
        ?.takeUnless {
            !viewModel.nativeFeaturesAvailable && (it == SettingsSection.Team || it == SettingsSection.Network)
        }
        ?: SettingsSection.Account
    val sectionFocusers = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val detailFocus = remember { FocusRequester() }
    val lastControl = remember(selectedSection) { mutableStateOf<FocusRequester?>(null) }
    var contentHasFocus by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(selectedSection) {
        if (selectedSection == SettingsSection.Playback && viewModel.supportsLinePicker) linePickerViewModel.ensureLoaded()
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
                        contentFocus = lastControl.value ?: detailFocus,
                        modifier = Modifier.fillMaxWidth(0.32f),
                    )
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .then(when (selectedSection) {
                                SettingsSection.Playback, SettingsSection.Subtitle -> Modifier
                                else -> Modifier.focusRequester(detailFocus)
                            })
                            .onFocusChanged { contentHasFocus = it.hasFocus }
                            .onKeyEvent { event ->
                                // Text fields can use Left for the cursor. Preference controls leave it to this pane.
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                                    runCatching { sectionFocusers.getValue(selectedSection).requestFocus() }
                                        .getOrDefault(false)
                                } else false
                            }.focusGroup(),
                    ) {
                        CompositionLocalProvider(LocalNovumTabNavigation provides null, LocalSettingsFocus provides lastControl) {
                        key(selectedSection) {
                            SectionContent(
                                section = selectedSection, settings = current.data, viewModel = viewModel,
                                sessionLabel = sessionLabel, loggingOut = loggingOut, onLoggedOut = onLoggedOut,
                                pinnedLineLabel = currentLineName,
                                onOpenLinePicker = { linePickerViewModel.ensureLoaded(); linePickerOpen = true },
                                contentHasFocus = contentHasFocus,
                                detailFocus = detailFocus,
                            )
                        }
                        }
                    }
                }
            }
        }
    }
}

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

/** 音轨按语言选择，简繁和中英双语仅用于字幕。 */
private val AUDIO_LANG_OPTIONS = listOf(
    PrefOption("", R.string.settings_option_default),
    PrefOption("zh", R.string.settings_option_zh),
    PrefOption("eng", R.string.settings_option_english),
    PrefOption("jpn", R.string.settings_option_japanese),
    PrefOption("kor", R.string.settings_option_korean),
)

/** 兼容旧版音频选项，只映射显示值，打开设置不会改写用户偏好。 */
private fun audioLanguageOption(language: String): String = when (val code = language.trim().lowercase()) {
    "chi", "zho", "zht" -> "zh"
    "en" -> "eng"
    "ja" -> "jpn"
    "ko" -> "kor"
    else -> code
}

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

@Composable
private fun PreferenceRow(label: String, options: List<PrefOption>, current: String, onSelect: (String) -> Unit) {
    SettingsChoiceRow(
        label = label,
        options = options.map { stringResource(it.labelRes) },
        selectedIndex = options.indexOfFirst { it.value == current },
        onSelect = { onSelect(options[it].value) },
    )
}

private fun Float.asPercentage(): String = "${(this * 100).roundToInt()}%"

private val percentageOptions = (1..10).map { "${it * 10}%" }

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
    detailFocus: FocusRequester,
) {
    val scrollState = rememberScrollState()
    var confirmLogout by remember { mutableStateOf(false) }
    if (confirmLogout) {
        SettingsLogoutOverlay(
            onConfirm = {
                confirmLogout = false
                viewModel.logout(onLoggedOut)
            },
            onCancel = { confirmLogout = false },
        )
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // CompositionLocal 只能在组合期读取，协程里用这个局部引用发消息
    val toastSink = LocalNovumToast.current

    // 焦点目标只有行尾控件，滚动时还要留出行内边距，让同一行的标签完整可见。
    NovumFocusScrollScope(focusMargin = 12.dp, deadZone = 0.dp) {
        SettingsDetailLayout { contentModifier ->
            Column(
                modifier = contentModifier
                    .focusRestorer().focusGroup()
                    .verticalScroll(scrollState)
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (section) {
                    SettingsSection.Account -> {
                        if (viewModel.nativeFeaturesAvailable) {
                            UhdAccountSettings(userName = sessionLabel, modifier = Modifier.revealHeaderOnUp(scrollState))
                        } else if (sessionLabel.isNotBlank()) {
                            InfoRow(stringResource(R.string.settings_connection), sessionLabel)
                        }
                        SettingsRow(
                            label = stringResource(R.string.settings_sign_in),
                            value = stringResource(if (loggingOut) R.string.settings_logging_out else R.string.settings_logout),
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
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_ui_scale),
                            options = UI_SCALE_STEPS.map { it.asPercentage() },
                            selectedIndex = UI_SCALE_STEPS.indexOf(settings.uiScale),
                            fallbackValue = settings.uiScale.asPercentage(),
                            onSelect = viewModel::setUiScaleLevel,
                        )
                        HomeRecommendationSettings(settings, viewModel)
                        if (viewModel.nativeFeaturesAvailable) UhdCollectionSettings(
                            onCollectionsChanged = viewModel::onHomeCollectionsChanged,
                        )
                    }

                    SettingsSection.Network -> {
                        if (viewModel.nativeFeaturesAvailable) UhdSpeedTestSettings()
                    }

                    SettingsSection.Playback -> {
                        // A focus group can choose a wider selector instead of the first compact switch.
                        val castReceiver = com.novum.tv.cast.LocalCastReceiver.current
                        castReceiver?.let { receiver ->
                            SettingsSwitchRow(
                                text = stringResource(R.string.cast_receiver_option),
                                checked = receiver.enabled,
                                onCheckedChange = receiver.onChange,
                                modifier = Modifier.focusRequester(detailFocus),
                            )
                        }
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_audio_passthrough),
                            checked = settings.audioPassthrough,
                            onCheckedChange = viewModel::setAudioPassthrough,
                            modifier = if (castReceiver == null) Modifier.focusRequester(detailFocus) else Modifier,
                        )
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_auto_skip_markers),
                            checked = settings.autoSkipMarkers,
                            onCheckedChange = viewModel::setAutoSkipMarkers,
                        )
                        // 线路和 DLNA 均属于播放配置，网络分区只保留测速。
                        if (viewModel.supportsLinePicker) SettingsRow(
                            label = stringResource(R.string.settings_playback_line),
                            value = pinnedLineLabel.ifBlank {
                                stringResource(R.string.settings_playback_line_auto)
                            },
                            onAction = onOpenLinePicker,
                            opensList = true,
                        )
                        PreferenceRow(
                            stringResource(R.string.settings_pref_quality), QUALITY_OPTIONS,
                            settings.versionStrategy, viewModel::setVersionStrategy,
                        )
                        PreferenceRow(
                            stringResource(R.string.settings_pref_audio), AUDIO_LANG_OPTIONS,
                            audioLanguageOption(settings.audioLanguage), viewModel::setAudioLanguage,
                        )
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_seek_back_step),
                            options = SEEK_STEP_STEPS.map { stringResource(R.string.settings_seconds, it) },
                            selectedIndex = SEEK_STEP_STEPS.indexOf(settings.seekBackStepSeconds),
                            fallbackValue = stringResource(R.string.settings_seconds, settings.seekBackStepSeconds),
                            onSelect = viewModel::setSeekBackStepSecondsLevel,
                        )
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_seek_forward_step),
                            options = SEEK_STEP_STEPS.map { stringResource(R.string.settings_seconds, it) },
                            selectedIndex = SEEK_STEP_STEPS.indexOf(settings.seekForwardStepSeconds),
                            fallbackValue = stringResource(R.string.settings_seconds, settings.seekForwardStepSeconds),
                            onSelect = viewModel::setSeekForwardStepSecondsLevel,
                        )
                        // 自动连播固定开启，片尾 10 秒窗口触发，任意键取消。
                        // 季末 nextEpisodeId 为 null，播放结束返回详情页。
                    }

                    SettingsSection.Subtitle -> {
                        SettingsSwitchRow(
                            text = stringResource(R.string.settings_subtitle_default),
                            checked = settings.subtitleEnabledByDefault,
                            onCheckedChange = viewModel::setSubtitleEnabled,
                            modifier = Modifier.focusRequester(detailFocus),
                        )
                        SettingsSwitchRow(
                            text = stringResource(R.string.danmu_enabled),
                            checked = settings.danmuEnabled,
                            onCheckedChange = viewModel::setDanmuEnabled,
                        )
                        PreferenceRow(
                            stringResource(R.string.settings_pref_subtitle), SUBTITLE_LANG_OPTIONS,
                            settings.subtitleLanguage, viewModel::setSubtitleLanguage,
                        )
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_subtitle_size),
                            options = (0..4).map { stringResource(it.labelRes()) },
                            selectedIndex = settings.subtitleSize,
                            onSelect = viewModel::setSubtitleSizeLevel,
                        )
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_subtitle_weight),
                            options = listOf(
                                stringResource(R.string.subtitle_weight_thin),
                                stringResource(R.string.subtitle_weight_normal),
                                stringResource(R.string.subtitle_weight_bold),
                            ),
                            selectedIndex = settings.subtitleWeight,
                            onSelect = viewModel::setSubtitleWeightLevel,
                        )
                        if (settings.danmuEnabled) {
                            SettingsChoiceRow(
                                label = stringResource(R.string.danmu_area),
                                options = DanmuArea.entries.map { area ->
                                    stringResource(when (area) {
                                        DanmuArea.Top -> R.string.danmu_area_top
                                        DanmuArea.Half -> R.string.danmu_area_half
                                        DanmuArea.Full -> R.string.danmu_area_full
                                    })
                                },
                                selectedIndex = settings.danmuArea.ordinal,
                                onSelect = viewModel::setDanmuAreaLevel,
                            )
                            SettingsChoiceRow(
                                label = stringResource(R.string.danmu_size),
                                options = (0..4).map { stringResource(it.labelRes()) },
                                selectedIndex = settings.danmuSize - 1,
                                onSelect = viewModel::setDanmuSizeLevel,
                            )
                            SettingsChoiceRow(
                                label = stringResource(R.string.danmu_speed),
                                options = listOf(
                                    stringResource(R.string.danmu_speed_slow),
                                    stringResource(R.string.danmu_speed_normal),
                                    stringResource(R.string.danmu_speed_fast),
                                ),
                                selectedIndex = settings.danmuSpeed - 1,
                                onSelect = viewModel::setDanmuSpeedLevel,
                            )
                            SettingsChoiceRow(
                                label = stringResource(R.string.danmu_opacity),
                                options = percentageOptions,
                                selectedIndex = percentageOptions.indexOf(settings.danmuOpacity.asPercentage()),
                                fallbackValue = settings.danmuOpacity.asPercentage(),
                                onSelect = viewModel::setDanmuOpacityLevel,
                            )
                            SettingsChoiceRow(
                                label = stringResource(R.string.danmu_density),
                                options = percentageOptions,
                                selectedIndex = percentageOptions.indexOf(settings.danmuDensity.asPercentage()),
                                fallbackValue = settings.danmuDensity.asPercentage(),
                                onSelect = viewModel::setDanmuDensityLevel,
                            )
                        }
                    }

                    SettingsSection.About -> {
                        val architecture = installedAppArchitecture(
                            nativeLibraryDir = context.applicationInfo.nativeLibraryDir,
                            deviceSupportedAbis = Build.SUPPORTED_ABIS.toList(),
                        )
                        InfoRow(
                            label = stringResource(R.string.settings_version),
                            value = "$architecture ${BuildConfig.VERSION_NAME}",
                        )
                        // 文案在组合期解析，配置变化会自动重读；回调里只做展示
                        val clearCacheToast = stringResource(R.string.toast_cache_cleared)
                        SettingsRow(
                            label = stringResource(R.string.settings_image_cache),
                            value = stringResource(R.string.settings_clear_cache),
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
                        val updateState by viewModel.updateState.collectAsStateWithLifecycle()
                        SettingsUpdate(
                            state = updateState,
                            onCheck = viewModel::checkForUpdate,
                            onDownload = viewModel::downloadUpdate,
                            onCancelDownload = viewModel::cancelUpdateDownload,
                        )
                    }

                }
            }
        }
    }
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
