package com.novum.tv.ui

import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.line.ServerLine
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.pinnedLineUrlFor
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.EmbyApiStub
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.ui.component.LineOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinePickerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    @Test
    fun displaysOnlyTheActiveAccountsPinnedLine() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = pinnedSettings(holder)
        val viewModel = viewModel(FakeSettingsRepository(settings), holder)
        collectPinned(viewModel)
        runCurrent()

        assertEquals(PinnedLine(url = option.baseUrl, name = option.displayName), viewModel.pinned.value)
    }

    @Test
    fun anotherUserOnTheSameServerDoesNotDisplayThePreviousUsersPin() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = pinnedSettings(holder)
        holder.update(session(userId = "user-b"))
        val viewModel = viewModel(FakeSettingsRepository(settings), holder)
        collectPinned(viewModel)
        runCurrent()

        assertEquals(PinnedLine(), viewModel.pinned.value)
    }

    @Test
    fun legacyPinWithoutOwnerAppearsAsAutomatic() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = pinnedSettings(holder).copy(pinnedLineAccountKey = "")
        val viewModel = viewModel(FakeSettingsRepository(settings), holder)
        collectPinned(viewModel)
        runCurrent()

        assertEquals(PinnedLine(), viewModel.pinned.value)
    }

    @Test
    fun selectionPersistsUrlNameAndAccountTogether() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val previous = AppSettings(parallelBuffering = false, playbackSpeed = 1.5f)
        val settings = FakeSettingsRepository(previous)
        val viewModel = viewModel(settings, holder)

        viewModel.select(option)
        runCurrent()

        assertEquals(
            previous.copy(
                pinnedLineUrl = option.baseUrl,
                pinnedLineName = option.displayName,
                pinnedLineAccountKey = holder.playbackPrefsNamespace().orEmpty(),
            ),
            settings.settings.first(),
        )
    }

    @Test
    fun queuedSelectionRetainsTheAccountThatChoseTheLine() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val accountA = requireNotNull(holder.playbackPrefsNamespace())
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)

        viewModel.select(option)
        // Main 队列还没执行 settings.update 时切换服务器/账号。
        holder.update(session(server = "https://server-b.example", userId = "user-b"))
        collectPinned(viewModel)
        runCurrent()

        val stored = settings.settings.first()
        assertEquals(accountA, stored.pinnedLineAccountKey)
        assertEquals(option.baseUrl, stored.pinnedLineUrlFor(accountA))
        assertNull(stored.pinnedLineUrlFor(holder.playbackPrefsNamespace()))
        assertEquals(PinnedLine(), viewModel.pinned.value)
    }

    @Test
    fun automaticSelectionClearsTheUrlNameAndOwnerTogether() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val previous = pinnedSettings(holder).copy(subtitleSize = 3)
        val settings = FakeSettingsRepository(previous)
        val viewModel = viewModel(settings, holder)

        viewModel.select(null)
        runCurrent()

        assertEquals(
            previous.copy(pinnedLineUrl = "", pinnedLineName = "", pinnedLineAccountKey = ""),
            settings.settings.first(),
        )
    }

    @Test
    fun uhdPinChangesDoNotReplaceTheLastWorkingAccessLine() = runTest {
        val holder = SessionHolder().apply { update(session().copy(serviceKind = ServiceKind.UhdNow)) }
        val workingLine = "https://working.example"
        holder.setUhdAccessLine(holder.capture(), workingLine)
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)

        viewModel.select(option)
        runCurrent()
        assertEquals(option.baseUrl, settings.settings.first().pinnedLineUrl)
        assertEquals(workingLine, holder.uhdAccessServer())

        viewModel.select(null)
        runCurrent()
        assertEquals("", settings.settings.first().pinnedLineUrl)
        assertEquals(workingLine, holder.uhdAccessServer())
    }

    @Test
    fun loggedOutSelectionCannotCreateAnUnownedPin() = runTest {
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, SessionHolder())

        viewModel.select(option)
        runCurrent()

        assertEquals(AppSettings(), settings.settings.first())
    }

    @Test
    fun switchingAccountDuringTheFirstSettingsReadCannotSendItsOldPinToTheNewProbe() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val oldSettings = pinnedSettings(holder)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val settings = object : SettingsRepository by FakeSettingsRepository() {
            override val settings: Flow<AppSettings> = flow {
                if (++reads == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                emit(oldSettings)
            }
        }
        val calls = CopyOnWriteArrayList<String>()
        val viewModel = viewModel(settings, holder, recordingProvider(calls))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.pickerState.collect() }

        viewModel.ensureLoaded()
        runCurrent()
        entered.await()
        holder.update(session(server = "https://server-b.example", userId = "user-b"))
        release.complete(Unit)
        runCurrent()
        viewModel.ensureLoaded()
        val loaded = viewModel.pickerState.first { it.showList }

        assertEquals(listOf("user-b"), calls)
        assertEquals("https://server-b.example", loaded.currentUrl)
        assertEquals(listOf("https://server-b.example"), loaded.lines?.map { it.baseUrl })
    }

    @Test
    fun explicitRefreshReprobesWithinThePlaybackCacheTtl() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val calls = CopyOnWriteArrayList<String>()
        val settings = FakeSettingsRepository(pinnedSettings(holder))
        val viewModel = viewModel(settings, holder, recordingProvider(calls))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.pickerState.collect() }
        viewModel.ensureLoaded()
        // Discovery shows the server early. Only the completed probe adds the pinned route.
        viewModel.awaitPinnedDirectory()
        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(1, calls.size)
        // Make the refreshed result observable without invalidating the probe cache via select().
        settings.update { AppSettings() }
        viewModel.refresh()
        viewModel.pickerState.first { it.showList && it.currentUrl == "https://server-a.example" }
        assertEquals(2, calls.size)
    }

    @Test
    fun refreshKeepsTheLastListVisibleAndCoalescesWhileProbeIsRunning() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val provider = object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = object : EmbyApiStub() {
                override suspend fun serverDomains(): JsonElement {
                    if (++calls == 2) {
                        entered.complete(Unit)
                        release.await()
                    }
                    return JsonObject(emptyMap())
                }
            }
        }
        val settings = FakeSettingsRepository(pinnedSettings(holder))
        val viewModel = viewModel(settings, holder, provider)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.pickerState.collect() }
        viewModel.ensureLoaded()
        val original = viewModel.awaitPinnedDirectory()
        runCurrent()

        settings.update { AppSettings() }
        viewModel.refresh()
        runCurrent()
        entered.await()
        assertEquals("The previous list stays usable while latency refreshes", original, viewModel.pickerState.value)
        viewModel.refresh()
        runCurrent()
        assertEquals(2, calls)

        release.complete(Unit)
        viewModel.pickerState.first { it.showList && it.currentUrl == "https://server-a.example" }
        assertEquals(2, calls)
    }

    @Test
    fun aNewAccountReplacesTheSameViewModelsCachedDirectoryAndPinnedProjection() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = FakeSettingsRepository(pinnedSettings(holder))
        val calls = CopyOnWriteArrayList<String>()
        val newAccountEntered = CompletableDeferred<Unit>()
        val releaseNewAccount = CompletableDeferred<Unit>()
        val provider = object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("A captured session is required")
            override fun api(baseUrl: String, session: SessionSnapshot): EmbyApi {
                calls += session.userId
                return object : EmbyApiStub() {
                    override suspend fun serverDomains(): JsonElement {
                        if (session.userId == "user-b") {
                            newAccountEntered.complete(Unit)
                            releaseNewAccount.await()
                        }
                        return JsonObject(emptyMap())
                    }
                }
            }
        }
        val viewModel = viewModel(settings, holder, provider)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.pickerState.collect() }
        collectPinned(viewModel)
        viewModel.ensureLoaded()
        // Discovery can show the server before the completed result adds the pinned route.
        val original = viewModel.awaitPinnedDirectory()
        assertEquals(listOf(option.baseUrl, "https://server-a.example"), original.lines?.map { it.baseUrl })
        assertEquals(option.baseUrl, viewModel.pinned.first { it.isPinned }.url)

        // Same server and unchanged DataStore flow: only the captured account changed.
        holder.update(session(userId = "user-b"))
        viewModel.ensureLoaded()
        newAccountEntered.await()
        val loading = viewModel.pickerState.first { it.lines == null }
        assertNull(loading.currentUrl)
        assertEquals(PinnedLine(), viewModel.pinned.first { !it.isPinned })

        releaseNewAccount.complete(Unit)
        val loaded = viewModel.pickerState.first { it.showList && it.currentUrl == "https://server-a.example" }

        assertEquals(listOf("user-a", "user-b"), calls)
        assertEquals(listOf("https://server-a.example"), loaded.lines?.map { it.baseUrl })
        assertEquals(PinnedLine(), viewModel.pinned.first { !it.isPinned })
    }

    @Test
    fun httpLineSelectionRequiresExplicitConfirmation() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)
        val httpLine = option.copy(baseUrl = "http://line-a.example", displayName = "线路 A")

        viewModel.select(httpLine)
        runCurrent()

        assertEquals(AppSettings(), settings.settings.first())
        assertEquals(false, holder.isCleartextAllowed(httpLine.baseUrl))
    }

    @Test
    fun theAlreadyAuthorizedHttpServerCanBePinnedWithoutAnotherConfirmation() = runTest {
        val server = "http://server-a.example:8096"
        val holder = SessionHolder().apply { update(session(server = server)) }
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)
        val httpLine = option.copy(baseUrl = server, cleartextNeedsConfirmation = false)

        viewModel.select(httpLine)
        runCurrent()

        val stored = settings.settings.first()
        assertEquals(server, stored.pinnedLineUrlFor(holder.playbackPrefsNamespace()))
        assertEquals(true, stored.pinnedLineCleartextConfirmed)
        assertEquals(true, holder.isCleartextAllowed("$server/Videos/one"))
    }

    @Test
    fun aPreviouslyApprovedHttpPinRetainsItsConfirmationWhenSelectedAgain() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val accountKey = requireNotNull(holder.playbackPrefsNamespace())
        val httpLine = option.copy(baseUrl = "http://line-a.example", cleartextNeedsConfirmation = false)
        holder.setPinnedLineCleartextPermission(httpLine.baseUrl, accountKey, confirmed = true)
        val settings = FakeSettingsRepository(AppSettings(
            pinnedLineUrl = httpLine.baseUrl,
            pinnedLineName = httpLine.displayName,
            pinnedLineAccountKey = accountKey,
            pinnedLineCleartextConfirmed = true,
        ))
        val viewModel = viewModel(settings, holder)

        viewModel.select(httpLine)
        runCurrent()

        assertEquals(httpLine.baseUrl, settings.settings.first().pinnedLineUrlFor(accountKey))
        assertEquals(true, settings.settings.first().pinnedLineCleartextConfirmed)
        assertEquals(true, holder.isCleartextAllowed("${httpLine.baseUrl}/Videos/one"))
    }

    @Test
    fun aQueuedHttpSelectionCannotClearTheNextAccountsPermission() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val accountA = requireNotNull(holder.playbackPrefsNamespace())
        val lineA = option.copy(baseUrl = "http://line-a.example")
        holder.setPinnedLineCleartextPermission(lineA.baseUrl, accountA, confirmed = true)
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)

        viewModel.select(lineA)
        holder.update(session(server = "https://server-b.example", userId = "user-b"))
        val lineB = "http://line-b.example"
        holder.setPinnedLineCleartextPermission(lineB, holder.playbackPrefsNamespace(), confirmed = true)
        runCurrent()

        assertEquals(accountA, settings.settings.first().pinnedLineAccountKey)
        assertEquals(true, holder.isCleartextAllowed("$lineB/Videos/one"))
        assertEquals(false, holder.isCleartextAllowed("${lineA.baseUrl}/Videos/one"))
    }

    @Test
    fun confirmedHttpLineSelectionPersistsAndGrantsOnlyThatOrigin() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = FakeSettingsRepository()
        val viewModel = viewModel(settings, holder)
        val httpLine = option.copy(baseUrl = "http://line-a.example", displayName = "线路 A")

        viewModel.select(httpLine, cleartextConfirmed = true)
        runCurrent()

        assertEquals(httpLine.baseUrl, settings.settings.first().pinnedLineUrlFor(holder.playbackPrefsNamespace()))
        assertEquals(true, settings.settings.first().pinnedLineCleartextConfirmed)
        assertEquals(true, holder.isCleartextAllowed("${httpLine.baseUrl}/Videos/one"))
        assertEquals(false, holder.isCleartextAllowed("http://other.example/Videos/one"))
    }

    @Test
    fun failedSelectionReportsFailureAndPreservesThePreviousHttpPermission() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val oldLine = "http://old-line.example"
        holder.setPinnedLineCleartextPermission(oldLine, holder.playbackPrefsNamespace(), confirmed = true)
        val settings = object : SettingsRepository by FakeSettingsRepository() {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                throw IOException("Disk unavailable")
            }
        }
        var failures = 0
        val viewModel = viewModel(settings, holder)

        viewModel.select(
            option.copy(baseUrl = "http://new-line.example"),
            cleartextConfirmed = true,
            onFailure = { failures++ },
        )
        runCurrent()

        assertEquals(1, failures)
        assertEquals(true, holder.isCleartextAllowed(oldLine))
        assertEquals(false, holder.isCleartextAllowed("http://new-line.example"))
        assertEquals(AppSettings(), settings.settings.first())
    }

    @Test
    fun cancelledSelectionDoesNotReportAStorageFailureOrChangePermission() = runTest {
        val holder = SessionHolder().apply { update(session()) }
        val settings = object : SettingsRepository by FakeSettingsRepository() {
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                throw CancellationException("ViewModel cleared")
            }
        }
        var failures = 0

        viewModel(settings, holder).select(option, onFailure = { failures++ })
        runCurrent()

        assertEquals(0, failures)
        assertEquals(AppSettings(), settings.settings.first())
    }

    @Test
    fun reverseProxyLinesOnTheSameHostKeepTheirOwnIdentity() {
        assertNotEquals(lineKey("https://proxy.example/emby-a"), lineKey("https://proxy.example/emby-b"))
        assertNotEquals(lineKey("https://proxy.example/Emby"), lineKey("https://proxy.example/emby"))
        assertNotEquals(lineKey("https://proxy.example/emby?route=a"), lineKey("https://proxy.example/emby?route=b"))
    }

    @Test
    fun equivalentLineAliasesStillDeduplicate() {
        assertEquals(lineKey("https://PROXY.example:443/emby/"), lineKey("https://proxy.example/emby"))
        assertEquals(lineKey("http://proxy.example:80"), lineKey("http://proxy.example/"))
        assertNotEquals(lineKey("https://proxy.example/emby"), lineKey("http://proxy.example/emby"))
        assertNotEquals(lineKey("https://proxy.example:9443/emby"), lineKey("https://proxy.example/emby"))
    }

    @Test
    fun automaticCurrentLineUsesTheProbeResultBeforeDisplayNameDeduplication() {
        val probed = listOf(
            ServerLine("https://PROXY.example:443/emby/", 10L),
            ServerLine("https://other.example", 20L, "Other"),
            ServerLine("https://proxy.example/emby", 80L, "Named proxy"),
        )
        val result = linePickerResult(probed) { true }
        assertEquals("https://other.example", result.lines?.first()?.baseUrl)
        assertEquals("https://proxy.example/emby", result.currentUrl)
        assertEquals(2, result.lines?.size)
    }

    @Test
    fun manualProbeChoiceStaysCurrentEvenWhenTheDisplaySortsAFasterLineFirst() {
        val pinned = ServerLine("https://pinned.example", 100L, "Pinned")
        val fastest = ServerLine("https://fast.example", 10L, "Fast")
        val result = linePickerResult(listOf(pinned, fastest)) { true }
        assertEquals(fastest.baseUrl, result.lines?.first()?.baseUrl)
        assertEquals(pinned.baseUrl, result.currentUrl)
    }

    @Test
    fun currentLineNeverUsesAnUnapprovedHttpOptionAndDoesNotInventAnEligibleLine() {
        val unapproved = ServerLine("http://unapproved.example", 1L)
        val approved = ServerLine("https://approved.example", 20L)
        val result = linePickerResult(listOf(unapproved, approved)) { it.startsWith("https://") }
        assertEquals(approved.baseUrl, result.currentUrl)
        assertEquals(true, result.lines?.first()?.cleartextNeedsConfirmation)
        assertNull(linePickerResult(listOf(unapproved)) { false }.currentUrl)
        assertNull(linePickerResult(emptyList()) { true }.currentUrl)
    }

    @Test
    fun friendlyServerNameResolvesTheLegacyAddressNamedPinWithoutChangingItsUrl() {
        val url = "https://line.example/emby"
        val pinned = PinnedLine(url, "line.example/emby")
        val result = linePickerResult(listOf(
            ServerLine("https://LINE.example:443/emby/", 10, "LINE.example:443/emby/"),
            ServerLine(url, 20, "中国大陆优化"),
        )) { true }

        assertEquals("", pinned.displayLabel)
        assertEquals("中国大陆优化", result.currentLine(pinned)?.value?.displayName)
        assertEquals(url, result.currentLine(pinned)?.value?.baseUrl)
        assertEquals(url, pinned.url)
    }

    @Test
    fun emptyOrFailedDirectoryCannotTurnAnOldAddressIntoALineName() {
        val url = "https://line.example:9443/emby"
        listOf("", url, "line.example:9443/emby", "line.example", "line.example:9443").forEach { oldName ->
            val pinned = PinnedLine(url, oldName)
            assertEquals("", pinned.displayLabel)
            assertNull(LinePickerState().currentLine(pinned))
            assertNull(LinePickerState(failed = true).currentLine(pinned))
            assertNull(LinePickerState(lines = emptyList()).currentLine(pinned))
        }
        assertEquals("中国大陆优化", PinnedLine(url, " 中国大陆优化 ").displayLabel)
    }

    @Test
    fun unnamedDiscoveredRoutesLeaveTheirDisplayNameEmptyForTheNumberedUiFallback() {
        val result = linePickerResult(listOf(
            ServerLine("https://line.example", 10),
            ServerLine("https://second.example", 20, "https://second.example"),
            ServerLine("https://third.example", 30, "中国大陆优化"),
        )) { true }

        assertEquals(listOf("", "", "中国大陆优化"), result.lines?.map { it.displayName })
        assertEquals("https://line.example", result.currentUrl)
        assertEquals("https://line.example", result.currentLine(PinnedLine())?.value?.baseUrl)
    }

    // combine can expose the final URL before merging the final list. Wait for both.
    private suspend fun LinePickerViewModel.awaitPinnedDirectory(): LinePickerState =
        pickerState.first {
            it.showList && it.currentUrl == option.baseUrl &&
                it.lines?.map { line -> line.baseUrl } == listOf(option.baseUrl, "https://server-a.example")
        }

    private fun TestScope.collectPinned(viewModel: LinePickerViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.pinned.collect() }
    }

    private fun recordingProvider(calls: MutableList<String>) = object : EmbyApiProvider {
        override fun api(baseUrl: String): EmbyApi = error("A captured session is required")
        override fun api(baseUrl: String, session: SessionSnapshot): EmbyApi {
            calls += session.userId
            return object : EmbyApiStub() {
                // One fallback server avoids all HTTP HEAD requests in these account tests.
                override suspend fun serverDomains(): JsonElement = JsonObject(emptyMap())
            }
        }
    }

    private fun viewModel(
        settings: SettingsRepository,
        holder: SessionHolder,
        clients: EmbyApiProvider = object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("本用例不得访问服务器")
        },
    ) = LinePickerViewModel(
        lineProbe = LineProbe(
            clients = clients,
            sessionHolder = holder,
            logger = NoopNovumLogger,
        ),
        settings = settings,
        sessionHolder = holder,
    )

    private fun pinnedSettings(holder: SessionHolder) = AppSettings(
        pinnedLineUrl = option.baseUrl,
        pinnedLineName = option.displayName,
        pinnedLineAccountKey = requireNotNull(holder.playbackPrefsNamespace()),
    )

    private fun session(
        server: String = "https://server-a.example",
        userId: String = "user-a",
    ) = Session(server, "test-token", userId, "Test user", "", "device-1")

    private val option = LineOption(
        baseUrl = "https://line-a.example",
        displayName = "线路 A",
        shortName = "line-a.example",
        latencyMs = 10,
    )
}
