package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.cast.CastSession
import com.novum.tv.core.dispatcher.DefaultDispatcherProvider
import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.ItemPlaybackPrefsStore
import com.novum.tv.data.repository.DanmuRepository
import com.novum.tv.model.DanmuComment
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.data.repository.PlaybackReporter
import com.novum.tv.data.repository.PlaybackRepository
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.MediaPage
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.Season
import com.novum.tv.model.Episode
import com.novum.tv.testing.FakeCapabilityProvider
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopDanmuRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.FakeSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 播放页「直通切换 / 换线重试」的重新取计划逻辑测试。
 *
 * 这两条路径的共同风险是**丢掉播放位置**：直通切换会重建播放计划，如果 startOverrideMs
 * 没被透传，用户会从片头（或续播点）重看；换线重试如果不排除刚失败的线路，会一直
 * 撞同一台故障节点。两者都是"看起来能用、实际很疼"的问题，必须用单测钉住。
 */
// toRoute 解码要用 android.os.Bundle，纯 JUnit 下是空壳
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class PlayerViewModelPlanReloadTest {

    @get:Rule
    val dispatchers = MainDispatcherRule(StandardTestDispatcher())

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun outputSettingsAreReadyWhileDetailIsPendingAndReusedForReload() = runTest {
        var reads = 0
        val settings = object : SettingsRepository by FakeSettingsRepository() {
            override val settings = flow {
                reads++
                delay(100L)
                emit(AppSettings(audioPassthrough = false, parallelBuffering = false, playbackSpeed = 1.5f))
            }
        }
        val detail = resumedMedia(32_000L)
        val gate = CompletableDeferred<Unit>()
        val media = object : MediaRepository by detail {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                gate.await()
                return detail.detail(itemId)
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, settings, media = media)
        runCurrent()
        assertFalse(vm.state.value.outputReady)
        advanceUntilIdle()
        val initial = vm.state.value
        assertTrue(initial.outputReady)
        assertFalse(initial.audioPassthrough)
        assertFalse(initial.playbackSettings.parallelBuffering)
        assertTrue(playback.calls.isEmpty())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(32_000L, playback.calls.single().startPositionMs)
        assertEquals(initial.offloadCapable, vm.state.value.offloadCapable)
        assertEquals(1.5f, vm.state.value.playbackSpeed)
        vm.load(44_000L)
        advanceUntilIdle()
        assertEquals(44_000L, playback.calls.last().startPositionMs)
        assertEquals(1, reads)
        assertEquals(100L, testScheduler.currentTime)
    }

    @Test
    fun failedSettingsReadStillAllowsPlaybackWithDefaults() = runTest {
        val settings = object : SettingsRepository by FakeSettingsRepository() {
            override val settings = flow<AppSettings> { error("unreadable settings") }
        }
        val vm = viewModel(RecordingPlaybackRepository(), settings)
        advanceUntilIdle()
        assertTrue(vm.state.value.outputReady)
        assertTrue(vm.state.value.plan is UiState.Success)
    }

    @Test
    fun leavingPlaybackCancelsPendingSeriesAndEpisodeRequestsBeforeViewModelIsCleared() = runTest {
        val cancelled = mutableSetOf<String>()
        val episode = episodeMedia("series")
        val media = object : MediaRepository by episode {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                if (itemId != "series") {
                    val detail = (episode.detail(itemId) as NovumResult.Success).value
                    return NovumResult.Success(detail.copy(seasonIndex = 1))
                }
                try { awaitCancellation() } finally { cancelled += "series" }
            }

            override suspend fun seasons(seriesId: String): NovumResult<List<Season>> {
                try { awaitCancellation() } finally { cancelled += "seasons" }
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, FakeSettingsRepository(), media = media)
        runCurrent()
        assertTrue(vm.state.value.plan is UiState.Success)
        vm.onStopped(15_300L)
        runCurrent()
        assertEquals(setOf("series", "seasons"), cancelled)
        assertEquals(15_300L, playback.reports.single().positionMs)
    }

    @Test
    fun coveringPlaybackReleasesCommentsAndReturningRestoresTheManualMatch() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(itemId = ITEM_ID, danmuEpisodeId = "match")
        val danmu = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun comments(episodeId: String) =
                NovumResult.Success(listOf(DanmuComment(episodeId, 1_000L, 1)))
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings(danmuEnabled = true)),
            playbackPrefs = prefs, danmuRepository = danmu)
        advanceUntilIdle()
        assertEquals("match", vm.state.value.danmu.comments.single().text)
        vm.onScreenDetached(18_000L, playWhenReady = true)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
        assertEquals(DanmuLoad.Idle, vm.state.value.danmu.load)
        vm.onScreenAttached()
        advanceUntilIdle()
        assertEquals(18_000L, playback.calls.last().startPositionMs)
        assertEquals("match", vm.state.value.danmu.comments.single().text)
    }

    @Test
    fun castRetriesUseOnlyTheInMemorySourceAndNeverReportToAnAccount() = runTest {
        val playback = RecordingPlaybackRepository()
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val vm = viewModel(playback, FakeSettingsRepository(), playbackPrefs = prefs, externalSessionId = "cast-1")
        val source = CastSession("cast-1", "https://media.example/stream?sig=test", "Movie", "application/vnd.apple.mpegurl",
            positionMs = 40_000L, started = true)
        vm.bindExternalCast(source.copy(id = "old"))
        vm.bindExternalCast(source.copy(started = false))
        vm.load()
        advanceUntilIdle()
        assertNull(vm.state.value.data)
        vm.bindExternalCast(source)
        assertEquals(40_000L, vm.state.value.data?.startPositionMs)
        assertEquals(1, vm.state.value.playbackAttempt)
        vm.bindExternalCast(source.copy(positionMs = 42_000L))
        assertEquals(1, vm.state.value.playbackAttempt)
        vm.retryPlayback(40_000L)
        assertEquals(2, vm.state.value.playbackAttempt)
        vm.retryNextLine(44_000L)
        vm.selectMediaVersion("server-version", 0L)
        vm.setAudioPassthrough(false, 45_000L)
        vm.rememberManualTrack(isText = true, label = "Caption", language = "eng")
        vm.onStarted(40_000L)
        vm.onProgress(41_000L)
        vm.onStopped(42_000L)
        vm.onFinished(43_000L)
        advanceUntilIdle()
        val plan = requireNotNull(vm.state.value.data)
        assertEquals(source.url, plan.url)
        assertEquals(source.mimeType, plan.sourceMimeType)
        assertEquals(45_000L, plan.startPositionMs)
        assertNull(plan.accountNamespace)
        assertNull(plan.authorizationOrigin)
        vm.bindExternalCast(source.copy(retryRevision = 1L, positionMs = 50_000L))
        assertEquals(50_000L, vm.state.value.data?.startPositionMs)
        assertEquals(source.mimeType, vm.state.value.data?.sourceMimeType)
        assertNull(prefs.get(ITEM_ID))
        assertTrue(playback.calls.isEmpty())
        assertTrue(playback.reports.isEmpty())
    }

    @Test
    fun pendingInitialPlanCannotOverwriteLiveDanmuControlsAndSearch() = runTest {
        for (enabled in listOf(true, false)) {
            val gate = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackRepository().apply { planGate = gate }
            val settings = FakeSettingsRepository(AppSettings(danmuEnabled = !enabled))
            val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
            prefs.update(ITEM_ID, danmuOffsetMs = 3_000L)
            val danmu = object : DanmuRepository by NoopDanmuRepository {
                override suspend fun searchAnime(keyword: String) = NovumResult.Success(emptyList<com.novum.tv.model.DanmuAnime>())
            }
            val vm = viewModel(playback, settings, playbackPrefs = prefs, danmuRepository = danmu)
            runCurrent()
            assertEquals(1, playback.calls.size)
            vm.setDanmuEnabled(enabled)
            vm.updateDanmuConfig { it.copy(opacity = 0.35f) }
            vm.adjustDanmuOffset(1_000L)
            vm.searchDanmuAnime("current search")
            runCurrent()
            val search = vm.state.value.danmu.search
            assertTrue(search is DanmuSearch.Results)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(enabled, vm.state.value.danmu.config.enabled)
            assertEquals(0.35f, vm.state.value.danmu.config.opacity)
            assertEquals(1_000L, vm.state.value.danmu.offsetMs)
            assertEquals(search, vm.state.value.danmu.search)
        }
    }

    @Test
    fun pendingReloadCannotRestoreTheOffsetResetBeforeItsResponse() = runTest {
        val playback = RecordingPlaybackRepository()
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, danmuOffsetMs = 3_000L)
        val vm = viewModel(playback, FakeSettingsRepository(), playbackPrefs = prefs)
        advanceUntilIdle()
        assertEquals(3_000L, vm.state.value.danmu.offsetMs)
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.load()
        runCurrent()
        vm.resetDanmuOffset()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0L, vm.state.value.danmu.offsetMs)
        assertEquals(0L, prefs.get(ITEM_ID)?.danmuOffsetMs)
    }

    @Test
    fun episodeListSurvivesVersionRendererAndNetworkPlanReplacement() = runTest {
        val replacements: List<(PlayerViewModel) -> Unit> = listOf(
            { it.selectMediaVersion("version-b", 10_000L) },
            { it.setAudioPassthrough(false, 10_000L) },
            { it.retryPlayback(10_000L) },
            { it.retryNextLine(10_000L) },
        )
        for (replace in replacements) {
            val episodes = CompletableDeferred<NovumResult<List<Episode>>>()
            val media = object : MediaRepository by episodeMedia("series") {
                override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
                    (episodeMedia("series").detail(itemId) as NovumResult.Success).let {
                        NovumResult.Success(it.value.copy(seasonIndex = 1))
                    }
                override suspend fun seasons(seriesId: String) = NovumResult.Success(listOf(Season("season", "S1", 1, 2)))
                override suspend fun episodes(seriesId: String, seasonId: String?) = episodes.await()
            }
            val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "version-a"))
            val vm = viewModel(playback, FakeSettingsRepository(), media = media,
                playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined))
            runCurrent()
            assertTrue(vm.state.value.data != null)
            assertTrue(vm.state.value.episodes.isEmpty())
            playback.nextPlan = plan().copy(mediaSourceId = "version-b")
            replace(vm)
            runCurrent()
            val rows = listOf(episode(ITEM_ID, 1), episode("ep-2", 2))
            episodes.complete(NovumResult.Success(rows))
            advanceUntilIdle()
            assertEquals(rows, vm.state.value.episodes)
            assertEquals("ep-2", vm.state.value.nextEpisodeId)
        }
    }

    @Test
    fun slowSeriesDecorationDoesNotDelayPlaybackAndArrivesAfterVersionSwitch() = runTest {
        val series = CompletableDeferred<NovumResult<MediaDetail>>()
        val media = object : MediaRepository by episodeMedia("series") {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
                if (itemId == "series") series.await() else episodeMedia("series").detail(itemId)
        }
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "version-a"))
        val vm = viewModel(playback, FakeSettingsRepository(), media = media)
        runCurrent()
        assertEquals(1, playback.calls.size)
        assertTrue(vm.state.value.data != null)
        playback.nextPlan = plan().copy(mediaSourceId = "version-b")
        vm.selectMediaVersion("version-b", 10_000L)
        runCurrent()
        val decoration = (resumedMedia(0L).detail("series") as NovumResult.Success).value
            .copy(title = "Series title", logoUrl = "https://example.test/logo")
        series.complete(NovumResult.Success(decoration))
        advanceUntilIdle()
        assertEquals("Series title", vm.state.value.title)
        assertEquals(decoration.logoUrl, vm.state.value.logoUrl)
        assertEquals("version-b", vm.state.value.data?.mediaSourceId)
    }

    @Test
    fun manualDanmuSelectionAndClearingSurviveVersionSwitches() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(itemId = ITEM_ID, danmuEpisodeId = "old")
        val danmu = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun comments(episodeId: String) = NovumResult.Success(emptyList<DanmuComment>())
        }
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "version-a"))
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings(danmuEnabled = true)),
            playbackPrefs = prefs, danmuRepository = danmu)
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("new", "New match"))
        playback.nextPlan = plan().copy(mediaSourceId = "version-b")
        vm.selectMediaVersion("version-b", 0L)
        advanceUntilIdle()
        assertEquals("new", (vm.state.value.danmu.load as DanmuLoad.Loaded).episodeId)
        assertEquals("new", vm.state.value.rememberedPrefs?.danmuEpisodeId)
        vm.useDanmuAutoMatch()
        playback.nextPlan = plan().copy(mediaSourceId = "version-c")
        vm.selectMediaVersion("version-c", 0L)
        advanceUntilIdle()
        assertNull(vm.state.value.rememberedPrefs?.danmuEpisodeId)
        assertEquals(DanmuLoad.Unmatched, vm.state.value.danmu.load)
    }

    @Test
    fun failedVersionSwitchKeepsPlayablePlanExposesErrorAndCanSucceedOnRetry() = runTest {
        val original = plan().copy(mediaSourceId = "version-a")
        val playback = RecordingPlaybackRepository(original)
        val vm = viewModel(playback, FakeSettingsRepository())
        advanceUntilIdle()
        playback.planFailure = NovumError.Network()
        vm.selectMediaVersion("version-b", 10_000L)
        advanceUntilIdle()
        assertEquals(original, vm.state.value.data)
        assertFalse(vm.state.value.versionSwitching)
        assertTrue(vm.state.value.versionSwitchError is NovumError.Network)
        assertEquals(1, vm.state.value.versionSwitchFailureCount)
        playback.planFailure = null
        playback.nextPlan = plan().copy(mediaSourceId = "version-b")
        vm.selectMediaVersion("version-b", 10_000L)
        advanceUntilIdle()
        assertEquals("version-b", vm.state.value.data?.mediaSourceId)
        assertNull(vm.state.value.versionSwitchError)
    }

    @Test
    fun tenEpisodeHandOffsCombineVersionFailureRetryBackgroundAndLookupCancellation() = runTest {
        val rows = (1..11).map { episode("ep-$it", it) }
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        var cancelledLookups = 0
        val media = seasonMedia(rows) {
            try { awaitCancellation() } finally { cancelledLookups++ }
        }
        val settings = FakeSettingsRepository(AppSettings(versionStrategy = "ask"))
        repeat(10) { index ->
            val id = rows[index].id
            val initial = plan("https://line-a.example").copy(
                url = "https://fixture.test/$id/hd", mediaSourceId = "hd",
            )
            val playback = RecordingPlaybackRepository(initial)
            val vm = viewModel(playback, settings, playbackPrefs = prefs, media = media, routeItemId = id)
            advanceUntilIdle()
            assertEquals(id, playback.calls.single().itemId)
            assertEquals(rows.map { it.id }, vm.state.value.episodes.map { it.id })
            vm.onStarted(0L)

            playback.planFailure = NovumError.Network()
            vm.selectMediaVersion("uhd", 10_000L)
            advanceUntilIdle()
            assertSame(initial, vm.state.value.data)
            assertTrue(vm.state.value.versionSwitchError is NovumError.Network)
            playback.planFailure = null
            playback.nextPlan = initial.copy(url = "https://fixture.test/$id/uhd", mediaSourceId = "uhd", startPositionMs = 10_000L)
            vm.selectMediaVersion("uhd", 10_000L)
            advanceUntilIdle()
            assertEquals("uhd", vm.state.value.data?.mediaSourceId)
            assertEquals("uhd", prefs.get(id)?.mediaSourceId)

            playback.nextPlan = playback.nextPlan.copy(startPositionMs = 12_000L)
            vm.retryNextLine(12_000L, vm.state.value.data)
            advanceUntilIdle()
            assertEquals("https://line-a.example", playback.calls.last().excludeLine)
            assertEquals(12_000L, playback.calls.last().startPositionMs)
            vm.onScreenDetached(14_000L, playWhenReady = false)
            assertTrue(vm.state.value.plan is UiState.Loading)
            playback.nextPlan = playback.nextPlan.copy(startPositionMs = 14_000L)
            vm.onScreenAttached()
            advanceUntilIdle()
            assertEquals(14_000L, playback.calls.last().startPositionMs)
            assertFalse(vm.resumeWhenReady)
            assertEquals("https://fixture.test/$id/uhd", vm.state.value.data?.url)

            val pending = async { vm.loadEpisodeVersionChoice(rows[index + 1].id) }
            runCurrent()
            vm.onStopped(15_000L)
            advanceUntilIdle()
            assertNull(pending.await())
            assertEquals(index + 1, cancelledLookups)
            assertEquals(listOf(14_000L, 15_000L), playback.reports.filter { it.event == "stopped" }.map { it.positionMs })
            val finalReports = playback.reports.toList()
            vm.onProgress(16_000L)
            vm.onStarted(0L)
            advanceUntilIdle()
            assertEquals(finalReports, playback.reports)
            assertTrue(playback.calls.all { it.itemId == id })
            vm.viewModelScope.cancel()
        }
        assertEquals(10, cancelledLookups)
    }

    private fun episode(id: String, index: Int) = Episode(id, "Episode $index", 1, index,
        false, 0L, 24, null, overview = null)

    @Test
    fun `切换音频直通会写设置并从当前位置重新取计划`() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings())
        val viewModel = viewModel(playback, settings)
        advanceUntilIdle()
        playback.calls.clear()

        viewModel.setAudioPassthrough(enabled = false, resumeAtMs = 15_000)
        advanceUntilIdle()

        val call = playback.calls.single()
        assertEquals(15_000L, call.startPositionMs)
        assertEquals("ep-1", call.itemId)
        assertFalse(settings.settings.first().audioPassthrough)
    }


    @Test
    fun `换线重试会排除当前线路并保留进度`() = runTest {
        val playback = RecordingPlaybackRepository(
            plan = plan(lineBaseUrl = "http://line-a:8096"),
        )
        val viewModel = viewModel(playback, FakeSettingsRepository(AppSettings()))
        advanceUntilIdle()
        playback.calls.clear()

        viewModel.retryNextLine(positionMs = 42_000)
        advanceUntilIdle()

        val call = playback.calls.single()
        assertEquals(42_000L, call.startPositionMs)
        // 必须排除刚失败的那条，否则会在坏节点上反复重试
        assertEquals("http://line-a:8096", call.excludeLine)
    }


    @Test
    fun `重取计划不会把倍速回写成快照里的旧档`() = runTest {
        // 设置快照停在 1.0（模拟「刚改的倍速还没落盘」）：重取计划时若照抄快照，
        // 用户在播放页调的 1.5x 会被打回 1.0，播放器按旧速度重建
        val playback = RecordingPlaybackRepository()
        val viewModel = viewModel(playback, StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()
        assertEquals(1f, viewModel.state.value.playbackSpeed)

        viewModel.setPlaybackSpeed(1.5f)
        advanceUntilIdle()
        assertEquals(1.5f, viewModel.state.value.playbackSpeed)

        // 直通切换走的就是 load(startOverrideMs)
        viewModel.load(startOverrideMs = 20_000)
        advanceUntilIdle()

        assertEquals("重取计划必须沿用内存里的当前倍速", 1.5f, viewModel.state.value.playbackSpeed)
    }

    @Test
    fun speedChangedWhileTheFirstPlanIsPendingSurvivesTheStaleSnapshot() = runTest {
        val gate = CompletableDeferred<Unit>()
        val playback = RecordingPlaybackRepository().apply { planGate = gate }
        val vm = viewModel(playback, StaleSettingsRepository(playbackSpeed = 1f))
        runCurrent()
        assertEquals(1, playback.calls.size)

        vm.setPlaybackSpeed(1.5f)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1.5f, vm.state.value.playbackSpeed)
    }

    @Test
    fun speedChangedWhileAPlanReloadIsPendingUsesTheLatestControlValue() = runTest {
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.load(startOverrideMs = 20_000L)
        runCurrent()

        vm.setPlaybackSpeed(2f)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2f, vm.state.value.playbackSpeed)
        assertEquals(20_000L, playback.calls.last().startPositionMs)
    }

    @Test
    fun manualTrackChangedWhileAPlanReloadIsPendingDoesNotRestoreTheOldTrack() = runTest {
        val playback = RecordingPlaybackRepository()
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, audioTrack = ItemPlaybackPrefsStore.TrackRef("Old", "en"))
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()), playbackPrefs = prefs)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.load(startOverrideMs = 20_000L)
        runCurrent()

        vm.rememberManualTrack(false, "New", "ja", rawLabel = "New", formatId = "audio-2")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("audio-2", vm.state.value.rememberedPrefs?.audioTrack?.formatId)
        assertEquals("ja", vm.state.value.rememberedPrefs?.audioTrack?.language)
    }

    @Test
    fun audioPassthroughChoiceSurvivesAnExplicitReloadWithAStaleSettingsSnapshot() = runTest {
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()

        vm.setAudioPassthrough(false, 15_000L)
        advanceUntilIdle()
        vm.load(startOverrideMs = 20_000L)
        advanceUntilIdle()

        assertFalse(vm.state.value.audioPassthrough)
        assertFalse(vm.state.value.playbackSettings.audioPassthrough)
        assertEquals(20_000L, playback.calls.last().startPositionMs)
    }

    @Test
    fun aSlowerEarlierPassthroughSaveCannotOverwriteTheLatestControlChoice() = runTest {
        val firstSave = CompletableDeferred<Unit>()
        val secondSave = CompletableDeferred<Unit>()
        val settings = object : SettingsRepository {
            override val settings = flowOf(AppSettings())
            var saves = 0
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                if (++saves == 1) firstSave.await() else secondSave.await()
            }
        }
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "version-a"))
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        playback.calls.clear()

        vm.setAudioPassthrough(false, 15_000L)
        runCurrent()
        vm.setAudioPassthrough(true, 16_000L)
        runCurrent()
        firstSave.complete(Unit)
        runCurrent()

        assertTrue(vm.state.value.audioPassthrough)
        assertTrue(vm.state.value.playbackSettings.audioPassthrough)
        assertTrue(playback.calls.isEmpty())
        secondSave.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.audioPassthrough)
        assertEquals(PlanCall(ITEM_ID, 16_000L, null, "version-a"), playback.calls.single())
    }

    @Test
    fun aDelayedOutputOrBufferSaveCannotCancelOrRewindANewerVersion() = runTest {
        for (switchPending in listOf(true, false)) for (audio in listOf(true, false)) {
            val save = CompletableDeferred<Unit>()
            val store = FakeSettingsRepository(AppSettings(audioPassthrough = true, parallelBuffering = true))
            val settings = object : SettingsRepository by store {
                override suspend fun update(transform: (AppSettings) -> AppSettings) {
                    save.await()
                    store.update(transform)
                }
            }
            val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "version-a"))
            val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
            val vm = viewModel(playback, settings, playbackPrefs = prefs)
            advanceUntilIdle()
            playback.calls.clear()
            if (audio) vm.setAudioPassthrough(false, 15_000L)
            else vm.setPlaybackSettings(vm.state.value.playbackSettings.copy(parallelBuffering = false),
                15_000L, vm.state.value.data)
            runCurrent()

            val switchGate = if (switchPending) CompletableDeferred<Unit>() else null
            playback.planGate = switchGate
            playback.nextPlan = plan().copy(mediaSourceId = "version-b", startPositionMs = 25_000L)
            vm.selectMediaVersion("version-b", 25_000L)
            runCurrent()
            assertEquals(switchPending, vm.state.value.versionSwitching)
            save.complete(Unit)
            runCurrent()
            assertEquals(switchPending, vm.state.value.versionSwitching)
            switchGate?.complete(Unit)
            advanceUntilIdle()

            assertEquals(PlanCall(ITEM_ID, 25_000L, null, "version-b"), playback.calls.single())
            assertEquals(playback.nextPlan, vm.state.value.data)
            assertEquals(!audio, vm.state.value.audioPassthrough)
            assertEquals(audio, vm.state.value.playbackSettings.parallelBuffering)
        }
    }

    @Test
    fun delayedOutputChangesUseTheLivePositionAfterSavingAndAgainAfterReplanning() = runTest {
        for (audio in listOf(false, true)) for (latest in listOf(31_000L, 0L, null)) {
            val saved = FakeSettingsRepository(AppSettings(audioPassthrough = true, parallelBuffering = true))
            val save = CompletableDeferred<Unit>()
            val store = object : SettingsRepository by saved {
                override suspend fun update(transform: (AppSettings) -> AppSettings) {
                    save.await()
                    saved.update(transform)
                }
            }
            val original = plan().copy(playSessionId = "old", mediaSourceId = "hd")
            val playback = RecordingPlaybackRepository(original)
            val vm = viewModel(playback, store)
            advanceUntilIdle()
            val response = CompletableDeferred<Unit>()
            playback.planGate = response
            playback.nextPlan = original.copy(playSessionId = "new", startPositionMs = 21_000L)
            var position: Long? = 17_000L
            if (audio) vm.setAudioPassthrough(false, 17_000L) { position }
            else vm.setPlaybackSettings(vm.state.value.playbackSettings.copy(parallelBuffering = false),
                17_000L, original) { position }
            runCurrent()
            position = 21_000L
            save.complete(Unit)
            runCurrent()
            assertEquals(PlanCall(ITEM_ID, 21_000L, null, "hd"), playback.calls.last())
            position = latest
            response.complete(Unit)
            advanceUntilIdle()
            val expected = latest ?: 21_000L
            assertEquals(expected, vm.state.value.data?.startPositionMs)
            assertEquals(2, playback.calls.size)
            assertEquals(listOf(ReportCall("stopped", expected, PlayMethod.DirectPlay, "old")), playback.reports)
        }
    }

    @Test
    fun aFailedPassthroughSaveStillReloadsAtTheRequestedPositionDuringInitialLoad() = runTest {
        val settings = object : SettingsRepository {
            override val settings = flowOf(AppSettings())
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                error("write failed")
            }
        }
        val initial = CompletableDeferred<Unit>()
        val playback = RecordingPlaybackRepository().apply { planGate = initial }
        val vm = viewModel(playback, settings, mediaSourceId = "version-a")
        runCurrent()
        assertEquals(1, playback.calls.size)
        playback.planGate = null
        playback.nextPlan = plan().copy(mediaSourceId = "version-a", startPositionMs = 15_000L)
        vm.setAudioPassthrough(false, 15_000L)
        runCurrent()
        initial.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, playback.calls.size)
        assertEquals(PlanCall(ITEM_ID, 15_000L, null, "version-a"), playback.calls.last())
        assertEquals(playback.nextPlan, vm.state.value.data)
        assertFalse(vm.state.value.audioPassthrough)
        assertFalse(vm.state.value.playbackSettings.audioPassthrough)
    }


    @Test
    fun subtitleWeightLoadsUpdatesImmediatelyAndPersistsAcrossPlaybackReloads() = runTest {
        val settings = FakeSettingsRepository(AppSettings(subtitleWeight = 2))
        val viewModel = viewModel(RecordingPlaybackRepository(), settings)
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.subtitleWeight)

        viewModel.setSubtitleWeight(0)
        assertEquals(0, viewModel.state.value.subtitleWeight)
        advanceUntilIdle()
        assertEquals(0, settings.settings.first().subtitleWeight)

        viewModel.load(startOverrideMs = 20_000)
        advanceUntilIdle()
        assertEquals(0, viewModel.state.value.subtitleWeight)
    }


    @Test
    fun subtitleWeightDoesNotRevertWhenReloadReadsAStaleSettingsSnapshot() = runTest {
        val viewModel = viewModel(RecordingPlaybackRepository(), StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.subtitleWeight)

        viewModel.setSubtitleWeight(99)
        assertEquals(2, viewModel.state.value.subtitleWeight)
        viewModel.load(startOverrideMs = 20_000)
        advanceUntilIdle()

        assertEquals(2, viewModel.state.value.subtitleWeight)
    }


    @Test
    fun subtitleSizeAndHeightDoNotRevertWhenReloadReadsAStaleSettingsSnapshot() = runTest {
        val viewModel = viewModel(RecordingPlaybackRepository(), StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.subtitleSize)
        assertEquals(0, viewModel.state.value.subtitleOffsetLevel)

        viewModel.setSubtitleSize(99)
        viewModel.setSubtitleOffsetLevel(99)
        assertEquals(4, viewModel.state.value.subtitleSize)
        assertEquals(4, viewModel.state.value.subtitleOffsetLevel)
        viewModel.load(startOverrideMs = 20_000)
        advanceUntilIdle()

        assertEquals(4, viewModel.state.value.subtitleSize)
        assertEquals(4, viewModel.state.value.subtitleOffsetLevel)
    }


    @Test
    fun `手动选择和关闭字幕立即更新恢复策略而不等待落盘`() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val oldAudio = ItemPlaybackPrefsStore.TrackRef("原音轨", "zh", rawLabel = "原音轨")
        prefs.update(
            itemId = ITEM_ID,
            mediaSourceId = "source-1",
            subtitleTrack = ItemPlaybackPrefsStore.TrackRef("旧字幕", "zh", rawLabel = "旧字幕"),
            audioTrack = oldAudio,
        )
        val viewModel = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings()), playbackPrefs = prefs)
        advanceUntilIdle()

        viewModel.rememberManualTrack(true, "新字幕", "en", rawLabel = "新字幕")

        val selected = viewModel.state.value.rememberedPrefs
        assertEquals("新字幕", selected?.subtitleTrack?.rawLabel)
        assertFalse(selected?.subtitleDisabled ?: true)
        assertEquals(oldAudio, selected?.audioTrack)
        assertEquals("source-1", selected?.mediaSourceId)

        viewModel.rememberManualTrack(true, "", null, disabled = true)
        assertEquals(true, viewModel.state.value.rememberedPrefs?.subtitleDisabled)
        assertEquals(null, viewModel.state.value.rememberedPrefs?.subtitleTrack)
        advanceUntilIdle()
    }


    @Test
    fun `手动选择音轨立即替换起播记忆且保留字幕设置`() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(
            itemId = ITEM_ID,
            audioTrack = ItemPlaybackPrefsStore.TrackRef("旧音轨", "zh", rawLabel = "旧音轨"),
            subtitleDisabled = true,
        )
        val viewModel = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings()), playbackPrefs = prefs)
        advanceUntilIdle()

        viewModel.rememberManualTrack(false, "新音轨", "en", rawLabel = "新音轨", channels = 6)

        val selected = viewModel.state.value.rememberedPrefs
        assertEquals("新音轨", selected?.audioTrack?.rawLabel)
        assertEquals(6, selected?.audioTrack?.channels)
        assertEquals(true, selected?.subtitleDisabled)
        advanceUntilIdle()
    }


    @Test
    fun `播放页始终使用构造时绑定的上报器`() = runTest {
        val originalReporter = RecordingPlaybackRepository()
        val otherReporter = RecordingPlaybackRepository()
        val playback = RecordingPlaybackRepository().apply { sessionReporterOverride = originalReporter }
        val viewModel = viewModel(playback, FakeSettingsRepository(AppSettings()))
        advanceUntilIdle()

        // 模拟用户切换服务器/账号，之后读取仓储的当前会话会拿到另一个上报器。
        playback.sessionReporterOverride = otherReporter
        viewModel.onStarted(1_000)
        viewModel.onProgress(2_000)
        viewModel.onStopped(3_000)
        advanceUntilIdle()

        // appScope 与 Main 队列独立；此处约束归属与完整事件，不约束完成顺序。
        assertEquals(3, originalReporter.reports.size)
        assertEquals(
            setOf(
                ReportCall("started", 1_000, PlayMethod.DirectPlay, null),
                ReportCall("progress", 2_000, PlayMethod.DirectPlay, null),
                ReportCall("stopped", 3_000, PlayMethod.DirectPlay, null),
            ),
            originalReporter.reports.toSet(),
        )
        assertEquals(emptyList<ReportCall>(), otherReporter.reports)
        assertEquals(emptyList<ReportCall>(), playback.reports)
    }


    @Test
    fun latePlaybackCallbacksCannotOverwriteTheFinalStopDuringNavigation() = runTest {
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()))
        advanceUntilIdle()

        vm.onStarted(1_000)
        vm.onStopped(3_000)
        vm.onProgress(2_000, isPaused = true)
        vm.onStarted(1_000)
        vm.onStopped(2_000)
        advanceUntilIdle()

        assertEquals(listOf(
            ReportCall("started", 1_000, PlayMethod.DirectPlay, null),
            ReportCall("stopped", 3_000, PlayMethod.DirectPlay, null),
        ), playback.reports)
    }


    @Test
    fun exitingDuringASlowLineOrVersionChangeReportsOnlyTheFinalPosition() = runTest {
        for (changeVersion in listOf(false, true)) {
            val initial = plan("https://line-a.example").copy(mediaSourceId = "hd", playSessionId = "original")
            val playback = RecordingPlaybackRepository(initial)
            val vm = viewModel(playback, FakeSettingsRepository(AppSettings()))
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            playback.planGate = gate
            playback.ignorePlanCancellation = true
            playback.nextPlan = initial.copy(playSessionId = "late", mediaSourceId = if (changeVersion) "uhd" else "hd")
            if (changeVersion) vm.selectMediaVersion("uhd", 20_000L) else vm.retryNextLine(20_000L)
            advanceUntilIdle()
            assertEquals(2, playback.calls.size)
            assertEquals(initial, vm.state.value.data)
            if (changeVersion) vm.onFinished(60_000L) else vm.onStopped(25_000L)
            assertFalse(vm.state.value.changingStream)
            gate.complete(Unit)
            advanceUntilIdle()
            vm.retryNextLine(21_000L)
            advanceUntilIdle()
            assertEquals(2, playback.calls.size)
            assertEquals(initial, vm.state.value.data)
            assertEquals(listOf(ReportCall("stopped", if (changeVersion) 60_000L else 25_000L,
                PlayMethod.DirectPlay, "original")), playback.reports)
        }
    }

    @Test
    fun localPlaybackCoveredByCastReopensOnlyOnReentryAndKeepsPauseAndPosition() = runTest {
        val original = plan("https://line-a.example").copy(mediaSourceId = "hd", playSessionId = "original")
        val playback = RecordingPlaybackRepository(original)
        val vm = viewModel(playback, FakeSettingsRepository(), startPositionMs = 0L)
        vm.onScreenAttached()
        advanceUntilIdle()
        assertEquals(1, playback.calls.size)
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.selectMediaVersion("uhd", 18_000L)
        runCurrent()
        assertTrue(vm.state.value.versionSwitching)
        vm.onScreenDetached(19_000L, playWhenReady = false)
        gate.complete(Unit)
        vm.retryNextLine(1_000L, original)
        advanceUntilIdle()
        assertNull(vm.state.value.data)
        assertFalse(vm.state.value.versionSwitching)
        assertFalse(PlaybackContinuity(vm.resumeWhenReady).playWhenReady)
        assertEquals(2, playback.calls.size)

        playback.nextPlan = original.copy(playSessionId = "resumed", startPositionMs = 19_000L)
        vm.onScreenAttached()
        vm.onScreenAttached()
        advanceUntilIdle()
        assertEquals(3, playback.calls.size)
        assertEquals(PlanCall(ITEM_ID, 19_000L, null, "hd"), playback.calls.last())
        vm.onStarted(19_000L)
        vm.retryNextLine(20_000L)
        advanceUntilIdle()
        assertEquals(PlanCall(ITEM_ID, 20_000L, original.lineBaseUrl, "hd"), playback.calls.last())
        vm.onStopped(21_000L)
        vm.onScreenDetached(19_000L, playWhenReady = true)
        vm.onScreenAttached()
        advanceUntilIdle()
        assertEquals(4, playback.calls.size)
        assertEquals(listOf(
            ReportCall("stopped", 19_000L, PlayMethod.DirectPlay, "original"),
            ReportCall("started", 19_000L, PlayMethod.DirectPlay, "resumed"),
            ReportCall("stopped", 21_000L, PlayMethod.DirectPlay, "resumed"),
        ), playback.reports)
    }

    @Test
    fun versionAndAudioChangesCannotCancelAPendingLineRetryOrUseTheFailedClock() = runTest {
        for (fails in listOf(false, true)) {
            val original = plan("https://line-a.example").copy(startPositionMs = 17_000L, mediaSourceId = "hd")
            val playback = RecordingPlaybackRepository(original)
            val settings = FakeSettingsRepository(AppSettings(audioPassthrough = true))
            val vm = viewModel(playback, settings,
                playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined))
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            playback.planGate = gate
            if (fails) playback.planFailure = NovumError.Network()
            vm.retryNextLine(17_000L, original)
            runCurrent()
            assertTrue(vm.state.value.changingStream)
            assertEquals(17_000L, vm.state.value.lineRetryPositionMs)
            assertFalse(vm.state.value.versionSwitching)
            vm.selectMediaVersion("uhd", 0L, original)
            vm.setAudioPassthrough(false, 0L)
            runCurrent()
            assertTrue(vm.state.value.audioPassthrough)
            assertTrue(settings.settings.first().audioPassthrough)
            assertEquals(2, playback.calls.size)
            assertEquals(PlanCall(ITEM_ID, 17_000L, original.lineBaseUrl, "hd"), playback.calls.last())

            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.state.value.changingStream)
            if (fails) {
                assertTrue(vm.state.value.plan is UiState.Error)
                playback.planFailure = null
                vm.retryPlayback(17_000L, original, showLoading = true)
                advanceUntilIdle()
            }
            // The same URL and plan still start a fresh attempt and release the version controls.
            assertEquals(original, vm.state.value.data)
            assertEquals(1, vm.state.value.playbackAttempt)
            playback.nextPlan = original.copy(mediaSourceId = "uhd", startPositionMs = 18_000L)
            vm.selectMediaVersion("uhd", 18_000L)
            advanceUntilIdle()
            assertEquals(PlanCall(ITEM_ID, 18_000L, null, "uhd"), playback.calls.last())
            assertEquals(playback.nextPlan, vm.state.value.data)
        }
    }

    @Test
    fun localVersionChangeUsesTheLastPositionForBothSessionsAndLeavesRoomTimeAlone() = runTest {
        for (latest in listOf(27_000L, 12_000L, 0L, null)) {
            val original = plan().copy(mediaSourceId = "hd", playSessionId = "old")
            val playback = RecordingPlaybackRepository(original)
            val vm = viewModel(playback, FakeSettingsRepository())
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            playback.planGate = gate
            playback.nextPlan = original.copy(mediaSourceId = "uhd", playSessionId = "new", startPositionMs = 17_000L)
            var position = 17_000L
            if (latest == null) vm.selectMediaVersion("uhd", position, original)
            else vm.selectMediaVersion("uhd", position, original) { position }
            runCurrent()
            assertTrue(vm.state.value.versionSwitching)
            assertEquals(PlanCall(ITEM_ID, 17_000L, null, "uhd"), playback.calls.last())
            position = latest ?: 22_000L
            gate.complete(Unit)
            advanceUntilIdle()
            val expected = latest ?: 17_000L
            val next = requireNotNull(vm.state.value.data)
            assertEquals(playback.nextPlan.copy(startPositionMs = expected), next)
            assertEquals(2, playback.calls.size)
            vm.onProgress(0L, activePlan = original)
            vm.onStarted(next.startPositionMs)
            advanceUntilIdle()
            assertEquals(listOf(
                ReportCall("stopped", expected, PlayMethod.DirectPlay, "old"),
                ReportCall("started", expected, PlayMethod.DirectPlay, "new"),
            ), playback.reports)
        }
    }

    @Test
    fun retryStartsAndReportsAtTheLatestSeekEvenWhenTheNewStreamIsNotYetSeekable() = runTest {
        val original = plan("https://line-a.example").copy(mediaSourceId = "hd", playSessionId = "old")
        val playback = RecordingPlaybackRepository(original)
        val vm = viewModel(playback, FakeSettingsRepository())
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        playback.nextPlan = original.copy(playSessionId = "new", startPositionMs = 17_000L)
        vm.retryNextLine(17_000L)
        runCurrent()
        assertTrue(vm.seekDuringLineRetry(27_000L))
        assertTrue(vm.seekDuringLineRetry(22_000L))
        vm.onProgress(0L, activePlan = original)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, playback.calls.size)
        assertFalse(vm.seekDuringLineRetry(32_000L))
        val next = requireNotNull(vm.state.value.data)
        assertEquals(playback.nextPlan.copy(startPositionMs = 22_000L), next)
        vm.onStarted(next.startPositionMs)
        vm.onStopped(next.startPositionMs)
        advanceUntilIdle()
        assertEquals(listOf(
            ReportCall("stopped", 22_000L, PlayMethod.DirectPlay, "old"),
            ReportCall("started", 22_000L, PlayMethod.DirectPlay, "new"),
            ReportCall("stopped", 22_000L, PlayMethod.DirectPlay, "new"),
        ), playback.reports)
    }

    @Test
    fun aRetryWithANewlyKnownDurationBoundsTheStartAndTheOutgoingReport() = runTest {
        for (seek in listOf(false, true)) {
            val original = plan().copy(durationMs = null, playSessionId = "old")
            val playback = RecordingPlaybackRepository(original)
            val vm = viewModel(playback, FakeSettingsRepository())
            advanceUntilIdle()
            val start = if (seek) 51_000L else 61_000L
            playback.nextPlan = original.copy(durationMs = 60_000L, startPositionMs = start, playSessionId = "new")
            val gate = CompletableDeferred<Unit>()
            playback.planGate = gate
            vm.retryNextLine(start)
            runCurrent()
            if (seek) assertTrue(vm.seekDuringLineRetry(61_000L))
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(60_000L, vm.state.value.data?.startPositionMs)
            assertEquals(listOf(ReportCall("stopped", 60_000L, PlayMethod.DirectPlay, "old")), playback.reports)
        }
    }

    @Test
    fun networkRefreshPreparesAnotherAttemptEvenWhenTheReturnedPlanAndUrlAreIdentical() = runTest {
        val same = plan().copy(startPositionMs = 120_000, mediaSourceId = "source-1")
        val playback = RecordingPlaybackRepository(same)
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()))
        advanceUntilIdle()

        vm.retryPlayback(120_000, same)
        advanceUntilIdle()

        assertEquals(same, vm.state.value.data)
        assertEquals(1, vm.state.value.playbackAttempt)
        assertEquals(2, playback.calls.size)
    }


    @Test
    fun changingDanmuEpisodeClearsThePreviousSourceWhileLoadingAndAfterFailure() = runTest {
        val oldComments = listOf(DanmuComment("old episode", 1_000L, 1))
        val pending = CompletableDeferred<NovumResult<List<DanmuComment>>>()
        val repository = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun comments(episodeId: String): NovumResult<List<DanmuComment>> =
                if (episodeId == "first") NovumResult.Success(oldComments) else pending.await()
        }
        val vm = viewModel(
            RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(danmuEnabled = true)),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            danmuRepository = repository,
        )
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("first", "First"))
        advanceUntilIdle()
        assertEquals(oldComments, vm.state.value.danmu.comments)

        vm.selectDanmuEpisode(DanmuEpisode("second", "Second"))
        runCurrent()
        assertEquals(DanmuLoad.Loading, vm.state.value.danmu.load)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
        pending.complete(NovumResult.Failure(NovumError.Network()))
        advanceUntilIdle()
        assertTrue(vm.state.value.danmu.load is DanmuLoad.Failed)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
    }


    @Test
    fun returningToAutomaticDanmuMatchingClearsTheOldManualSourceWhenUnmatched() = runTest {
        val repository = object : DanmuRepository by NoopDanmuRepository {
            override suspend fun comments(episodeId: String) =
                NovumResult.Success(listOf(DanmuComment("manual episode", 1_000L, 1)))
        }
        val vm = viewModel(
            RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(danmuEnabled = true)),
            playbackPrefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined),
            danmuRepository = repository,
        )
        advanceUntilIdle()
        vm.selectDanmuEpisode(DanmuEpisode("manual", "Manual"))
        advanceUntilIdle()
        assertTrue(vm.state.value.danmu.comments.isNotEmpty())

        vm.useDanmuAutoMatch()
        advanceUntilIdle()

        assertEquals(DanmuLoad.Unmatched, vm.state.value.danmu.load)
        assertTrue(vm.state.value.danmu.comments.isEmpty())
    }


    @Test
    fun seekDirectionsChangeIndependentlyInBothSnapshotsAndPersistWithoutReloadingPlayback() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings(seekBackStepSeconds = 15, seekForwardStepSeconds = 10, subtitleWeight = 2))
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        assertEquals(15, vm.state.value.seekBackStepSeconds)
        assertEquals(10, vm.state.value.seekForwardStepSeconds)
        vm.setSeekBackStepSeconds(30)
        assertEquals(30, vm.state.value.seekBackStepSeconds)
        assertEquals(10, vm.state.value.seekForwardStepSeconds)
        assertEquals(30, vm.state.value.playbackSettings.seekBackStepSeconds)
        advanceUntilIdle()
        assertEquals(30, settings.settings.first().seekBackStepSeconds)
        assertEquals(10, settings.settings.first().seekForwardStepSeconds)
        assertEquals(2, settings.settings.first().subtitleWeight)
        assertEquals(1, playback.calls.size)
        vm.load(startOverrideMs = 25_000)
        advanceUntilIdle()
        assertEquals(30, vm.state.value.seekBackStepSeconds)
        assertEquals(10, vm.state.value.seekForwardStepSeconds)
    }


    @Test
    fun externalGlobalSeekStepChangesPropagateIndependentlyWithoutAPlanRequest() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings(seekBackStepSeconds = 5, seekForwardStepSeconds = 10))
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        settings.update { it.copy(seekBackStepSeconds = 60, seekForwardStepSeconds = 30) }
        advanceUntilIdle()
        assertEquals(60, vm.state.value.seekBackStepSeconds)
        assertEquals(30, vm.state.value.seekForwardStepSeconds)
        assertEquals(60, vm.state.value.playbackSettings.seekBackStepSeconds)
        assertEquals(30, vm.state.value.playbackSettings.seekForwardStepSeconds)
        assertEquals(1, playback.calls.size)
    }


    @Test
    fun earlierSeekStepWritesCannotRewindTheLatestPreviewOrTheLiveControls() = runTest {
        for (back in listOf(true, false)) {
            val store = FakeSettingsRepository(AppSettings(seekBackStepSeconds = 5, seekForwardStepSeconds = 5))
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            val settings = object : SettingsRepository by store {
                private var saves = 0
                override suspend fun update(transform: (AppSettings) -> AppSettings) {
                    if (++saves == 1) first.await() else second.await()
                    store.update(transform)
                }
            }
            val playback = RecordingPlaybackRepository()
            val vm = viewModel(playback, settings)
            advanceUntilIdle()
            val change = if (back) vm::setSeekBackStepSeconds else vm::setSeekForwardStepSeconds
            change(10)
            runCurrent()
            change(15)
            runCurrent()
            first.complete(Unit)
            runCurrent()
            fun assertSteps(backSeconds: Int, forwardSeconds: Int) {
                val state = vm.state.value
                assertEquals(backSeconds, state.seekBackStepSeconds)
                assertEquals(forwardSeconds, state.seekForwardStepSeconds)
                assertEquals(backSeconds, state.playbackSettings.seekBackStepSeconds)
                assertEquals(forwardSeconds, state.playbackSettings.seekForwardStepSeconds)
            }
            if (back) assertSteps(15, 5) else assertSteps(5, 15)
            // 反方向的全局修改仍应实时生效。
            store.update { if (back) it.copy(seekForwardStepSeconds = 30) else it.copy(seekBackStepSeconds = 30) }
            runCurrent()
            if (back) assertSteps(15, 30) else assertSteps(30, 15)
            second.complete(Unit)
            advanceUntilIdle()
            val saved = store.settings.first()
            assertEquals(15, if (back) saved.seekBackStepSeconds else saved.seekForwardStepSeconds)
            assertSteps(saved.seekBackStepSeconds, saved.seekForwardStepSeconds)
            store.update { it.copy(seekBackStepSeconds = 60, seekForwardStepSeconds = 60) }
            advanceUntilIdle()
            assertSteps(60, 60)
            assertEquals(1, playback.calls.size)
        }
    }

    @Test
    fun independentSeekStepsDoNotRevertWhenReloadReadsAnOlderSnapshot() = runTest {
        val vm = viewModel(RecordingPlaybackRepository(), StaleSettingsRepository(playbackSpeed = 1f))
        advanceUntilIdle()
        vm.setSeekBackStepSeconds(30)
        vm.setSeekForwardStepSeconds(15)
        advanceUntilIdle()
        vm.load(startOverrideMs = 25_000)
        advanceUntilIdle()
        assertEquals(30, vm.state.value.seekBackStepSeconds)
        assertEquals(15, vm.state.value.seekForwardStepSeconds)
    }


    @Test
    fun parallelBufferingSyncsWithGlobalSettingsAndReloadsAtTheCurrentPosition() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings(parallelBuffering = false, subtitleSize = 4))
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        assertEquals(false, vm.state.value.playbackSettings.parallelBuffering)
        settings.update { it.copy(parallelBuffering = true) }
        advanceUntilIdle()
        assertEquals(true, vm.state.value.playbackSettings.parallelBuffering)
        vm.setPlaybackSettings(vm.state.value.playbackSettings.copy(parallelBuffering = false),
            25_000, vm.state.value.data)
        advanceUntilIdle()
        assertEquals(false, settings.settings.first().parallelBuffering)
        assertEquals(4, settings.settings.first().subtitleSize)
        assertEquals(25_000L, playback.calls.last().startPositionMs)
        vm.load(startOverrideMs = 25_000)
        advanceUntilIdle()
        assertEquals(false, vm.state.value.playbackSettings.parallelBuffering)
        assertEquals(3, playback.calls.size)
    }

    @Test
    fun parallelBufferPolicyReloadsEvenWhenItsObserverReceivesTheSaveBeforeUpdateReturns() = runTest {
        val saved = FakeSettingsRepository(AppSettings(parallelBuffering = true))
        val settings = object : SettingsRepository {
            override val settings = saved.settings
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                saved.update(transform)
                yield()
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, settings)
        advanceUntilIdle()

        vm.setPlaybackSettings(vm.state.value.playbackSettings.copy(parallelBuffering = false),
            25_000L, vm.state.value.data)
        advanceUntilIdle()

        assertFalse(vm.state.value.playbackSettings.parallelBuffering)
        assertEquals(2, playback.calls.size)
        assertEquals(25_000L, playback.calls.last().startPositionMs)
    }


    @Test
    fun episodeMarkersAreRestoredForTheWholeSeriesAndUsedForTheNextEpisodesIntroSkip() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, mediaSourceId = "episode-version", introEndMs = 80_000L)
        // Saved markers work with the default automatic switch, without the legacy fixed-length option.
        val savedSettings = AppSettings(skipIntro = false)
        val first = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(savedSettings),
            playbackPrefs = prefs, media = episodeMedia("series-1"))
        advanceUntilIdle()
        assertEquals(80_000L, first.state.value.introEndMs)
        first.setOutroStartMarker(1_200_000L)
        advanceUntilIdle()

        val nextPlayback = RecordingPlaybackRepository()
        val second = viewModel(nextPlayback, FakeSettingsRepository(savedSettings), playbackPrefs = prefs,
            media = episodeMedia("series-1"), routeItemId = "ep-2")
        advanceUntilIdle()
        assertEquals(80_000L, nextPlayback.calls.single().startPositionMs)
        assertEquals(80_000L, second.state.value.introEndMs)
        assertEquals(1_200_000L, second.state.value.outroStartMs)
        assertNull(prefs.get("ep-2"))
        assertEquals("episode-version", prefs.get(ITEM_ID)?.mediaSourceId)

        second.setIntroEndMarker(90_000L)
        advanceUntilIdle()
        first.load()
        advanceUntilIdle()
        assertEquals(90_000L, first.state.value.introEndMs)
        val differentSeries = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(savedSettings),
            playbackPrefs = prefs, media = episodeMedia("series-2"), routeItemId = "different-episode")
        advanceUntilIdle()
        assertNull(differentSeries.state.value.introEndMs)
        assertNull(differentSeries.state.value.outroStartMs)
    }


    @Test
    fun noMarkerNeverUsesAnObsoleteFixedIntroEvenWhenTheCombinedSwitchIsOn() = runTest {
        for (enabled in listOf(true, false)) {
            for (resume in listOf(0L, 12_000L)) {
                val playback = RecordingPlaybackRepository()
                val settings = FakeSettingsRepository(AppSettings(
                    autoSkipMarkers = enabled, skipIntro = true, skipIntroSeconds = 120,
                ))
                val vm = viewModel(playback, settings, media = resumedMedia(resume))
                advanceUntilIdle()

                assertNull(vm.state.value.introEndMs)
                assertNull(vm.state.value.outroStartMs)
                assertEquals("No saved marker (switch=$enabled, resume=$resume)",
                    resume, playback.calls.single().startPositionMs)
            }
        }
    }


    @Test
    fun disablingTheCombinedSwitchKeepsTheResumePositionEvenWithASharedMarker() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, introEndMs = 80_000L)
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings(autoSkipMarkers = false, skipIntro = true))
        val vm = viewModel(playback, settings, playbackPrefs = prefs, media = episodeMedia("series"))
        advanceUntilIdle()

        assertEquals(80_000L, vm.state.value.introEndMs)
        assertEquals(0L, playback.calls.single().startPositionMs)
    }


    @Test
    fun markerSkipSwitchSyncsBetweenGlobalSettingsAndDrawerWithoutReplanning() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings(subtitleSize = 4, seekForwardStepSeconds = 30, seekBackStepSeconds = 15))
        val vm = viewModel(playback, settings)
        advanceUntilIdle()

        settings.update { it.copy(autoSkipMarkers = false) }
        advanceUntilIdle()
        assertFalse(vm.state.value.playbackSettings.autoSkipMarkers)
        vm.setPlaybackSettings(vm.state.value.playbackSettings.copy(autoSkipMarkers = true),
            25_000L, vm.state.value.data)
        advanceUntilIdle()
        assertTrue(settings.settings.first().autoSkipMarkers)
        assertEquals(4, settings.settings.first().subtitleSize)
        assertEquals(30, settings.settings.first().seekForwardStepSeconds)
        assertEquals(15, settings.settings.first().seekBackStepSeconds)
        assertEquals(1, playback.calls.size)
        assertEquals(0, vm.state.value.playbackAttempt)
    }


    @Test
    fun aPendingLoadCannotOverwriteTheNewerGlobalMarkerSkipSwitch() = runTest {
        val playback = RecordingPlaybackRepository()
        val settings = FakeSettingsRepository(AppSettings())
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.load(startOverrideMs = 25_000L)
        runCurrent()
        settings.update { it.copy(autoSkipMarkers = false) }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.value.playbackSettings.autoSkipMarkers)
        assertEquals(25_000L, playback.calls.last().startPositionMs)
        assertEquals(2, playback.calls.size)
    }


    @Test
    fun aDelayedPlanCannotRestoreAMarkerClearedWhileItWasPending() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()), playbackPrefs = prefs,
            media = episodeMedia("series"))
        advanceUntilIdle()
        vm.setIntroEndMarker(80_000L)
        vm.setOutroStartMarker(1_200_000L)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.load(startOverrideMs = 30_000L)
        runCurrent()
        vm.setIntroEndMarker(null)
        vm.setOutroStartMarker(1_300_000L)
        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.introEndMs)
        assertEquals(1_300_000L, vm.state.value.outroStartMs)
        val shared = prefs.getMarkers(checkNotNull(prefs.markerScope("next-episode", "series")))
        assertEquals(ItemPlaybackPrefsStore.PlaybackMarkers(null, 1_300_000L), shared)
        assertEquals(30_000L, playback.calls.last().startPositionMs)
    }


    @Test
    fun unavailableRememberedVersionFallsBackButExplicitVersionIsStillRequested() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, mediaSourceId = "old")
        val media = object : MediaRepository by EmptyMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                val item = (resumedMedia(0L).detail(itemId) as NovumResult.Success).value
                return NovumResult.Success(item.copy(versions = listOf(MediaVersionOption("available"))))
            }
        }
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "available"))
        val settings = FakeSettingsRepository()
        viewModel(playback, settings, playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        assertNull(playback.calls.single().mediaSourceId)

        viewModel(playback, settings, mediaSourceId = "old", playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        assertEquals("old", playback.calls.last().mediaSourceId)
    }

    @Test
    fun loadAndLineRetryPreservePositionAndSelectedVersion() = runTest {
        val initial = plan(lineBaseUrl = "https://line-a.example")
        val playback = RecordingPlaybackRepository(initial)
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()), mediaSourceId = "source-4k")
        advanceUntilIdle()

        vm.load(startOverrideMs = 123_456L)
        advanceUntilIdle()
        assertEquals(2, playback.calls.size)
        assertEquals(123_456L, playback.calls.last().startPositionMs)
        assertEquals("source-4k", playback.calls.last().mediaSourceId)
        assertEquals(PlayMethod.DirectPlay, vm.state.value.data?.method)

        vm.retryNextLine(234_567L, vm.state.value.data)
        advanceUntilIdle()
        assertEquals("https://line-a.example", playback.calls.last().excludeLine)
        assertEquals("source-4k", playback.calls.last().mediaSourceId)
        assertEquals(234_567L, playback.calls.last().startPositionMs)
        assertEquals(PlayMethod.DirectPlay, vm.state.value.data?.method)
    }

    @Test
    fun askVersionUsesOnlyAvailableEpisodeChoicesAndSavesTheTargetWithoutOverwritingTracks() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update("ep-2", mediaSourceId = "uhd", subtitleDisabled = true)
        prefs.update("ep-3", mediaSourceId = "gone")
        val versions = listOf(MediaVersionOption("hd"), MediaVersionOption("uhd"))
        val rows = listOf(episode(ITEM_ID, 1), episode("ep-2", 2), episode("ep-3", 3)).map { it.copy(versions = versions) }
        val media = seasonMedia(rows) { error("Versions already supplied by the season") }
        val settings = FakeSettingsRepository(AppSettings(versionStrategy = "ask"))
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "hd"))
        val vm = viewModel(playback, settings, playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        assertEquals(mapOf("ep-2" to "uhd"), vm.state.value.rememberedEpisodeVersions)
        assertNull(prefs.get(ITEM_ID))
        vm.rememberEpisodeVersion("ep-2", "hd")
        vm.rememberEpisodeVersion("ep-2", "removed")
        vm.rememberEpisodeVersion("unrelated", "uhd")
        advanceUntilIdle()
        assertEquals(ItemPlaybackPrefsStore.ItemPrefs("ep-2", mediaSourceId = "hd", subtitleDisabled = true), prefs.get("ep-2"))
        assertNull(prefs.get("unrelated"))
        assertEquals("gone", prefs.get("ep-3")?.mediaSourceId)
        assertEquals(1, playback.calls.size)
        viewModel(playback, settings, playbackPrefs = prefs, media = media, routeItemId = "ep-2")
        advanceUntilIdle()
        assertEquals("hd", playback.calls.last().mediaSourceId)
    }

    /** UHDNOW 的分集列表与每集的资源是分开的，普通起播无需逐集请求资源。 */
    private fun seasonMedia(
        rows: List<Episode> = listOf(episode(ITEM_ID, 1), episode("ep-2", 2), episode("ep-3", 3)),
        versions: suspend (String) -> NovumResult<List<MediaVersionOption>>,
    ) = object : MediaRepository by episodeMedia("series") {
        override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
            (episodeMedia("series").detail(itemId) as NovumResult.Success).let {
                NovumResult.Success(it.value.copy(seasonIndex = 1))
            }
        override suspend fun seasons(seriesId: String) = NovumResult.Success(listOf(Season("season", "S1", 1, rows.size)))
        override suspend fun episodes(seriesId: String, seasonId: String?) = NovumResult.Success(rows)
        override suspend fun episodeVersions(episodeId: String) = versions(episodeId)
    }

    @Test
    fun uhdEpisodeAssetsLoadOnlyOnDemandAndSurviveALineRetryAndRepeatClicks() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update("ep-2", mediaSourceId = "uhd", subtitleDisabled = true)
        val calls = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val versions = listOf(MediaVersionOption("hd"), MediaVersionOption("uhd"))
        val media = seasonMedia { id -> calls += id; gate.await(); NovumResult.Success(versions) }
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "current"))
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings(versionStrategy = "ask")), playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        assertEquals("ep-2", vm.state.value.nextEpisodeId)
        assertTrue(vm.state.value.episodes.all { it.versions.isEmpty() })
        assertNull(vm.loadEpisodeVersionChoice(ITEM_ID))
        assertNull(vm.loadEpisodeVersionChoice("unrelated"))
        assertTrue(calls.isEmpty())
        val first = async { vm.loadEpisodeVersionChoice("ep-2") }
        val repeated = async { vm.loadEpisodeVersionChoice("ep-2") }
        runCurrent()
        assertEquals(listOf("ep-2"), calls)
        first.cancel()
        vm.retryNextLine(18_000L)
        runCurrent()
        assertEquals(18_000L, playback.calls.last().startPositionMs)
        gate.complete(Unit)
        advanceUntilIdle()
        val choice = EpisodeVersionChoice(episode("ep-2", 2).copy(versions = versions), "uhd")
        assertEquals(choice, repeated.await())
        assertEquals(choice.episode, vm.state.value.episodes[1])
        assertTrue(vm.state.value.episodes[2].versions.isEmpty())
        assertEquals(mapOf("ep-2" to "uhd"), vm.state.value.rememberedEpisodeVersions)
        assertEquals(choice, vm.loadEpisodeVersionChoice("ep-2"))
        vm.rememberEpisodeVersion("ep-2", "hd")
        advanceUntilIdle()
        assertEquals("hd", vm.loadEpisodeVersionChoice("ep-2")?.rememberedSourceId)
        assertEquals(listOf("ep-2"), calls)
        assertEquals(ItemPlaybackPrefsStore.ItemPrefs("ep-2", mediaSourceId = "hd", subtitleDisabled = true), prefs.get("ep-2"))
    }

    @Test
    fun emptyFailedAndSingleVersionLookupsAllowDirectPlaybackAndStalePreferencesAreIgnored() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update("ep-2", mediaSourceId = "gone")
        var calls = 0
        val media = seasonMedia { id ->
            if (id == "ep-3") NovumResult.Success(listOf(MediaVersionOption("only")))
            else when (++calls) {
                1 -> NovumResult.Success(emptyList())
                2 -> NovumResult.Failure(NovumError.Network())
                3 -> throw java.io.IOException("offline")
                else -> NovumResult.Success(listOf(MediaVersionOption("hd"), MediaVersionOption("uhd")))
            }
        }
        val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(versionStrategy = "ask")),
            playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        repeat(3) { assertEquals(EpisodeVersionChoice(episode("ep-2", 2), null), vm.loadEpisodeVersionChoice("ep-2")) }
        val choice = requireNotNull(vm.loadEpisodeVersionChoice("ep-2"))
        assertEquals(2, choice.episode.versions.size)
        assertNull(choice.rememberedSourceId)
        assertTrue(vm.state.value.rememberedEpisodeVersions.isEmpty())
        assertEquals("gone", prefs.get("ep-2")?.mediaSourceId)
        assertEquals("only", vm.loadEpisodeVersionChoice("ep-3")?.episode?.versions?.single()?.sourceId)
        assertEquals("only", vm.state.value.episodes[2].versions.single().sourceId)
    }

    @Test
    fun dismissingOrLeavingPlaybackCancelsThePendingEpisodeLookup() = runTest {
        var cancelled = 0
        val media = seasonMedia { try { awaitCancellation() } finally { cancelled++ } }
        val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(versionStrategy = "ask")), media = media)
        advanceUntilIdle()
        val dismissed = async { vm.loadEpisodeVersionChoice("ep-2") }
        runCurrent()
        dismissed.cancel()
        runCurrent()
        assertEquals(1, cancelled)
        val leaving = async { vm.loadEpisodeVersionChoice("ep-2") }
        runCurrent()
        vm.onStopped(17_000L)
        advanceUntilIdle()
        assertNull(leaving.await())
        assertEquals(2, cancelled)
        assertNull(vm.loadEpisodeVersionChoice("ep-2"))
        assertTrue(vm.state.value.episodes[1].versions.isEmpty())
    }

    @Test
    fun slowSeasonRefreshKeepsVersionsLoadedByHandWhileTheNewListWasPending() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update("ep-2", mediaSourceId = "uhd")
        val versions = listOf(MediaVersionOption("hd"), MediaVersionOption("uhd"))
        val gate = CompletableDeferred<Unit>()
        val base = seasonMedia { NovumResult.Success(versions) }
        val media = object : MediaRepository by base {
            var initial = true
            override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> {
                if (initial) {
                    initial = false
                    return base.episodes(seriesId, seasonId)
                }
                gate.await()
                return NovumResult.Success(listOf(episode(ITEM_ID, 1), episode("ep-2", 2).copy(progressMs = 8_000L)))
            }
        }
        val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(versionStrategy = "ask")),
            playbackPrefs = prefs, media = media)
        advanceUntilIdle()
        vm.load()
        runCurrent()
        assertEquals("uhd", vm.loadEpisodeVersionChoice("ep-2")?.rememberedSourceId)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(episode(ITEM_ID, 1), episode("ep-2", 2).copy(progressMs = 8_000L, versions = versions)),
            vm.state.value.episodes)
        assertEquals(mapOf("ep-2" to "uhd"), vm.state.value.rememberedEpisodeVersions)
    }

    @Test
    fun aLateEpisodeResponseCannotReplaceANewerChoiceAfterChangingTargetOrReloading() = runTest {
        for (reload in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            var calls = 0
            val media = seasonMedia { id ->
                if (id == "ep-2" && ++calls == 1) {
                    withContext(NonCancellable) { gate.await() }
                    NovumResult.Success(listOf(MediaVersionOption("old")))
                } else NovumResult.Success(listOf(MediaVersionOption("new")))
            }
            val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(versionStrategy = "ask")), media = media)
            advanceUntilIdle()
            val pending = async { vm.loadEpisodeVersionChoice("ep-2") }
            runCurrent()
            if (reload) {
                vm.load()
                advanceUntilIdle()
            } else {
                assertEquals("ep-3", vm.loadEpisodeVersionChoice("ep-3")?.episode?.id)
            }
            assertEquals("new", vm.loadEpisodeVersionChoice("ep-2")?.episode?.versions?.single()?.sourceId)
            gate.complete(Unit)
            advanceUntilIdle()
            assertNull(pending.await())
            assertEquals("new", vm.state.value.episodes[1].versions.single().sourceId)
        }
    }

    @Test
    fun routeAndPassiveRoomVersionChangesKeepTheManualChoiceForLaterPlayback() = runTest {
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        prefs.update(ITEM_ID, mediaSourceId = "personal", subtitleDisabled = true)
        val saved = prefs.get(ITEM_ID)
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "route"))
        val settings = FakeSettingsRepository()
        val vm = viewModel(playback, settings, mediaSourceId = "route", playbackPrefs = prefs)
        advanceUntilIdle()
        assertEquals("route", playback.calls.single().mediaSourceId)
        assertEquals(saved, prefs.get(ITEM_ID))
        playback.nextPlan = plan().copy(mediaSourceId = "room")
        vm.selectMediaVersion("room", 17_000L, rememberSelection = false)
        advanceUntilIdle()
        assertEquals("room", vm.state.value.data?.mediaSourceId)
        assertEquals(saved, vm.state.value.rememberedPrefs)
        assertEquals(saved, prefs.get(ITEM_ID))
        vm.load()
        advanceUntilIdle()
        assertEquals("room", playback.calls.last().mediaSourceId)
        viewModel(playback, settings, playbackPrefs = prefs)
        advanceUntilIdle()
        assertEquals("personal", playback.calls.last().mediaSourceId)
    }

    @Test
    fun mediaVersionSwitchPersistsVersionAndResumesAtRequestedPosition() = runTest {
        val playback = RecordingPlaybackRepository(plan())
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()), playbackPrefs = prefs)
        advanceUntilIdle()

        vm.selectMediaVersion("source-1080p", 80_000L)
        advanceUntilIdle()

        assertEquals("source-1080p", playback.calls.last().mediaSourceId)
        assertEquals(80_000L, playback.calls.last().startPositionMs)
        assertEquals("source-1080p", prefs.get(ITEM_ID)?.mediaSourceId)
        assertEquals("source-1080p", vm.state.value.rememberedPrefs?.mediaSourceId)
    }

    @Test
    fun manualTracksReachDiskWhenThePlayerClosesImmediatelyAfterSelection() = runTest {
        val file = temporaryFolder.newFile()
        val prefs = ItemPlaybackPrefsStore(file, StandardTestDispatcher(testScheduler))
        val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(), playbackPrefs = prefs)
        advanceUntilIdle()
        vm.rememberManualTrack(false, "原声", "ja", rawLabel = "Original", channels = 6)
        vm.rememberManualTrack(true, "关闭字幕", null, disabled = true)
        vm.viewModelScope.cancel()
        advanceUntilIdle()
        val saved = checkNotNull(ItemPlaybackPrefsStore(file, Dispatchers.Unconfined).get(ITEM_ID))
        assertEquals("Original", saved.audioTrack?.rawLabel)
        assertTrue(saved.subtitleDisabled)
    }

    @Test
    fun manualLocalSubtitleSelectionPersistsWithoutReplanning() = runTest {
        val playback = RecordingPlaybackRepository(plan())
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined)
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()), playbackPrefs = prefs)
        advanceUntilIdle()
        val previousCalls = playback.calls.size

        vm.rememberManualTrack(isText = true, label = "简体中文", language = "chi", rawLabel = "Chinese", formatId = "text-1")
        advanceUntilIdle()

        assertEquals(previousCalls, playback.calls.size)
        assertEquals("text-1", prefs.get(ITEM_ID)?.subtitleTrack?.formatId)
        assertEquals("chi", prefs.get(ITEM_ID)?.subtitleTrack?.language)
    }

    @Test
    fun playbackReportsUseTheActiveDirectPlanSession() = runTest {
        val initial = plan().copy(playSessionId = "session-a")
        val playback = RecordingPlaybackRepository(initial)
        val vm = viewModel(playback, FakeSettingsRepository(AppSettings()))
        advanceUntilIdle()

        vm.onStarted(1_000L)
        vm.onProgress(2_000L, isPaused = true)
        playback.nextPlan = initial.copy(playSessionId = "session-b", startPositionMs = 3_000L)
        vm.retryNextLine(3_000L, initial)
        advanceUntilIdle()
        // The old item can still dispatch a pause before the next Compose frame.
        vm.onProgress(2_500L, isPaused = true, activePlan = initial)
        vm.onStarted(3_000L)
        vm.onProgress(4_000L, activePlan = playback.nextPlan)
        vm.onStopped(5_000L)
        advanceUntilIdle()

        assertEquals(listOf(
            ReportCall("started", 1_000L, PlayMethod.DirectPlay, "session-a"),
            ReportCall("progress", 2_000L, PlayMethod.DirectPlay, "session-a"),
            ReportCall("stopped", 3_000L, PlayMethod.DirectPlay, "session-a"),
            ReportCall("started", 3_000L, PlayMethod.DirectPlay, "session-b"),
            ReportCall("progress", 4_000L, PlayMethod.DirectPlay, "session-b"),
            ReportCall("stopped", 5_000L, PlayMethod.DirectPlay, "session-b"),
        ), playback.reports)
    }
    @Test
    fun localPlaybackPreferencesFinishSavingAfterThePlayerIsClosed() = runTest {
        val saved = FakeSettingsRepository()
        val gate = CompletableDeferred<Unit>()
        val settings = object : SettingsRepository by saved {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                gate.await()
                saved.update(transform)
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        vm.setPlaybackSpeed(1.5f)
        vm.setSubtitleSize(4)
        vm.setSubtitleWeight(0)
        vm.setSubtitleOffsetLevel(3)
        vm.setSeekBackStepSeconds(30)
        vm.setSeekForwardStepSeconds(60)
        runCurrent()
        vm.onStopped(23_000L)
        vm.viewModelScope.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        val value = saved.settings.first()
        assertEquals(1.5f, value.playbackSpeed)
        assertEquals(4, value.subtitleSize)
        assertEquals(0, value.subtitleWeight)
        assertEquals(3, value.subtitleOffsetLevel)
        assertEquals(30, value.seekBackStepSeconds)
        assertEquals(60, value.seekForwardStepSeconds)
        assertEquals(1, playback.calls.size)
    }

    @Test
    fun audioOutputSaveFinishesAfterExitWithoutRequestingANewPlan() = runTest {
        val saved = FakeSettingsRepository()
        val gate = CompletableDeferred<Unit>()
        val settings = object : SettingsRepository by saved {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                gate.await()
                saved.update(transform)
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        vm.setAudioPassthrough(false, 23_000L)
        runCurrent()
        vm.onStopped(24_000L)
        vm.viewModelScope.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(saved.settings.first().audioPassthrough)
        assertEquals(1, playback.calls.size)
        assertEquals(24_000L, playback.reports.single().positionMs)
    }

    @Test
    fun bufferingPreferenceSaveFinishesAfterExitWithoutRequestingANewPlan() = runTest {
        val saved = FakeSettingsRepository()
        val gate = CompletableDeferred<Unit>()
        val settings = object : SettingsRepository by saved {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                gate.await()
                saved.update(transform)
            }
        }
        val playback = RecordingPlaybackRepository()
        val vm = viewModel(playback, settings)
        advanceUntilIdle()
        val before = vm.state.value.playbackSettings
        vm.setPlaybackSettings(before.copy(parallelBuffering = !before.parallelBuffering,
            autoSkipMarkers = !before.autoSkipMarkers), 23_000L, vm.state.value.data)
        runCurrent()
        vm.onStopped(24_000L)
        vm.viewModelScope.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        val after = saved.settings.first()
        assertEquals(!before.parallelBuffering, after.parallelBuffering)
        assertEquals(!before.autoSkipMarkers, after.autoSkipMarkers)
        assertEquals(1, playback.calls.size)
    }

    @Test
    fun anOldEpisodeLookupCannotUseTheReplacementAccountsChoicesOrSaveTracks() = runTest {
        val holder = SessionHolder().apply { update(testSession("first")) }
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined,
            namespaceProvider = holder::playbackPrefsNamespace)
        val gate = CompletableDeferred<Unit>()
        var lookups = 0
        val media = seasonMedia {
            lookups++
            gate.await()
            NovumResult.Success(listOf(MediaVersionOption("hd"), MediaVersionOption("uhd")))
        }
        val vm = viewModel(RecordingPlaybackRepository(), FakeSettingsRepository(AppSettings(versionStrategy = "ask")),
            media = media, playbackPrefs = prefs, sessionHolder = holder)
        advanceUntilIdle()
        val pending = async { vm.loadEpisodeVersionChoice("ep-2") }
        runCurrent()
        holder.update(testSession("second"))
        prefs.update("ep-2", mediaSourceId = "uhd")
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(pending.await())
        assertTrue(vm.state.value.episodes[1].versions.isEmpty())
        assertNull(vm.loadEpisodeVersionChoice("ep-3"))
        assertEquals(1, lookups)
        vm.rememberManualTrack(false, "Old audio", "en")
        vm.rememberEpisodeVersion("ep-2", "hd")
        advanceUntilIdle()
        assertNull(prefs.get(ITEM_ID))
        assertEquals("uhd", prefs.get("ep-2")?.mediaSourceId)
    }

    @Test
    fun aVersionResponseAfterAnAccountSwitchCannotSaveIntoTheReplacementAccount() = runTest {
        val holder = SessionHolder().apply { update(testSession("first")) }
        val prefs = ItemPlaybackPrefsStore(temporaryFolder.newFile(), Dispatchers.Unconfined,
            namespaceProvider = holder::playbackPrefsNamespace)
        val playback = RecordingPlaybackRepository(plan().copy(mediaSourceId = "current"))
        val vm = viewModel(playback, FakeSettingsRepository(), playbackPrefs = prefs, sessionHolder = holder)
        advanceUntilIdle()
        val original = vm.state.value.data
        val gate = CompletableDeferred<Unit>()
        playback.planGate = gate
        vm.selectMediaVersion("new", 23_000L)
        runCurrent()
        holder.update(testSession("second"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertSame(original, vm.state.value.data)
        assertNull(prefs.get(ITEM_ID))
        assertTrue(playback.reports.isEmpty())
        vm.selectMediaVersion("other", 24_000L)
        vm.retryNextLine(25_000L)
        advanceUntilIdle()
        assertEquals(2, playback.calls.size)
    }

    @Test
    fun aQueuedInitialLoadCannotStartRequestsWithAReplacementSession() = runTest {
        val holder = SessionHolder().apply { update(testSession("first")) }
        var details = 0
        val media = object : MediaRepository by EmptyMediaRepository {
            override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
                details++
                return resumedMedia(0L).detail(itemId)
            }
        }
        val playback = RecordingPlaybackRepository()
        viewModel(playback, FakeSettingsRepository(), media = media, sessionHolder = holder)
        holder.update(testSession("second"))
        advanceUntilIdle()
        assertEquals(0, details)
        assertTrue(playback.calls.isEmpty())
    }

    @Test
    fun lateReloadAndLineRetryResponsesCannotReplaceTheOriginalSessionsPlan() = runTest {
        for (retry in listOf(false, true)) {
            val holder = SessionHolder().apply { update(testSession("first")) }
            val playback = RecordingPlaybackRepository(plan())
            val vm = viewModel(playback, FakeSettingsRepository(), sessionHolder = holder)
            advanceUntilIdle()
            val original = vm.state.value.data
            val gate = CompletableDeferred<Unit>()
            playback.planGate = gate
            if (retry) vm.retryNextLine(23_000L) else vm.load(23_000L)
            runCurrent()
            holder.update(testSession("second"))
            gate.complete(Unit)
            advanceUntilIdle()
            if (retry) assertSame(original, vm.state.value.data)
            else assertTrue(vm.state.value.plan is UiState.Loading)
            assertTrue(playback.reports.isEmpty())
            assertEquals(2, playback.calls.size)
        }
    }

    private fun testSession(user: String) = Session("https://fixture.test", "token-$user", user,
        user, "Fixture", "fixture-device")

    private fun episodeMedia(seriesId: String): MediaRepository = object : MediaRepository by EmptyMediaRepository {
        override suspend fun detail(itemId: String): NovumResult<MediaDetail> {
            val detail = (resumedMedia(0L).detail(itemId) as NovumResult.Success).value
            return NovumResult.Success(detail.copy(
                type = if (itemId == seriesId) "Series" else "Episode",
                seriesId = seriesId.takeUnless { itemId == seriesId },
            ))
        }
    }

    private fun resumedMedia(positionMs: Long): MediaRepository = object : MediaRepository by EmptyMediaRepository {
        override suspend fun detail(itemId: String): NovumResult<MediaDetail> = NovumResult.Success(MediaDetail(
            id = itemId, title = "Resume episode", type = "Movie", year = null, rating = null,
            officialRating = null, runtimeMinutes = 60, overview = null, genres = emptyList(),
            posterUrl = null, backdropUrl = null, isFavorite = false, played = false,
            resumePositionMs = positionMs, childCount = null, premiereDate = null, status = null,
            cast = emptyList(), studios = emptyList(),
        ))
    }

    private fun viewModel(
        playback: PlaybackRepository,
        settings: SettingsRepository,
        mediaSourceId: String? = null,
        playbackPrefs: ItemPlaybackPrefsStore? = null,
        appScope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        media: MediaRepository = EmptyMediaRepository,
        startPositionMs: Long? = null,
        danmuRepository: DanmuRepository = NoopDanmuRepository,
        routeItemId: String = ITEM_ID,
        externalSessionId: String? = null,
        sessionHolder: SessionHolder = SessionHolder(),
    ) = PlayerViewModel(
        dispatchers = object : DispatcherProvider by DefaultDispatcherProvider() { override val default = dispatchers.dispatcher },
        playback = playback,
        media = media,
        settings = settings,
        danmuRepository = danmuRepository,
        capability = FakeCapabilityProvider(),
        playbackPrefs = playbackPrefs ?: ItemPlaybackPrefsStore(
            File(ApplicationProvider.getApplicationContext<Context>().filesDir, "test_player_prefs.json"),
            // 真实 IO 线程会越过用例边界回补 Main 续体（UncaughtExceptionsBeforeTest
            // 偶红根因）：注入 Unconfined 让文件 IO 内联在测试协程上执行
            ioDispatcher = Dispatchers.Unconfined,
        ),
        sessionHolder = sessionHolder,
        appContext = ApplicationProvider.getApplicationContext(),
        logger = NoopNovumLogger,
        // 收尾上报用的是进程级作用域：测试里用 Unconfined 让它内联执行，避免用例
        // 跑完后还有游离协程越过用例边界
        appScope = appScope,
        savedStateHandle = SavedStateHandle(
            buildMap {
                put("itemId", routeItemId)
                externalSessionId?.let { put("externalSessionId", it) }
                startPositionMs?.let { put("startPositionMs", it) }
                mediaSourceId?.let { put("mediaSourceId", it) }
            },
        ),
    )

    /** 记录每次 plan 调用的参数。 */
    private data class PlanCall(
        val itemId: String,
        val startPositionMs: Long,
        val excludeLine: String?,
        val mediaSourceId: String?,
    )

    private data class ReportCall(
        val event: String,
        val positionMs: Long,
        val method: PlayMethod,
        val playSessionId: String?,
    )

    private class RecordingPlaybackRepository(
        plan: PlaybackPlan = plan(),
    ) : PlaybackRepository {

        val calls = mutableListOf<PlanCall>()
        val reports = mutableListOf<ReportCall>()
        var nextPlan = plan
        var sessionReporterOverride: PlaybackReporter? = null
        var planGate: CompletableDeferred<Unit>? = null
        var ignorePlanCancellation = false
        var planFailure: NovumError? = null
        val planResults = ArrayDeque<NovumResult<PlaybackPlan>>()

        override fun sessionReporter(): PlaybackReporter = sessionReporterOverride ?: this

        override suspend fun plan(
            itemId: String,
            startPositionMs: Long,
            excludeLine: String?,
            mediaSourceId: String?,
        ): NovumResult<PlaybackPlan> {
            calls += PlanCall(itemId, startPositionMs, excludeLine, mediaSourceId)
            val result = if (planResults.isNotEmpty()) planResults.removeFirst()
                else planFailure?.let { NovumResult.Failure(it) } ?: NovumResult.Success(nextPlan)
            val gate = planGate
            if (gate != null) {
                if (ignorePlanCancellation) withContext(NonCancellable) { gate.await() }
                else gate.await()
            }
            return result
        }

        override suspend fun reportStarted(
            itemId: String,
            positionMs: Long,
            method: PlayMethod,
            playSessionId: String?,
        ) {
            reports += ReportCall("started", positionMs, method, playSessionId)
        }

        override suspend fun reportProgress(
            itemId: String,
            positionMs: Long,
            method: PlayMethod,
            playSessionId: String?,
        ) {
            reports += ReportCall("progress", positionMs, method, playSessionId)
        }

        override suspend fun reportStopped(
            itemId: String,
            positionMs: Long,
            method: PlayMethod,
            playSessionId: String?,
        ) {
            reports += ReportCall("stopped", positionMs, method, playSessionId)
        }
    }

    /**
     * 快照永远不变、写入被丢弃的设置假实现。
     *
     * 模拟「刚改的倍速还没落盘」：用来验证重取计划时不会照抄旧快照。
     */
    private class StaleSettingsRepository(playbackSpeed: Float) : SettingsRepository {
        private val snapshot = AppSettings(playbackSpeed = playbackSpeed)
        override val settings: Flow<AppSettings> = flowOf(snapshot)
        override suspend fun update(transform: (AppSettings) -> AppSettings) = Unit
    }

    /**
     * 详情固定失败：本测试只关心"计划重取"的参数，标题与续播位置不参与断言，
     * 失败会让 ViewModel 走 title 为空的正常分支。
     */
    private object EmptyMediaRepository : MediaRepository {
        override suspend fun libraries(): NovumResult<List<MediaLibrary>> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun items(
            parentId: String?,
            startIndex: Int,
            limit: Int,
            sortBy: String,
            ascending: Boolean,
            filters: String?,
            searchTerm: String?,
            includeItemTypes: String?,
        ): NovumResult<MediaPage> = NovumResult.Failure(NovumError.Network())

        override suspend fun detail(itemId: String): NovumResult<MediaDetail> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun seasons(seriesId: String): NovumResult<List<Season>> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun episodes(seriesId: String, seasonId: String?): NovumResult<List<Episode>> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun seriesNextUp(seriesId: String): NovumResult<Episode?> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun setFavorite(itemId: String, favorite: Boolean): NovumResult<Boolean> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun setPlayed(itemId: String, played: Boolean): NovumResult<Boolean> =
            NovumResult.Failure(NovumError.Network())

        override suspend fun feed(): NovumResult<HomeFeed> = NovumResult.Failure(NovumError.Network())
    }

    private companion object {
        const val ITEM_ID = "ep-1"

        fun plan(lineBaseUrl: String? = null): PlaybackPlan = PlaybackPlan(
            url = "http://line-a:8096/Videos/1/stream",
            method = PlayMethod.DirectPlay,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            subtitles = emptyList(),
            durationMs = 3_600_000L,
            startPositionMs = 0L,
            lineBaseUrl = lineBaseUrl,
        )
    }
}
