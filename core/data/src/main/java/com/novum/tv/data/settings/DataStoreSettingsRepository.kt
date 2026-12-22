package com.novum.tv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.novum.tv.model.DanmuArea
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 基于 Preferences DataStore 的设置实现。
 *
 * 设计取舍：不用 SharedPreferences —— DataStore 天然异步、不会在主线程做磁盘 IO，
 * 也不会出现 TV 低端盒子上 `apply()` 卡顿导致的掉帧。
 *
 * @param dataStore 由 Hilt 提供的进程级单例。
 */
class DataStoreSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { throwable ->
            // 磁盘损坏时退回默认值，避免整个应用因读取设置失败而无法启动
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences.toAppSettings() }
        .distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            val next = transform(preferences.toAppSettings()).sanitized()
            // Old remote-engine/transcoding choices have no effect in the Media3-only player.
            preferences.remove(SettingsKeys.PreferDirect)
            preferences.remove(SettingsKeys.PlaybackMode)
            preferences.remove(SettingsKeys.PlayerEngine)
            preferences.remove(SettingsKeys.MaxStreamingBitrate)
            // Preserve the retired preference for older installations; playback ignores it.
            preferences[SettingsKeys.FrameRateMatching] = next.frameRateMatching
            // These choices are fixed on. Remove opt-outs from older versions.
            preferences.remove(SettingsKeys.LegacyParallelBuffering)
            preferences[SettingsKeys.AudioPassthrough] = next.audioPassthrough
            preferences[SettingsKeys.SubtitleEnabled] = next.subtitleEnabledByDefault
            preferences[SettingsKeys.SubtitleLanguage] = next.subtitleLanguage
            preferences[SettingsKeys.SubtitleSize] = next.subtitleSize
            preferences[SettingsKeys.SubtitleWeight] = next.subtitleWeight
            preferences[SettingsKeys.SubtitleOffsetLevel] = next.subtitleOffsetLevel
            preferences[SettingsKeys.AudioLanguage] = next.audioLanguage
            preferences[SettingsKeys.VersionStrategy] = next.versionStrategy
            // Old versions exposed a server-side ASS burn-in toggle. Drop that stale key
            // on the next settings write; ASS/SSA now stay on the local rendering path.
            preferences.remove(SettingsKeys.LegacyAssBurnIn)
            preferences.remove(SettingsKeys.FailedVideoCodecs)
            // Fixed-duration skipping has been retired. Only saved marker points
            // may skip playback; remove legacy keys instead of writing them again.
            preferences.remove(SettingsKeys.SkipIntro)
            preferences.remove(SettingsKeys.SkipIntroSeconds)
            preferences[SettingsKeys.AutoSkipMarkers] = next.autoSkipMarkers
            preferences.remove(SettingsKeys.LegacyAutoSkipIntro)
            preferences.remove(SettingsKeys.LegacyAutoSkipOutro)
            preferences[SettingsKeys.SeekForwardStepSeconds] = next.seekForwardStepSeconds
            preferences[SettingsKeys.SeekBackStepSeconds] = next.seekBackStepSeconds
            preferences.remove(SettingsKeys.LegacySeekStepSeconds)
            preferences[SettingsKeys.PinnedLineUrl] = next.pinnedLineUrl
            preferences[SettingsKeys.PinnedLineName] = next.pinnedLineName
            preferences[SettingsKeys.PinnedLineAccountKey] = next.pinnedLineAccountKey
            preferences[SettingsKeys.PinnedLineCleartextConfirmed] = next.pinnedLineCleartextConfirmed
            preferences[SettingsKeys.PlaybackSpeed] = next.playbackSpeed
            preferences.remove(SettingsKeys.LegacyAutoPlayNext)
            preferences[SettingsKeys.DanmuEnabled] = next.danmuEnabled
            preferences[SettingsKeys.DanmuOpacity] = next.danmuOpacity
            preferences[SettingsKeys.DanmuDensity] = next.danmuDensity
            preferences[SettingsKeys.DanmuArea] = next.danmuArea.name
            preferences.remove(SettingsKeys.LegacyDanmuAreaFull)
            preferences[SettingsKeys.DanmuSize] = next.danmuSize
            preferences[SettingsKeys.DanmuSizeSchemaVersion] = DANMU_SIZE_SCHEMA_VERSION
            preferences[SettingsKeys.DanmuSpeed] = next.danmuSpeed
            preferences[SettingsKeys.UiScale] = next.uiScale
            preferences[SettingsKeys.HomeHeroSourceId] = next.homeHeroSourceId
            preferences[SettingsKeys.HomeHeroSourceAccountKey] = next.homeHeroSourceAccountKey
            preferences.remove(SettingsKeys.LegacyHomeHeroIncludeWatched)
        }
    }
}

/** DataStore 键位；命名保持稳定，升级时不要随意改动，否则用户设置会丢失。 */
private object SettingsKeys {
    val PreferDirect = booleanPreferencesKey("prefer_direct")
    val PlaybackMode = stringPreferencesKey("playback_mode")
    val PlayerEngine = stringPreferencesKey("player_engine")
    val MaxStreamingBitrate = longPreferencesKey("max_streaming_bitrate")
    val FrameRateMatching = booleanPreferencesKey("frame_rate_matching")
    val LegacyParallelBuffering = booleanPreferencesKey("parallel_buffering")
    val AudioPassthrough = booleanPreferencesKey("audio_passthrough")
    val SubtitleEnabled = booleanPreferencesKey("subtitle_enabled")
    val SubtitleLanguage = stringPreferencesKey("subtitle_language")
    val SubtitleSize = intPreferencesKey("subtitle_size")
    val SubtitleWeight = intPreferencesKey("subtitle_weight")
    val SubtitleOffsetLevel = intPreferencesKey("subtitle_offset_level")
    val AudioLanguage = stringPreferencesKey("audio_language")
    val VersionStrategy = stringPreferencesKey("version_strategy")
    val LegacyAssBurnIn = booleanPreferencesKey("ass_burn_in")
    val FailedVideoCodecs = stringPreferencesKey("failed_video_codecs")
    val SkipIntro = booleanPreferencesKey("skip_intro")
    val SkipIntroSeconds = intPreferencesKey("skip_intro_seconds")
    val AutoSkipMarkers = booleanPreferencesKey("auto_skip_markers")
    val LegacyAutoSkipIntro = booleanPreferencesKey("auto_skip_intro")
    val LegacyAutoSkipOutro = booleanPreferencesKey("auto_skip_outro")
    val SeekForwardStepSeconds = intPreferencesKey("seek_forward_step_seconds")
    val SeekBackStepSeconds = intPreferencesKey("seek_back_step_seconds")
    val LegacySeekStepSeconds = intPreferencesKey("seek_step_seconds")
    val PinnedLineUrl = stringPreferencesKey("pinned_line_url")
    val PinnedLineName = stringPreferencesKey("pinned_line_name")
    val PinnedLineAccountKey = stringPreferencesKey("pinned_line_account_key")
    val PinnedLineCleartextConfirmed = booleanPreferencesKey("pinned_line_cleartext_confirmed")
    val PlaybackSpeed = floatPreferencesKey("playback_speed")
    val LegacyAutoPlayNext = booleanPreferencesKey("auto_play_next")
    val DanmuEnabled = booleanPreferencesKey("danmu_enabled")
    val DanmuOpacity = floatPreferencesKey("danmu_opacity")
    val DanmuDensity = floatPreferencesKey("danmu_density")
    val DanmuArea = stringPreferencesKey("danmu_area")
    val LegacyDanmuAreaFull = booleanPreferencesKey("danmu_area_full")
    val DanmuSize = intPreferencesKey("danmu_size")
    val DanmuSizeSchemaVersion = intPreferencesKey("danmu_size_schema_version")
    val DanmuSpeed = intPreferencesKey("danmu_speed")
    val UiScale = floatPreferencesKey("ui_scale")
    val HomeHeroSourceId = stringPreferencesKey("home_hero_source_id")
    val HomeHeroSourceAccountKey = stringPreferencesKey("home_hero_source_account_key")
    val LegacyHomeHeroIncludeWatched = booleanPreferencesKey("home_hero_include_watched")
}

/** 把持久化层数据映射为不可变设置快照，缺失键回落到默认值。 */
private fun Preferences.toAppSettings(): AppSettings {
    val defaults = AppSettings()
    val storedDanmuSize = this[SettingsKeys.DanmuSize]
    val danmuSize = when {
        storedDanmuSize == null -> defaults.danmuSize
        this[SettingsKeys.DanmuSizeSchemaVersion] == null && storedDanmuSize in 1..3 ->
            // 0.2.x used 1=小, 2=中, 3=大. The new medium intentionally
            // matches the old small size, so retain each saved choice as closely
            // as possible by mapping old levels to the same or next larger step.
            storedDanmuSize + 2
        else -> storedDanmuSize
    }
    return AppSettings(
        frameRateMatching = this[SettingsKeys.FrameRateMatching] ?: defaults.frameRateMatching,
        parallelBuffering = true,
        audioPassthrough = this[SettingsKeys.AudioPassthrough] ?: defaults.audioPassthrough,
        subtitleEnabledByDefault = this[SettingsKeys.SubtitleEnabled]
            ?: defaults.subtitleEnabledByDefault,
        subtitleLanguage = this[SettingsKeys.SubtitleLanguage] ?: defaults.subtitleLanguage,
        subtitleSize = this[SettingsKeys.SubtitleSize] ?: defaults.subtitleSize,
        subtitleWeight = (this[SettingsKeys.SubtitleWeight] ?: defaults.subtitleWeight).coerceIn(0, 2),
        subtitleOffsetLevel = this[SettingsKeys.SubtitleOffsetLevel] ?: defaults.subtitleOffsetLevel,
        audioLanguage = this[SettingsKeys.AudioLanguage] ?: defaults.audioLanguage,
        versionStrategy = this[SettingsKeys.VersionStrategy] ?: defaults.versionStrategy,
        skipIntro = this[SettingsKeys.SkipIntro] ?: defaults.skipIntro,
        skipIntroSeconds = this[SettingsKeys.SkipIntroSeconds] ?: defaults.skipIntroSeconds,
        // Preserve an explicit opt-out from either old switch when merging them.
        autoSkipMarkers = this[SettingsKeys.AutoSkipMarkers]
            ?: (this[SettingsKeys.LegacyAutoSkipIntro] != false && this[SettingsKeys.LegacyAutoSkipOutro] != false),
        // The old preference represented both directions. Migrate it only when a
        // direction-specific value has not already been saved.
        seekForwardStepSeconds = this[SettingsKeys.SeekForwardStepSeconds]
            ?: this[SettingsKeys.LegacySeekStepSeconds] ?: defaults.seekForwardStepSeconds,
        seekBackStepSeconds = this[SettingsKeys.SeekBackStepSeconds]
            ?: this[SettingsKeys.LegacySeekStepSeconds] ?: defaults.seekBackStepSeconds,
        pinnedLineUrl = this[SettingsKeys.PinnedLineUrl] ?: defaults.pinnedLineUrl,
        pinnedLineName = this[SettingsKeys.PinnedLineName] ?: defaults.pinnedLineName,
        pinnedLineAccountKey = this[SettingsKeys.PinnedLineAccountKey] ?: defaults.pinnedLineAccountKey,
        pinnedLineCleartextConfirmed = this[SettingsKeys.PinnedLineCleartextConfirmed]
            ?: defaults.pinnedLineCleartextConfirmed,
        playbackSpeed = this[SettingsKeys.PlaybackSpeed] ?: defaults.playbackSpeed,
        autoPlayNext = true,
        danmuEnabled = this[SettingsKeys.DanmuEnabled] ?: defaults.danmuEnabled,
        danmuOpacity = this[SettingsKeys.DanmuOpacity] ?: defaults.danmuOpacity,
        danmuDensity = this[SettingsKeys.DanmuDensity] ?: defaults.danmuDensity,
        danmuArea = DanmuArea.entries.firstOrNull { it.name == this[SettingsKeys.DanmuArea] }
            ?: if (this[SettingsKeys.LegacyDanmuAreaFull] == true) DanmuArea.Full else defaults.danmuArea,
        danmuSize = danmuSize,
        danmuSpeed = this[SettingsKeys.DanmuSpeed] ?: defaults.danmuSpeed,
        uiScale = this[SettingsKeys.UiScale] ?: defaults.uiScale,
        homeHeroSourceId = this[SettingsKeys.HomeHeroSourceId] ?: defaults.homeHeroSourceId,
        homeHeroSourceAccountKey = this[SettingsKeys.HomeHeroSourceAccountKey] ?: defaults.homeHeroSourceAccountKey,
    ).sanitized()
}

private const val DANMU_SIZE_SCHEMA_VERSION = 2

/** 读写都收敛设置，避免旧数据或非有限浮点值传入渲染配置。 */
private fun AppSettings.sanitized(): AppSettings {
    val defaults = AppSettings()
    return copy(
        subtitleSize = subtitleSize.coerceIn(0, 4),
        subtitleWeight = subtitleWeight.coerceIn(0, 2),
        subtitleOffsetLevel = subtitleOffsetLevel.coerceIn(0, 4),
        skipIntroSeconds = skipIntroSeconds.coerceIn(15, 600),
        seekForwardStepSeconds = seekForwardStepSeconds.clampedSeekStepSeconds(),
        seekBackStepSeconds = seekBackStepSeconds.clampedSeekStepSeconds(),
        playbackSpeed = if (playbackSpeed.isFinite() && playbackSpeed > 0f) {
            playbackSpeed.coerceIn(0.75f, 2f)
        } else defaults.playbackSpeed,
        danmuOpacity = if (danmuOpacity.isFinite()) danmuOpacity.coerceIn(0.1f, 1f) else defaults.danmuOpacity,
        danmuDensity = if (danmuDensity.isFinite()) danmuDensity.coerceIn(0.1f, 1f) else defaults.danmuDensity,
        danmuSize = danmuSize.coerceIn(1, 5),
        danmuSpeed = danmuSpeed.coerceIn(1, 3),
        uiScale = if (uiScale.isFinite()) uiScale.coerceIn(0.7f, 1.6f) else defaults.uiScale,
    )
}
