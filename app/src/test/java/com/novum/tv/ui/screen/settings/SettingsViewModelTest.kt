package com.novum.tv.ui.screen.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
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
import com.novum.tv.data.session.ServiceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
            assertTrue(success.data.audioPassthrough)
            assertTrue(success.data.parallelBuffering)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun switchFeedbackWaitsForStorageAndReportsFailureWithoutClaimingSuccess() = runTest {
        val pending = CompletableDeferred<Unit>()
        val stored = FakeSettingsRepository()
        var fail = false
        val repository = object : SettingsRepository by stored {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                pending.await()
                if (fail) error("Storage unavailable")
                stored.update(transform)
            }
        }
        val (vm, toast) = viewModel(repository)
        vm.setAudioPassthrough(false)
        runCurrent()
        assertTrue(toast.texts.isEmpty())
        pending.complete(Unit)
        runCurrent()
        assertEquals(listOf("音频直通：已关闭"), toast.texts)

        fail = true
        vm.setSubtitleEnabled(false)
        vm.setDanmuEnabled(true)
        runCurrent()
        val failure = ApplicationProvider.getApplicationContext<Context>().getString(R.string.settings_save_failed)
        assertEquals(listOf("音频直通：已关闭", failure, failure), toast.texts)
    }

    @Test
    fun accountLabelUsesTheActiveSessionWithoutRememberedCredentials() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "user-1", "Current user", "", "device-1"))
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), holder = holder)

        assertEquals("Current user", viewModel.sessionLabel)
    }

    @Test
    fun loggedOutSessionHasNoAccountLabel() = runTest {
        val (viewModel, _) = viewModel(FakeSettingsRepository())
        assertEquals("", viewModel.sessionLabel)
    }

    @Test
    fun codeLoginNeverDisplaysAnAccountIdAsTheName() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "account-123", "", "UHDNow", "device-1", ServiceKind.UhdNow))
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), holder = holder)
        assertEquals("", viewModel.sessionLabel)
        assertTrue(holder.token.isNotBlank())
    }

    @Test
    fun aMissingAccountNameHidesTheLabel() = runTest {
        val holder = SessionHolder().apply {
            update(Session("https://media.example", "test-token", "stored-id", "stored-id", "UHDNow", "device-1", ServiceKind.UhdNow))
        }
        val (viewModel, _) = viewModel(FakeSettingsRepository(), holder = holder)
        assertTrue(holder.token.isNotBlank())
        assertEquals("", viewModel.sessionLabel)
    }

    @Test
    fun savesHeroLibraryByIdForTheCurrentAccount() = runTest {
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
            holder.update(Session("https://media.example", "other-token", "user-2", "Other", "", "device-1"))
            assertEquals("", viewModel.homeHeroSourceId(selected))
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
    fun savedCollectionsReplaceAnInFlightRecommendationListEvenIfOldDataArrivesLast() = runTest {
        val pending = CompletableDeferred<Unit>()
        var requests = 0
        val media = object : MediaRepository by NoopMediaRepository {
            override suspend fun libraries(): NovumResult<List<MediaLibrary>> {
                val id = if (++requests == 1) {
                    withContext(NonCancellable) { pending.await() }
                    "old"
                } else "new"
                return NovumResult.Success(listOf(MediaLibrary(id, "Movies", "movies", null, null)))
            }
        }
        val (vm, _) = viewModel(FakeSettingsRepository(), media = media)
        vm.loadHomeHeroSources()
        runCurrent()
        vm.onHomeCollectionsChanged()
        runCurrent()
        assertEquals(2, requests)
        assertEquals("new", (vm.homeHeroSources.value as UiState.Success).data.single().id)
        pending.complete(Unit)
        runCurrent()
        assertEquals("new", (vm.homeHeroSources.value as UiState.Success).data.single().id)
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
    fun seekDirectionsUseIndependentAbsoluteLevels() = runTest {
        val repository = FakeSettingsRepository()
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            SEEK_STEP_STEPS.forEachIndexed { level, seconds ->
                viewModel.setSeekForwardStepSecondsLevel(level)
                val saved = awaitSuccess().data
                assertEquals(seconds, saved.seekForwardStepSeconds)
            }
            viewModel.setSeekBackStepSecondsLevel(Int.MAX_VALUE)
            val withBackLevel = awaitSuccess().data
            assertEquals(SEEK_STEP_STEPS.last(), withBackLevel.seekBackStepSeconds)
            assertEquals(SEEK_STEP_STEPS.last(), withBackLevel.seekForwardStepSeconds)
            viewModel.setSeekForwardStepSecondsLevel(-1)
            val withForwardLevel = awaitSuccess().data
            assertEquals(SEEK_STEP_STEPS.first(), withForwardLevel.seekForwardStepSeconds)
            assertEquals(SEEK_STEP_STEPS.last(), withForwardLevel.seekBackStepSeconds)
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
            assertEquals(0, awaitSuccess().data.subtitleSize)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun markerSkipSwitchUpdatesWithoutErasingOtherPreferences() = runTest {
        val initial = AppSettings(seekForwardStepSeconds = 30, seekBackStepSeconds = 15, subtitleSize = 4)
        val repository = FakeSettingsRepository(initial)
        val (viewModel, _) = viewModel(repository)

        viewModel.uiState.test {
            awaitSuccess()
            viewModel.setAutoSkipMarkers(false)
            assertEquals(initial.copy(autoSkipMarkers = false), awaitSuccess().data)
            viewModel.setAutoSkipMarkers(true)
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
    repository: SettingsRepository,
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
