package com.novum.tv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.novum.tv.model.DanmuArea
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置仓储的持久化行为测试。
 *
 * 使用真实 DataStore（临时文件）+ Robolectric，验证默认值、写回与越界收敛，
 * 而不是只测内存假实现。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataStoreSettingsRepositoryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun CoroutineScope.createRepository(): DataStoreSettingsRepository {
        return DataStoreSettingsRepository(createDataStore())
    }

    private fun CoroutineScope.createDataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = this,
        produceFile = { File(temporaryFolder.root, "novum_settings.preferences_pb") },
    )

    @Test
    fun defaultsPreferLocalSubtitlesAndKeepPlaybackDefaults() = runTest {
        val repository = createRepository()

        val settings = repository.settings.first()

        assertTrue("优先直连默认开启", settings.preferDirect)
        assertTrue("音频直通默认开启", settings.audioPassthrough)
        assertTrue("字幕默认开启", settings.subtitleEnabledByDefault)
        assertEquals("片头默认 90 秒", 90, settings.skipIntroSeconds)
        assertEquals(PlaybackMode.LocalDirect, settings.playbackMode)
        assertEquals(PlayerEngineType.Media3, settings.playerEngine)
        assertEquals(140_000_000L, settings.maxStreamingBitrate)
        assertTrue(settings.frameRateMatching)
        assertTrue(settings.parallelBuffering)
        assertTrue(settings.autoSkipMarkers)
    }

    @Test
    fun playbackOptionsPersistAcrossAnUnrelatedWrite() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        repository.update { it.copy(
            playbackMode = PlaybackMode.ForceTranscode,
            playerEngine = PlayerEngineType.MdkExperimental,
            maxStreamingBitrate = 20_000_000L,
            frameRateMatching = false,
            parallelBuffering = false,
        ) }
        repository.update { it.copy(subtitleSize = 3) }

        val saved = DataStoreSettingsRepository(dataStore).settings.first()
        assertEquals(PlaybackMode.ForceTranscode, saved.playbackMode)
        assertEquals(PlayerEngineType.MdkExperimental, saved.playerEngine)
        assertEquals(20_000_000L, saved.maxStreamingBitrate)
        assertFalse(saved.frameRateMatching)
        assertFalse(saved.parallelBuffering)
    }

    @Test
    fun legacyDirectPreferenceMigratesToAutoOnlyUntilAnExplicitModeIsStored() = runTest {
        val dataStore = createDataStore()
        dataStore.edit { it[booleanPreferencesKey("prefer_direct")] = false }
        val repository = DataStoreSettingsRepository(dataStore)
        assertEquals(PlaybackMode.Auto, repository.settings.first().playbackMode)
        repository.update { it.copy(playbackMode = PlaybackMode.LocalDirect) }
        assertEquals(PlaybackMode.LocalDirect, DataStoreSettingsRepository(dataStore).settings.first().playbackMode)
    }

    @Test
    fun parallelBufferingSurvivesClosingAndReopeningTheSettingsFile() = runTest {
        val writerJob = SupervisorJob()
        try {
            val repository = CoroutineScope(coroutineContext + writerJob).createRepository()
            repository.update { it.copy(parallelBuffering = false) }
            repository.update { it.copy(subtitleSize = 4) }
        } finally {
            writerJob.cancelAndJoin()
        }
        val reopened = createRepository().settings.first()
        assertFalse(reopened.parallelBuffering)
        assertEquals(4, reopened.subtitleSize)
    }

    @Test
    fun markerSkipSwitchPersistsAcrossClosingAndReopeningTheSettingsFile() = runTest {
        val writerJob = SupervisorJob()
        try {
            val repository = CoroutineScope(coroutineContext + writerJob).createRepository()
            repository.update { it.copy(autoSkipMarkers = false) }
            repository.update { it.copy(subtitleSize = 4) }
        } finally {
            writerJob.cancelAndJoin()
        }
        val reopened = createRepository().settings.first()
        assertFalse(reopened.autoSkipMarkers)
        assertEquals(4, reopened.subtitleSize)
    }

    @Test
    fun mergingLegacyMarkerSwitchesPreservesEitherExplicitOptOut() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        val introKey = booleanPreferencesKey("auto_skip_intro")
        val outroKey = booleanPreferencesKey("auto_skip_outro")
        for (intro in listOf(null, false, true)) {
            for (outro in listOf(null, false, true)) {
                dataStore.edit {
                    if (intro == null) it.remove(introKey) else it[introKey] = intro
                    if (outro == null) it.remove(outroKey) else it[outroKey] = outro
                }
                assertEquals("Legacy switches $intro / $outro", intro != false && outro != false,
                    repository.settings.first().autoSkipMarkers)
            }
        }
    }

    @Test
    fun combinedMarkerSwitchTakesPrecedenceAndRetiresLegacyKeysOnTheNextWrite() = runTest {
        val dataStore = createDataStore()
        val introKey = booleanPreferencesKey("auto_skip_intro")
        val outroKey = booleanPreferencesKey("auto_skip_outro")
        val combinedKey = booleanPreferencesKey("auto_skip_markers")
        dataStore.edit {
            it[introKey] = false
            it[outroKey] = true
        }
        val repository = DataStoreSettingsRepository(dataStore)
        assertFalse(repository.settings.first().autoSkipMarkers)
        repository.update { it.copy(subtitleSize = 4) }
        assertFalse(dataStore.data.first()[combinedKey]!!)
        assertNull(dataStore.data.first()[introKey])
        assertNull(dataStore.data.first()[outroKey])

        // A stored combined setting must win over stale keys restored by a backup.
        dataStore.edit {
            it[combinedKey] = true
            it[introKey] = false
        }
        assertTrue(repository.settings.first().autoSkipMarkers)
        repository.update { it.copy(autoSkipMarkers = false) }
        assertFalse(DataStoreSettingsRepository(dataStore).settings.first().autoSkipMarkers)
        assertNull(dataStore.data.first()[introKey])
    }

    @Test
    fun fixedIntroSettingsAreReadOnlyAndRetiredOnTheNextSettingsWrite() = runTest {
        val dataStore = createDataStore()
        val enabledKey = booleanPreferencesKey("skip_intro")
        val secondsKey = intPreferencesKey("skip_intro_seconds")
        dataStore.edit {
            it[enabledKey] = true
            it[secondsKey] = 120
        }
        val repository = DataStoreSettingsRepository(dataStore)
        assertTrue(repository.settings.first().skipIntro)
        assertEquals(120, repository.settings.first().skipIntroSeconds)

        repository.update { it.copy(subtitleSize = 4) }
        assertNull(dataStore.data.first()[enabledKey])
        assertNull(dataStore.data.first()[secondsKey])
        assertFalse(repository.settings.first().skipIntro)
        assertTrue(repository.settings.first().autoSkipMarkers)
        assertEquals(4, repository.settings.first().subtitleSize)

        repository.update { it.copy(skipIntro = true, skipIntroSeconds = 60) }
        assertNull(dataStore.data.first()[enabledKey])
        assertNull(dataStore.data.first()[secondsKey])
        assertFalse(DataStoreSettingsRepository(dataStore).settings.first().skipIntro)
    }

    @Test
    fun unknownPlaybackOptionsAndBitrateOutsideBoundsRemainUsable() = runTest {
        val dataStore = createDataStore()
        dataStore.edit {
            it[stringPreferencesKey("playback_mode")] = "FutureMode"
            it[stringPreferencesKey("player_engine")] = "RemovedEngine"
            it[longPreferencesKey("max_streaming_bitrate")] = Long.MAX_VALUE
        }
        val repository = DataStoreSettingsRepository(dataStore)
        val stored = repository.settings.first()
        assertEquals(PlaybackMode.LocalDirect, stored.playbackMode)
        assertEquals(PlayerEngineType.Media3, stored.playerEngine)
        assertEquals(MAX_STREAMING_BITRATE, stored.maxStreamingBitrate)
        repository.update { it.copy(maxStreamingBitrate = -1L) }
        assertEquals(MIN_STREAMING_BITRATE, repository.settings.first().maxStreamingBitrate)
    }

    @Test
    fun persistsUpdatedValues() = runTest {
        val repository = createRepository()

        repository.update { it.copy(preferDirect = false, audioPassthrough = false) }

        val settings = repository.settings.first()
        assertFalse(settings.preferDirect)
        assertFalse(settings.audioPassthrough)
    }

    @Test
    fun seekStepPersistsAndClampsToSupportedRange() = runTest {
        val repository = createRepository()
        assertEquals(10, repository.settings.first().seekStepSeconds)

        repository.update { it.copy(seekStepSeconds = 30) }
        assertEquals(30, repository.settings.first().seekStepSeconds)

        repository.update { it.copy(seekStepSeconds = 99) }
        assertEquals(60, repository.settings.first().seekStepSeconds)

        repository.update { it.copy(seekStepSeconds = Int.MIN_VALUE) }
        assertEquals(3, repository.settings.first().seekStepSeconds)
    }

    @Test
    fun seekStepSurvivesClosingAndReopeningTheDataStoreFile() = runTest {
        val writerJob = SupervisorJob()
        val writerScope = CoroutineScope(coroutineContext + writerJob)
        try {
            val repository = writerScope.createRepository()
            repository.update { it.copy(seekStepSeconds = 15, playerEngine = PlayerEngineType.MdkExperimental) }
            repository.update { it.copy(audioPassthrough = false) }
        } finally {
            writerJob.cancelAndJoin()
        }

        val reopened = createRepository().settings.first()
        assertEquals(15, reopened.seekStepSeconds)
        assertEquals(PlayerEngineType.MdkExperimental, reopened.playerEngine)
        assertFalse(reopened.audioPassthrough)
    }

    @Test
    fun removedOrUnknownEngineNamesFallBackAndAreRewrittenWithoutChangingOtherSettings() = runTest {
        val dataStore = createDataStore()
        for (legacyName in listOf("LibVlc", "FutureEngine")) {
            dataStore.edit {
                it[stringPreferencesKey("player_engine")] = legacyName
                it[stringPreferencesKey("playback_mode")] = PlaybackMode.ForceTranscode.name
                it[intPreferencesKey("seek_step_seconds")] = 30
                it[booleanPreferencesKey("audio_passthrough")] = false
            }
            val repository = DataStoreSettingsRepository(dataStore)
            val before = repository.settings.first()
            assertEquals(PlayerEngineType.Media3, before.playerEngine)
            assertEquals(PlaybackMode.ForceTranscode, before.playbackMode)
            assertEquals(30, before.seekStepSeconds)
            assertFalse(before.audioPassthrough)
            repository.update { it.copy(subtitleSize = 3) }
            assertEquals(before.copy(subtitleSize = 3), repository.settings.first())
            assertEquals(PlayerEngineType.Media3.name, dataStore.data.first()[stringPreferencesKey("player_engine")])
        }
    }

    @Test
    fun engineNamesRemainExplicitAndOnlySupportedChoicesAreExposed() {
        assertEquals(listOf("Media3", "MdkExperimental"), PlayerEngineType.entries.map { it.name })
        assertEquals(PlayerEngineType.Media3, PlayerEngineType.fromStoredName(null))
        assertEquals(PlayerEngineType.Media3, PlayerEngineType.fromStoredName("LibVlc"))
        assertEquals(PlayerEngineType.Media3, PlayerEngineType.fromStoredName("unknown"))
        assertEquals(PlayerEngineType.Media3, PlayerEngineType.fromStoredName("Media3"))
        assertEquals(PlayerEngineType.MdkExperimental, PlayerEngineType.fromStoredName("MdkExperimental"))
    }

    @Test
    fun retiredEngineFallsBackAndExperimentalMdkPersistsAfterReopening() = runTest {
        val writerJob = SupervisorJob()
        try {
            val store = CoroutineScope(coroutineContext + writerJob).createDataStore()
            store.edit { it[stringPreferencesKey("player_engine")] = "RetiredEngine" }
            val repository = DataStoreSettingsRepository(store)
            assertEquals(PlayerEngineType.Media3, repository.settings.first().playerEngine)
            repository.update { it.copy(playerEngine = PlayerEngineType.MdkExperimental) }
            repository.update { it.copy(seekStepSeconds = 30) }
        } finally { writerJob.cancelAndJoin() }
        val reopened = createRepository().settings.first()
        assertEquals(PlayerEngineType.MdkExperimental, reopened.playerEngine)
        assertEquals(30, reopened.seekStepSeconds)
    }

    @Test
    fun seekStepLegacyValueAndSharedOptionsStayCompatible() = runTest {
        val dataStore = createDataStore()
        dataStore.edit { it[intPreferencesKey("seek_step_seconds")] = 7 }
        val repository = DataStoreSettingsRepository(dataStore)
        assertEquals("Retain valid custom seconds from previous versions", 7, repository.settings.first().seekStepSeconds)
        assertEquals(listOf(5, 10, 15, 30, 60), SEEK_STEP_STEPS)
        assertEquals(AppSettings().seekStepSeconds, DEFAULT_SEEK_STEP_SECONDS)
        SEEK_STEP_STEPS.forEach { seconds ->
            repository.update { it.copy(seekStepSeconds = seconds) }
            assertEquals(seconds, repository.settings.first().seekStepSeconds)
        }
    }

    @Test
    fun heroSourceAndRewatchPreferencePersistWithAccountOwnership() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        val defaults = repository.settings.first()
        assertEquals("", defaults.homeHeroSourceId)
        assertFalse(defaults.homeHeroIncludeWatched)
        assertNull(defaults.homeHeroSourceIdFor("account-a"))

        repository.update { it.copy(homeHeroSourceId = "library-7", homeHeroSourceAccountKey = "account-a", homeHeroIncludeWatched = true) }
        repository.update { it.copy(audioPassthrough = false) }

        val saved = DataStoreSettingsRepository(dataStore).settings.first()
        assertEquals("library-7", saved.homeHeroSourceIdFor("account-a"))
        assertEquals("account-a", saved.homeHeroSourceAccountKey)
        assertTrue(saved.homeHeroIncludeWatched)
        assertNull(saved.homeHeroSourceIdFor("account-b"))
        assertNull(saved.homeHeroSourceIdFor(null))
        assertNull(saved.copy(homeHeroSourceAccountKey = "").homeHeroSourceIdFor("account-a"))
    }

    @Test
    fun legacyServerBurnInPreferenceIsIgnoredAndRemovedOnWrite() = runTest {
        val dataStore = createDataStore()
        val key = booleanPreferencesKey("ass_burn_in")
        dataStore.edit { it[key] = true }
        val repository = DataStoreSettingsRepository(dataStore)
        assertTrue("Old burn-in choice does not change local subtitle playback", repository.settings.first().subtitleEnabledByDefault)

        repository.update { it.copy(audioPassthrough = false) }

        assertNull(dataStore.data.first()[key])
        assertFalse(DataStoreSettingsRepository(dataStore).settings.first().audioPassthrough)
    }

    @Test
    fun persistsAutoPlayNextToggle() = runTest {
        val repository = createRepository()
        assertTrue("自动连播默认开启", repository.settings.first().autoPlayNext)

        repository.update { it.copy(autoPlayNext = false) }

        assertFalse(
            "关闭自动连播后必须真的写盘，否则每次启动都会回落到默认 true",
            repository.settings.first().autoPlayNext,
        )
    }

    @Test
    fun clampsOutOfRangeValues() = runTest {
        val repository = createRepository()

        repository.update { it.copy(subtitleSize = 99) }

        val settings = repository.settings.first()
        assertEquals("字幕字号上限 4", 4, settings.subtitleSize)
    }

    @Test
    fun subtitleWeightPersistsAndLegacyOrInvalidValuesStayUsable() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        assertEquals(1, repository.settings.first().subtitleWeight)

        repository.update { it.copy(subtitleWeight = 0) }
        assertEquals(0, DataStoreSettingsRepository(dataStore).settings.first().subtitleWeight)
        repository.update { it.copy(subtitleWeight = 2) }
        assertEquals(2, DataStoreSettingsRepository(dataStore).settings.first().subtitleWeight)

        repository.update { it.copy(subtitleWeight = 99) }
        assertEquals(2, repository.settings.first().subtitleWeight)
        dataStore.edit { it[intPreferencesKey("subtitle_weight")] = -10 }
        assertEquals(0, repository.settings.first().subtitleWeight)
    }

    @Test
    fun danmuDefaultsFollowOfficialPlayer() = runTest {
        val repository = createRepository()

        val settings = repository.settings.first()

        assertFalse("弹幕默认关（对齐官方网页播放器）", settings.danmuEnabled)
        assertEquals("透明度默认 0.7", 0.7f, settings.danmuOpacity)
        assertEquals("密度默认 0.7", 0.7f, settings.danmuDensity)
        assertEquals("默认上半屏", DanmuArea.Half, settings.danmuArea)
        assertEquals("默认中号字", 2, settings.danmuSize)
        assertEquals("默认标准速", 2, settings.danmuSpeed)
    }

    @Test
    fun persistsDanmuValues() = runTest {
        val repository = createRepository()

        repository.update { it.copy(danmuEnabled = true, danmuArea = DanmuArea.Full, danmuSize = 3, danmuSpeed = 1) }

        val settings = repository.settings.first()
        assertTrue(settings.danmuEnabled)
        assertEquals(DanmuArea.Full, settings.danmuArea)
        assertEquals(3, settings.danmuSize)
        assertEquals(1, settings.danmuSpeed)
    }

    @Test
    fun legacyDanmuRegionSurvivesAnUnrelatedSettingsWrite() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        val legacyArea = booleanPreferencesKey("danmu_area_full")
        dataStore.edit { it[legacyArea] = false }
        assertEquals(DanmuArea.Half, repository.settings.first().danmuConfig().area)

        dataStore.edit { it[legacyArea] = true }
        assertEquals(DanmuArea.Full, repository.settings.first().danmuConfig().area)
        repository.update { it.copy(audioPassthrough = false) }

        assertEquals(DanmuArea.Full, repository.settings.first().danmuArea)
        assertNull(dataStore.data.first()[legacyArea])
        assertEquals("Full", dataStore.data.first()[stringPreferencesKey("danmu_area")])
    }

    @Test
    fun topRegionPersistsWithoutFallingBackToTheLegacyFullScreenValue() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        repository.update { it.copy(danmuArea = DanmuArea.Top) }
        dataStore.edit { it[booleanPreferencesKey("danmu_area_full")] = true }

        assertEquals(DanmuArea.Top, repository.settings.first().danmuArea)
        assertEquals(0.25f, repository.settings.first().danmuConfig().area.fraction)
        repository.update { it.copy(danmuEnabled = true) }
        assertEquals(DanmuArea.Top, repository.settings.first().danmuConfig().area)
    }

    @Test
    fun clampsDanmuOutOfRangeValues() = runTest {
        val repository = createRepository()

        repository.update { it.copy(danmuOpacity = 5f, danmuDensity = 0f, danmuSize = 9, danmuSpeed = 0) }

        val settings = repository.settings.first()
        assertEquals("透明度上限 1", 1f, settings.danmuOpacity)
        assertEquals("密度下限 0.1", 0.1f, settings.danmuDensity)
        assertEquals("字号档位收敛 1–3", 3, settings.danmuSize)
        assertEquals("速度档位收敛 1–3", 1, settings.danmuSpeed)
    }

    @Test
    fun nonFiniteDanmuUpdatesFallBackToUsableDefaults() = runTest {
        val repository = createRepository()
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            repository.update { it.copy(danmuOpacity = invalid, danmuDensity = invalid) }

            val settings = repository.settings.first()
            assertEquals(AppSettings().danmuOpacity, settings.danmuOpacity)
            assertEquals(AppSettings().danmuDensity, settings.danmuDensity)
            assertEquals(settings.danmuOpacity, settings.danmuConfig().opacity)
            assertEquals(settings.danmuDensity, settings.danmuConfig().density)
        }
    }

    @Test
    fun invalidStoredSettingsAreSanitizedBeforeReachingThePlayer() = runTest {
        val dataStore = createDataStore()
        dataStore.edit {
            it[floatPreferencesKey("danmu_opacity")] = Float.NaN
            it[floatPreferencesKey("danmu_density")] = 5f
            it[floatPreferencesKey("ui_scale")] = Float.POSITIVE_INFINITY
            it[intPreferencesKey("subtitle_size")] = 99
            it[intPreferencesKey("subtitle_offset_level")] = -1
            it[intPreferencesKey("skip_intro_seconds")] = 0
            it[intPreferencesKey("danmu_size")] = 0
            it[intPreferencesKey("danmu_speed")] = 99
            it[booleanPreferencesKey("prefer_direct")] = false
        }

        val settings = DataStoreSettingsRepository(dataStore).settings.first()

        assertEquals(AppSettings().danmuOpacity, settings.danmuConfig().opacity)
        assertEquals(1f, settings.danmuConfig().density)
        assertEquals(1f, settings.uiScale)
        assertEquals(4, settings.subtitleSize)
        assertEquals(0, settings.subtitleOffsetLevel)
        assertEquals(15, settings.skipIntroSeconds)
        assertEquals(1, settings.danmuSize)
        assertEquals(3, settings.danmuSpeed)
        assertFalse(settings.preferDirect)
    }

    @Test
    fun invalidPlaybackSpeedUpdatesNeverReachThePlayerOrDisk() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        val key = floatPreferencesKey("playback_speed")
        for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            repository.update { it.copy(playbackSpeed = invalid) }

            assertEquals(1f, repository.settings.first().playbackSpeed)
            assertEquals(1f, dataStore.data.first()[key])
        }
        repository.update { it.copy(playbackSpeed = 99f) }
        assertEquals(2f, repository.settings.first().playbackSpeed)
        repository.update { it.copy(playbackSpeed = 0.1f) }
        assertEquals(0.75f, repository.settings.first().playbackSpeed)
    }

    @Test
    fun invalidStoredPlaybackSpeedsFallBackAndValidSpeedsSurviveUnrelatedWrites() = runTest {
        val dataStore = createDataStore()
        val repository = DataStoreSettingsRepository(dataStore)
        val key = floatPreferencesKey("playback_speed")
        for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            dataStore.edit { it[key] = invalid }
            assertEquals(1f, repository.settings.first().playbackSpeed)
        }
        for (speed in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
            dataStore.edit { it[key] = speed }
            repository.update { it.copy(subtitleSize = 3) }
            assertEquals(speed, DataStoreSettingsRepository(dataStore).settings.first().playbackSpeed)
        }
    }

    @Test
    fun persistsPinnedLineOwnerWithoutChangingOtherSettings() = runTest {
        val repository = createRepository()
        repository.update {
            it.copy(preferDirect = false, subtitleSize = 3, playbackSpeed = 1.5f, danmuEnabled = true)
        }
        val previous = repository.settings.first()

        repository.update {
            it.copy(
                pinnedLineUrl = "http://line-a.example",
                pinnedLineName = "线路 A",
                pinnedLineAccountKey = "account-a-hash",
                pinnedLineCleartextConfirmed = true,
            )
        }

        val settings = repository.settings.first()
        assertEquals(
            previous.copy(
                pinnedLineUrl = "http://line-a.example",
                pinnedLineName = "线路 A",
                pinnedLineAccountKey = "account-a-hash",
                pinnedLineCleartextConfirmed = true,
            ),
            settings,
        )
        assertEquals("http://line-a.example", settings.pinnedLineUrlFor("account-a-hash"))
        assertNull(settings.pinnedLineUrlFor("account-b-hash"))
    }

    @Test
    fun legacyPinWithoutOwnerIsNotAssignedToTheNextAccount() = runTest {
        val dataStore = createDataStore()
        dataStore.edit {
            it[stringPreferencesKey("pinned_line_url")] = "https://legacy-line.example"
            it[stringPreferencesKey("pinned_line_name")] = "旧线路"
        }
        val repository = DataStoreSettingsRepository(dataStore)
        val legacy = repository.settings.first()
        assertEquals("https://legacy-line.example", legacy.pinnedLineUrl)
        assertEquals("旧线路", legacy.pinnedLineName)
        assertEquals("", legacy.pinnedLineAccountKey)
        assertNull(legacy.pinnedLineUrlFor("account-a-hash"))
        assertEquals(false, legacy.pinnedLineCleartextConfirmed)

        repository.update { it.copy(subtitleSize = 4) }

        val updated = repository.settings.first()
        assertEquals(legacy.copy(subtitleSize = 4), updated)
        assertNull(updated.pinnedLineUrlFor("account-b-hash"))
    }
}
