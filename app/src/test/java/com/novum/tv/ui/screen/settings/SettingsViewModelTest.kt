package com.novum.tv.ui.screen.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.novum.tv.core.state.UiState
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.MpvDecodeMode
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.data.settings.SEEK_STEP_STEPS
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.DanmuArea
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置页 ViewModel 单元测试。
 *
 * 覆盖默认值、布尔开关与绝对档位写回。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun exposesStoredSettings() = runTest {
        val repository = FakeSettingsRepository()
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            val success = awaitSuccess()
            assertTrue(success.data.preferDirect)
            assertTrue(success.data.audioPassthrough)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun accountLabelUsesTheActiveSessionWithoutRememberedCredentials() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "user-1", "Current user", "", "device-1"))
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), holder = holder)

        assertEquals("Current user", viewModel.sessionLabel.value)
    }

    @Test
    fun loggedOutSessionHasNoAccountLabel() = runTest {
        val (viewModel, _) = viewModel(FakeSettingsRepository())
        assertEquals("", viewModel.sessionLabel.value)
    }

    @Test
    fun savesHeroLibraryByIdForTheCurrentAccountAndKeepsTheRewatchPreference() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "user-1", "User", "", "device-1"))
        }
        val repository = FakeSettingsRepository()
        val (viewModel, _) = viewModel(repository, holder = holder)
        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setHomeHeroSource("library-1")
            val selected = awaitSuccess().data
            assertEquals("library-1", selected.homeHeroSourceId)
            assertEquals(holder.playbackPrefsNamespace(), selected.homeHeroSourceAccountKey)
            assertEquals("library-1", viewModel.homeHeroSourceId(selected))
            viewModel.setHomeHeroIncludeWatched(true)
            val rewatch = awaitSuccess().data
            assertTrue(rewatch.homeHeroIncludeWatched)
            assertEquals("library-1", rewatch.homeHeroSourceId)
            holder.update(Session("https://media.example", "other-token", "user-2", "Other", "", "device-1"))
            assertEquals("", viewModel.homeHeroSourceId(rewatch))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun heroLibraryLoadingDeduplicatesRequestsAndOffersRetryAfterFailure() = runTest {
        var requests = 0
        val pending = CompletableDeferred<Unit>()
        val expected = MediaLibrary("movies-1", "Movies", "movies", null, null)
        val mixed = MediaLibrary("mixed-1", "Mixed", null, null, null)
        val media = object : MediaRepository by NoopMediaRepository {
            override suspend fun libraries(): NovumResult<List<MediaLibrary>> {
                requests++
                pending.await()
                return if (requests == 1) NovumResult.Failure(NovumError.Network())
                else NovumResult.Success(listOf(expected, mixed, MediaLibrary("music", "Music", "music", null, null)))
            }
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), media = media)
        viewModel.loadHomeHeroSources()
        viewModel.loadHomeHeroSources()
        runCurrent()
        assertEquals(1, requests)
        pending.complete(Unit)
        runCurrent()
        assertTrue(viewModel.homeHeroSources.value is UiState.Error)
        viewModel.loadHomeHeroSources(retry = true)
        runCurrent()
        assertEquals(2, requests)
        assertEquals(listOf(expected, mixed), (viewModel.homeHeroSources.value as UiState.Success).data)
        viewModel.loadHomeHeroSources()
        runCurrent()
        assertEquals(2, requests)
    }

    @Test
    fun heroLibrariesAreReloadedWhenTheAccountChanges() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "token-1", "user-1", "User", "", "device-1"))
        }
        var requests = 0
        val media = object : MediaRepository by NoopMediaRepository {
            override suspend fun libraries(): NovumResult<List<MediaLibrary>> {
                requests++
                return NovumResult.Success(listOf(MediaLibrary(holder.userId, "Movies", "movies", null, null)))
            }
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), holder = holder, media = media)
        viewModel.loadHomeHeroSources()
        runCurrent()
        holder.update(Session("https://media.example", "token-2", "user-2", "Other", "", "device-1"))
        viewModel.loadHomeHeroSources()
        runCurrent()
        assertEquals(2, requests)
        assertEquals("user-2", (viewModel.homeHeroSources.value as UiState.Success).data.single().id)
    }

    @Test
    fun togglesDirectPlay() = runTest {
        val repository = FakeSettingsRepository()
        val (viewModel, toast) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setPreferDirect(false)
            assertEquals(listOf("优先直连播放：已关闭"), toast.texts)
            val updated = awaitSuccess()
            assertFalse(updated.data.preferDirect)
            assertEquals(PlaybackMode.Auto, updated.data.playbackMode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun seekStepSelectorUsesTheSharedAbsoluteLevelsWithoutResettingPlaybackOptions() = runTest {
        val repository = FakeSettingsRepository(AppSettings(playerEngine = PlayerEngineType.Mpv, playbackMode = PlaybackMode.Auto))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            SEEK_STEP_STEPS.forEachIndexed { level, seconds ->
                viewModel.setSeekStepSecondsLevel(level)
                val saved = awaitSuccess().data
                assertEquals(seconds, saved.seekStepSeconds)
                assertEquals(PlayerEngineType.Mpv, saved.playerEngine)
                assertEquals(PlaybackMode.Auto, saved.playbackMode)
            }
            viewModel.setSeekStepSecondsLevel(-1)
            assertEquals(SEEK_STEP_STEPS.first(), awaitSuccess().data.seekStepSeconds)
            viewModel.setSeekStepSecondsLevel(Int.MAX_VALUE)
            assertEquals(SEEK_STEP_STEPS.last(), awaitSuccess().data.seekStepSeconds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun playbackSelectorsWriteAbsoluteValuesAndPreserveOtherPreferences() = runTest {
        val repository = FakeSettingsRepository(AppSettings(subtitleSize = 4, mpvDecodeMode = MpvDecodeMode.Software))
        val (viewModel, _) = viewModel(repository)
        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setPlayerEngine(PlayerEngineType.Mpv)
            assertEquals(PlayerEngineType.Mpv, awaitSuccess().data.playerEngine)
            viewModel.setPlaybackMode(PlaybackMode.ForceTranscode)
            val force = awaitSuccess().data
            assertEquals(PlaybackMode.ForceTranscode, force.playbackMode)
            assertFalse(force.preferDirect)
            viewModel.setMaxStreamingBitrateLevel(-10)
            assertEquals(8_000_000L, awaitSuccess().data.maxStreamingBitrate)
            viewModel.setFrameRateMatching(false)
            assertFalse(awaitSuccess().data.frameRateMatching)
            viewModel.setMpvHighQuality(true)
            val enhanced = awaitSuccess().data
            assertTrue(enhanced.mpvHighQuality)
            assertEquals(4, enhanced.subtitleSize)
            assertEquals(MpvDecodeMode.Software, enhanced.mpvDecodeMode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun mpvDecodeSelectorSavesEachModeWithoutResettingOtherPreferences() = runTest {
        val initial = AppSettings(
            playerEngine = PlayerEngineType.Mpv,
            playbackMode = PlaybackMode.ForceTranscode,
            preferDirect = false,
            subtitleSize = 4,
            mpvHighQuality = true,
            frameRateMatching = false,
        )
        val (viewModel, _) = viewModel(FakeSettingsRepository(initial))

        viewModel.uiState.test {
            awaitSuccess()
            listOf(MpvDecodeMode.Copy, MpvDecodeMode.Software, MpvDecodeMode.Auto).forEach { mode ->
                viewModel.setMpvDecodeMode(mode)
                assertEquals(initial.copy(mpvDecodeMode = mode), awaitSuccess().data)
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setsSubtitleSizeByLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(subtitleSize = 4))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setSubtitleSizeLevel(0)
            assertEquals(1, awaitSuccess().data.subtitleSize)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun togglesSkipIntroAndSetsSecondsByLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(skipIntro = false, skipIntroSeconds = 90))
        val (viewModel, toast) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setSkipIntro(true)
            assertEquals(listOf("未标记时跳过固定片头：已开启"), toast.texts)
            toast.reset()
            assertTrue(awaitSuccess().data.skipIntro)
            viewModel.setSkipIntroSecondsLevel(3)
            assertEquals(120, awaitSuccess().data.skipIntroSeconds)
            viewModel.setSkipIntroSecondsLevel(0)
            assertEquals(30, awaitSuccess().data.skipIntroSeconds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun markerSkipSwitchesUpdateIndependentlyWithoutErasingTheEngineOrFixedIntroPreference() = runTest {
        val initial = AppSettings(playerEngine = PlayerEngineType.Mpv, skipIntro = true, skipIntroSeconds = 120)
        val repository = FakeSettingsRepository(initial)
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setAutoSkipIntro(false)
            assertEquals(initial.copy(autoSkipIntro = false), awaitSuccess().data)
            viewModel.setAutoSkipOutro(false)
            assertEquals(initial.copy(autoSkipIntro = false, autoSkipOutro = false), awaitSuccess().data)
            viewModel.setAutoSkipIntro(true)
            assertEquals(initial.copy(autoSkipOutro = false), awaitSuccess().data)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun directOutputPreferencePreservesTheSavedGpuDecodeAndQualityChoices() = runTest {
        val initial = AppSettings(playerEngine = PlayerEngineType.Mpv, mpvHighQuality = true, mpvDecodeMode = MpvDecodeMode.Copy)
        val (viewModel, _) = viewModel(FakeSettingsRepository(initial))
        viewModel.uiState.test {
            assertEquals(initial, awaitSuccess().data)
            viewModel.setMpvVideoOutput(com.novum.tv.data.settings.MpvVideoOutput.DirectExperimental)
            assertEquals(initial.copy(mpvVideoOutput = com.novum.tv.data.settings.MpvVideoOutput.DirectExperimental), awaitSuccess().data)
            viewModel.setMpvVideoOutput(com.novum.tv.data.settings.MpvVideoOutput.Gpu)
            assertEquals(initial, awaitSuccess().data)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setsDanmuOpacityByExactLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(danmuOpacity = 0.7f))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setDanmuOpacityLevel(7)
            assertEquals(0.8f, awaitSuccess().data.danmuOpacity, 0.0001f)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setsDanmuOpacityToLowestLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(danmuOpacity = 1f))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setDanmuOpacityLevel(0)
            assertEquals(0.1f, awaitSuccess().data.danmuOpacity, 0.0001f)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setsAllThreeDanmuRegionsByLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(danmuArea = DanmuArea.Full))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setDanmuAreaLevel(0)
            assertEquals(DanmuArea.Top, awaitSuccess().data.danmuArea)
            viewModel.setDanmuAreaLevel(1)
            assertEquals(DanmuArea.Half, awaitSuccess().data.danmuArea)
            viewModel.setDanmuAreaLevel(2)
            assertEquals(DanmuArea.Full, awaitSuccess().data.danmuArea)
            viewModel.setDanmuAreaLevel(0)
            assertEquals(DanmuArea.Top, awaitSuccess().data.danmuArea)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setsUiScaleByLevel() = runTest {
        val repository = FakeSettingsRepository(AppSettings(uiScale = 1.5f))
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setUiScaleLevel(0)
            assertEquals(0.85f, awaitSuccess().data.uiScale, 0.0001f)
            cancelAndIgnoreRemainingEvents()
        }
    }

}

/** 用最小依赖构造 ViewModel：账号与会话在设置页只用于退出登录与展示。 */
private fun viewModel(
    repository: FakeSettingsRepository,
    toast: RecordingToastSink = RecordingToastSink(),
    holder: SessionHolder = SessionHolder(),
    media: MediaRepository? = null,
): Pair<SettingsViewModel, RecordingToastSink> {
    val vm = SettingsViewModel(
        settingsRepository = repository,
        authRepository = NoopAuthRepository,
        sessionHolder = holder,
        toast = toast,
        logger = NoopNovumLogger,
        appContext = ApplicationProvider.getApplicationContext<Context>(),
        mediaRepository = media,
    )
    return vm to toast
}

/**
 * 取下一个「成功」状态；首个 Loading 由 `stateIn` 的初始值产生，测试里直接跳过。
 */
private suspend fun app.cash.turbine.ReceiveTurbine<UiState<AppSettings>>.awaitSuccess(): UiState.Success<AppSettings> {
    while (true) {
        val item = awaitItem()
        if (item is UiState.Success) return item
    }
}
