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
            preferences[SettingsKeys.PreferDirect] = next.preferDirect
            preferences[SettingsKeys.PlaybackMode] = next.playbackMode.name
            preferences[SettingsKeys.PlayerEngine] = next.playerEngine.name
            preferences[SettingsKeys.MaxStreamingBitrate] = next.maxStreamingBitrate
            preferences[SettingsKeys.FrameRateMatching] = next.frameRateMatching
            preferences[SettingsKeys.ParallelBuffering] = next.parallelBuffering
            preferences[SettingsKeys.MpvHighQuality] = next.mpvHighQuality
            preferences[SettingsKeys.MpvDecodeMode] = next.mpvDecodeMode.name
            preferences[SettingsKeys.MpvVideoOutput] = next.mpvVideoOutput.name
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
            preferences[SettingsKeys.FailedVideoCodecs] = next.failedVideoCodecs
            preferences[SettingsKeys.SkipIntro] = next.skipIntro
            preferences[SettingsKeys.SkipIntroSeconds] = next.skipIntroSeconds
            preferences[SettingsKeys.AutoSkipIntro] = next.autoSkipIntro
            preferences[SettingsKeys.AutoSkipOutro] = next.autoSkipOutro
            preferences[SettingsKeys.SeekStepSeconds] = next.seekStepSeconds
            preferences[SettingsKeys.PinnedLineUrl] = next.pinnedLineUrl
            preferences[SettingsKeys.PinnedLineName] = next.pinnedLineName
            preferences[SettingsKeys.PinnedLineAccountKey] = next.pinnedLineAccountKey
            preferences[SettingsKeys.PinnedLineCleartextConfirmed] = next.pinnedLineCleartextConfirmed
            preferences[SettingsKeys.PlaybackSpeed] = next.playbackSpeed
            preferences[SettingsKeys.AutoPlayNext] = next.autoPlayNext
            preferences[SettingsKeys.DanmuEnabled] = next.danmuEnabled
            preferences[SettingsKeys.DanmuOpacity] = next.danmuOpacity
            preferences[SettingsKeys.DanmuDensity] = next.danmuDensity
            preferences[SettingsKeys.DanmuArea] = next.danmuArea.name
            preferences.remove(SettingsKeys.LegacyDanmuAreaFull)
            preferences[SettingsKeys.DanmuSize] = next.danmuSize
            preferences[SettingsKeys.DanmuSpeed] = next.danmuSpeed
            preferences[SettingsKeys.UiScale] = next.uiScale
            preferences[SettingsKeys.HomeHeroSourceId] = next.homeHeroSourceId
            preferences[SettingsKeys.HomeHeroSourceAccountKey] = next.homeHeroSourceAccountKey
            preferences[SettingsKeys.HomeHeroIncludeWatched] = next.homeHeroIncludeWatched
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
    val ParallelBuffering = booleanPreferencesKey("parallel_buffering")
    val MpvHighQuality = booleanPreferencesKey("mpv_high_quality")
    val MpvDecodeMode = stringPreferencesKey("mpv_decode_mode")
    val MpvVideoOutput = stringPreferencesKey("mpv_video_output")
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
    val AutoSkipIntro = booleanPreferencesKey("auto_skip_intro")
    val AutoSkipOutro = booleanPreferencesKey("auto_skip_outro")
    val SeekStepSeconds = intPreferencesKey("seek_step_seconds")
    val PinnedLineUrl = stringPreferencesKey("pinned_line_url")
    val PinnedLineName = stringPreferencesKey("pinned_line_name")
    val PinnedLineAccountKey = stringPreferencesKey("pinned_line_account_key")
    val PinnedLineCleartextConfirmed = booleanPreferencesKey("pinned_line_cleartext_confirmed")
    val PlaybackSpeed = floatPreferencesKey("playback_speed")
    val AutoPlayNext = booleanPreferencesKey("auto_play_next")
    val DanmuEnabled = booleanPreferencesKey("danmu_enabled")
    val DanmuOpacity = floatPreferencesKey("danmu_opacity")
    val DanmuDensity = floatPreferencesKey("danmu_density")
    val DanmuArea = stringPreferencesKey("danmu_area")
    val LegacyDanmuAreaFull = booleanPreferencesKey("danmu_area_full")
    val DanmuSize = intPreferencesKey("danmu_size")
    val DanmuSpeed = intPreferencesKey("danmu_speed")
    val UiScale = floatPreferencesKey("ui_scale")
    val HomeHeroSourceId = stringPreferencesKey("home_hero_source_id")
    val HomeHeroSourceAccountKey = stringPreferencesKey("home_hero_source_account_key")
    val HomeHeroIncludeWatched = booleanPreferencesKey("home_hero_include_watched")
}

/** 把持久化层数据映射为不可变设置快照，缺失键回落到默认值。 */
private fun Preferences.toAppSettings(): AppSettings {
    val defaults = AppSettings()
    return AppSettings(
        preferDirect = this[SettingsKeys.PreferDirect] ?: defaults.preferDirect,
        // Old prefer_direct=false meant negotiating with the server, not forcing transcode.
        playbackMode = PlaybackMode.entries.firstOrNull { it.name == this[SettingsKeys.PlaybackMode] }
            ?: if (this[SettingsKeys.PlaybackMode] == null && this[SettingsKeys.PreferDirect] == false) {
                PlaybackMode.Auto
            } else defaults.playbackMode,
        playerEngine = PlayerEngineType.fromStoredName(this[SettingsKeys.PlayerEngine]),
        maxStreamingBitrate = this[SettingsKeys.MaxStreamingBitrate] ?: defaults.maxStreamingBitrate,
        frameRateMatching = this[SettingsKeys.FrameRateMatching] ?: defaults.frameRateMatching,
        parallelBuffering = this[SettingsKeys.ParallelBuffering] ?: defaults.parallelBuffering,
        mpvHighQuality = this[SettingsKeys.MpvHighQuality] ?: defaults.mpvHighQuality,
        mpvDecodeMode = MpvDecodeMode.entries.firstOrNull { it.name == this[SettingsKeys.MpvDecodeMode] }
            ?: defaults.mpvDecodeMode,
        mpvVideoOutput = MpvVideoOutput.entries.firstOrNull { it.name == this[SettingsKeys.MpvVideoOutput] }
            ?: defaults.mpvVideoOutput,
        audioPassthrough = this[SettingsKeys.AudioPassthrough] ?: defaults.audioPassthrough,
        subtitleEnabledByDefault = this[SettingsKeys.SubtitleEnabled]
            ?: defaults.subtitleEnabledByDefault,
        subtitleLanguage = this[SettingsKeys.SubtitleLanguage] ?: defaults.subtitleLanguage,
        subtitleSize = this[SettingsKeys.SubtitleSize] ?: defaults.subtitleSize,
        subtitleWeight = (this[SettingsKeys.SubtitleWeight] ?: defaults.subtitleWeight).coerceIn(0, 2),
        subtitleOffsetLevel = this[SettingsKeys.SubtitleOffsetLevel] ?: defaults.subtitleOffsetLevel,
        audioLanguage = this[SettingsKeys.AudioLanguage] ?: defaults.audioLanguage,
        versionStrategy = this[SettingsKeys.VersionStrategy] ?: defaults.versionStrategy,
        failedVideoCodecs = this[SettingsKeys.FailedVideoCodecs] ?: defaults.failedVideoCodecs,
        skipIntro = this[SettingsKeys.SkipIntro] ?: defaults.skipIntro,
        skipIntroSeconds = this[SettingsKeys.SkipIntroSeconds] ?: defaults.skipIntroSeconds,
        autoSkipIntro = this[SettingsKeys.AutoSkipIntro] ?: defaults.autoSkipIntro,
        autoSkipOutro = this[SettingsKeys.AutoSkipOutro] ?: defaults.autoSkipOutro,
        seekStepSeconds = this[SettingsKeys.SeekStepSeconds] ?: defaults.seekStepSeconds,
        pinnedLineUrl = this[SettingsKeys.PinnedLineUrl] ?: defaults.pinnedLineUrl,
        pinnedLineName = this[SettingsKeys.PinnedLineName] ?: defaults.pinnedLineName,
        pinnedLineAccountKey = this[SettingsKeys.PinnedLineAccountKey] ?: defaults.pinnedLineAccountKey,
        pinnedLineCleartextConfirmed = this[SettingsKeys.PinnedLineCleartextConfirmed]
            ?: defaults.pinnedLineCleartextConfirmed,
        playbackSpeed = this[SettingsKeys.PlaybackSpeed] ?: defaults.playbackSpeed,
        autoPlayNext = this[SettingsKeys.AutoPlayNext] ?: defaults.autoPlayNext,
        danmuEnabled = this[SettingsKeys.DanmuEnabled] ?: defaults.danmuEnabled,
        danmuOpacity = this[SettingsKeys.DanmuOpacity] ?: defaults.danmuOpacity,
        danmuDensity = this[SettingsKeys.DanmuDensity] ?: defaults.danmuDensity,
        danmuArea = DanmuArea.entries.firstOrNull { it.name == this[SettingsKeys.DanmuArea] }
            ?: if (this[SettingsKeys.LegacyDanmuAreaFull] == true) DanmuArea.Full else defaults.danmuArea,
        danmuSize = this[SettingsKeys.DanmuSize] ?: defaults.danmuSize,
        danmuSpeed = this[SettingsKeys.DanmuSpeed] ?: defaults.danmuSpeed,
        uiScale = this[SettingsKeys.UiScale] ?: defaults.uiScale,
        homeHeroSourceId = this[SettingsKeys.HomeHeroSourceId] ?: defaults.homeHeroSourceId,
        homeHeroSourceAccountKey = this[SettingsKeys.HomeHeroSourceAccountKey] ?: defaults.homeHeroSourceAccountKey,
        homeHeroIncludeWatched = this[SettingsKeys.HomeHeroIncludeWatched] ?: defaults.homeHeroIncludeWatched,
    ).sanitized()
}

/** 读写都收敛设置，避免旧数据或非有限浮点值传入渲染配置。 */
private fun AppSettings.sanitized(): AppSettings {
    val defaults = AppSettings()
    return copy(
        maxStreamingBitrate = maxStreamingBitrate.coerceIn(MIN_STREAMING_BITRATE, MAX_STREAMING_BITRATE),
        subtitleSize = subtitleSize.coerceIn(1, 4),
        subtitleWeight = subtitleWeight.coerceIn(0, 2),
        subtitleOffsetLevel = subtitleOffsetLevel.coerceIn(0, 4),
        skipIntroSeconds = skipIntroSeconds.coerceIn(15, 600),
        seekStepSeconds = seekStepSeconds.clampedSeekStepSeconds(),
        playbackSpeed = if (playbackSpeed.isFinite() && playbackSpeed > 0f) {
            playbackSpeed.coerceIn(0.75f, 2f)
        } else defaults.playbackSpeed,
        danmuOpacity = if (danmuOpacity.isFinite()) danmuOpacity.coerceIn(0.1f, 1f) else defaults.danmuOpacity,
        danmuDensity = if (danmuDensity.isFinite()) danmuDensity.coerceIn(0.1f, 1f) else defaults.danmuDensity,
        danmuSize = danmuSize.coerceIn(1, 3),
        danmuSpeed = danmuSpeed.coerceIn(1, 3),
        uiScale = if (uiScale.isFinite()) uiScale.coerceIn(0.7f, 1.6f) else defaults.uiScale,
    )
}
