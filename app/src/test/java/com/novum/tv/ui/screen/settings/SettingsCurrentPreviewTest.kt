package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.remote.uhd.UhdSpeedMeasurement
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import com.novum.tv.data.repository.team.TeamCredentialStore
import com.novum.tv.data.repository.team.UhdTeamRepository
import com.novum.tv.data.repository.uhd.UhdSpeedTestResult
import com.novum.tv.data.session.SessionSecretCipher
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.preview.saveCurrentPagePreview
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumBrowseHeader
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Current production components with fixed, entirely offline data for the page browser. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsCurrentPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun currentHomeOrderLetsTheRemoteMoveOneItemAndKeepItsFocus() {
        val fixture = UhdCollectionSettingsTest.LibraryFixture(
            collections = """[{"id":"a","name":"全库追新"},{"id":"b","name":"电影"},
                {"id":"c","name":"剧集"},{"id":"d","name":"纪录片"}]""",
            initialIds = """["a","b","c"]""",
        )
        lateinit var model: UhdLibraryViewModel
        compose.runOnUiThread { model = UhdLibraryViewModel(fixture.repository) }
        try {
            show(SettingsSection.Appearance) {
                SettingsRow(stringResource(R.string.settings_ui_scale), "100%", {}, opensList = true)
                SettingsRow(stringResource(R.string.settings_home_source), "全库追新", {}, opensList = true)
                UhdCollectionSettings(model)
            }
            compose.onNodeWithContentDescription("首页栏目排序").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) {
                compose.runOnIdle {
                    val state = model.state.value
                    assertNull(state.error)
                    !state.loading && state.source != null
                }
            }
            compose.waitForIdle()
            val up = compose.onNodeWithContentDescription("上移剧集")
            up.performSemanticsAction(SemanticsActions.RequestFocus).performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitForIdle()
            up.assertIsFocused().assertIsDisplayed()
            assertEquals(listOf("a", "c", "b"), model.state.value.selected)
            snapshot("current-settings-home-order.png")
        } finally {
            compose.runOnUiThread { model.viewModelScope.cancel() }
            fixture.http.dispatcher.cancelAll()
            fixture.http.connectionPool.evictAll()
        }
    }

    @Test
    fun currentPlaybackPageUsesTheLinePickerAndDlnaOption() {
        show(SettingsSection.Playback) {
            SettingsRow(stringResource(R.string.settings_playback_line),
                stringResource(R.string.settings_playback_line_auto), {}, opensList = true)
            SettingsSwitchRow(stringResource(R.string.cast_receiver_option), checked = true, onCheckedChange = {})
        }
        compose.onNodeWithText(compose.activity.getString(R.string.cast_receiver_option)).assertIsDisplayed()
        // Exercise the same focus path as a remote entering the settings tab.
        compose.onNodeWithContentDescription("设置").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(hasText("播放设置") and hasClickAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("播放线路").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.cast_receiver_option)).assertIsFocused()
        snapshot("current-settings-playback-focus.png")
    }

    @Test
    fun currentNetworkPageKeepsOnlySpeedTestControlsAndNoCompletionLabels() {
        show(SettingsSection.Network) {
            UhdSpeedTestContent(
                UhdSpeedTestState(selectedSizeMiB = 64, result = UhdSpeedTestResult(
                    lineName = "测试线路", location = "本地预览",
                    measurement = UhdSpeedMeasurement(64L * 1024 * 1024, 2_560, 209.7, 238.4, 10),
                    reportSubmitted = true, sizeMiB = 64,
                )), onToggle = {},
            )
        }
        compose.onNodeWithText("平均速度").assertExists()
        compose.onNodeWithText("测试线路").assertIsDisplayed()
        compose.onNodeWithText("演示线路").assertDoesNotExist()
        compose.onNodeWithText("测速完成").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.cast_receiver_option)).assertDoesNotExist()
        compose.onNodeWithContentDescription("播放线路").assertDoesNotExist()
        snapshot("current-settings-network.png")
        val action = compose.onNodeWithTag("uhd-speed-action")
        compose.onNodeWithContentDescription("设置").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(hasText("网络与测速") and hasClickAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("uhd-speed-line").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("uhd-speed-size").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        action.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText(compose.activity.getString(R.string.uhd_speed_hint, 64)).assertIsDisplayed()
        action.assertIsFocused()
        snapshot("current-settings-network-readings.png")
        action.performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("uhd-speed-size").assertIsFocused()
    }

    @Test
    fun currentNativeAccountShowsOnlySubscriptionUsageAndName() {
        show(SettingsSection.Account) {
            UhdAccountContent(NativeAccountState(
                subscription = buildJsonObject {
                    put("plan", buildJsonObject { put("name", "家庭年度套餐"); put("login_device_limit", 8) })
                    put("expires_at", "2027-12-31T23:59:59+08:00")
                    put("active_video_delivery_limit", 3)
                    put("allow_download", true)
                    put("auto_renew", false)
                },
                traffic = buildJsonObject {
                    put("used_bytes", 5_368_709_120L)
                    put("limit_bytes", 1_073_741_824_000L)
                    put("updated_at", "2026-12-13T00:00:00Z")
                },
            ), userName = "小满", onRefresh = {})
            SettingsRow(stringResource(R.string.settings_sign_in), stringResource(R.string.settings_logout), {})
        }
        compose.onNodeWithContentDescription("订阅与用量")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        snapshot("current-settings-uhd-account.png")
        compose.onNodeWithText("小满").assertIsDisplayed()
        compose.onAllNodesWithText("设备与权限").assertCountEquals(0)
    }

    @Test
    fun currentTeamCredentialPageShowsTheRealIndependentConnectionForm() {
        withTeam(connected = false) { model ->
            mountTeam(model)
            compose.onAllNodesWithText("独立管理凭证").assertCountEquals(0)
            compose.onNodeWithContentDescription("团队 API 地址").assertIsDisplayed()
            snapshot("current-team-credentials.png")
        }
    }

    @Test
    fun currentTeamPagesAreReachedThroughProductionNavigationAndOfflineRepository() {
        withTeam(connected = true) { model ->
            mountTeam(model)
            awaitTeam(model) { it.team != null }
            compose.onAllNodesWithText("管理连接").assertCountEquals(0)
            snapshot("current-team-overview.png")
            compose.onNode(hasText("断开团队管理") and hasClickAction()).performScrollTo()
            compose.onNode(hasText("新增成员") and hasClickAction()).assertIsDisplayed()
            snapshot("current-team-actions.png")

            click("成员列表")
            awaitTeam(model) { it.members.isNotEmpty() && !it.membersNeedRefresh }
            compose.onAllNodesWithText("筛选与成员列表").assertCountEquals(0)
            compose.onNode(hasText("返回") and hasClickAction()).performScrollTo()
            snapshot("current-team-members-filters.png")
            // Reveal the inner lazy viewport through the outer settings form first.
            compose.onNodeWithTag("team-members").performScrollTo()
            compose.onNodeWithText("preview-member").performScrollTo()
            snapshot("current-team-members.png")
            compose.onNodeWithContentDescription("preview-member").performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            awaitTeam(model) { it.member != null }
            compose.onAllNodesWithText("成员概览").assertCountEquals(0)
            compose.onAllNodesWithText("01JABCDEF0123456789ABCDEFG", substring = true).assertCountEquals(0)
            snapshot("current-team-member.png")

            click("编辑成员")
            compose.onNodeWithText("编辑成员设置").assertExists()
            compose.onAllNodesWithText("成员设置").assertCountEquals(0)
            snapshot("current-team-edit.png")
            back()
            click("设置密码")
            compose.onNodeWithText("设置成员密码").assertExists()
            compose.onAllNodesWithText("密码与会话").assertCountEquals(0)
            snapshot("current-team-password.png")
            back()
            click("校正已用流量")
            compose.onAllNodesWithText("流量校正").assertCountEquals(1)
            compose.onNodeWithContentDescription("覆盖后的已用流量（0–4000 GiB）").assertExists()
            snapshot("current-team-traffic.png")
            back() // Member
            back() // Members
            back() // Overview

            click("新增成员")
            compose.onNodeWithText("新增团队成员").assertExists()
            compose.onAllNodesWithText("新成员信息").assertCountEquals(0)
            snapshot("current-team-create.png")
            back() // Members
            back() // Overview

            click("团队统一设置")
            compose.onAllNodesWithText("团队统一策略").assertCountEquals(0)
            compose.onNodeWithContentDescription("统一同时播放数（0–64，0 不限）").assertExists()
            snapshot("current-team-settings.png")
            back()
            click("集合封面")
            awaitTeam(model) { it.covers.isNotEmpty() }
            compose.onAllNodesWithText("团队集合封面").assertCountEquals(1)
            snapshot("current-team-covers.png")
        }
    }

    private fun mountTeam(model: UhdTeamViewModel) {
        show(SettingsSection.Team) { scroll ->
            val scope = rememberCoroutineScope()
            // This scroll callback is the same ownership used by SettingsScreen.
            UhdTeamSettings(viewModel = model, onPageChanged = { scope.launch { scroll.scrollTo(0) } })
        }
    }

    private fun show(section: SettingsSection, content: @Composable (ScrollState) -> Unit) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                NovumTheme { CurrentSettingsShell(section, content) }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun CurrentSettingsShell(section: SettingsSection, content: @Composable (ScrollState) -> Unit) {
        val navigation = remember { NovumTabNavigationState().apply { active = true } }
        val focusers = remember { SettingsSection.entries.associateWith { FocusRequester() } }
        val detailFocus = remember { FocusRequester() }
        val scroll = rememberScrollState()
        CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
            Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                NovumContentScaffold(Modifier.novumTabContentFocus()) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.align(Alignment.TopCenter).widthIn(max = 1200.dp)
                            .fillMaxWidth().fillMaxHeight(),
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                    ) {
                        SettingsCategoryHub(
                            nativeFeaturesAvailable = true, selectedSection = section,
                            sectionFocusers = focusers, onSectionFocused = {},
                            contentFocus = detailFocus, modifier = Modifier.fillMaxWidth(0.32f),
                        )
                        Box(Modifier.weight(1f).fillMaxHeight().focusRequester(detailFocus).focusGroup()) {
                            CompositionLocalProvider(LocalNovumTabNavigation provides null) {
                                NovumNoScrollDeadZone {
                                    SettingsDetailLayout { contentModifier ->
                                        Column(contentModifier.verticalScroll(scroll)
                                            .padding(bottom = 24.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) { content(scroll) }
                                    }
                                }
                            }
                        }
                    }
                }
                NovumBrowseHeader(NovumNavTab.Settings, {}, nativeFeaturesAvailable = true)
            }
        }
    }

    private fun click(label: String) {
        compose.onNode(hasText(label) and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun back() = click("返回")

    private fun awaitTeam(model: UhdTeamViewModel, ready: (TeamSettingsState) -> Boolean) {
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                val state = model.state.value
                assertNull(state.error)
                !state.loading && ready(state)
            }
        }
        compose.waitForIdle()
    }

    private fun snapshot(filename: String) {
        val destination = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        compose.saveCurrentPagePreview(compose.activity, destination, expectedWidth = 1280, expectedHeight = 720)
    }

    private fun withTeam(connected: Boolean, block: (UhdTeamViewModel) -> Unit) {
        val credentials = TeamCredentialStore(MemoryPreferences(), FixtureCipher())
        if (connected) runBlocking { credentials.saveVerified("https://preview.example", "offline-fixture-key") }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            // No chain.proceed: no fixture request can reach a real network.
            val data = when {
                request.url.encodedPath.endsWith("/members") -> """{"items":[$MEMBER],"next_cursor":null}"""
                request.url.encodedPath.contains("/members/") -> MEMBER
                request.url.encodedPath.endsWith("/collections") -> COVERS
                else -> TEAM
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("offline fixture")
                .body("""{"ok":true,"data":$data}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        lateinit var model: UhdTeamViewModel
        compose.runOnUiThread {
            model = UhdTeamViewModel(UhdTeamRepository(UhdTeamClient(Json, http), credentials),
                ApplicationProvider.getApplicationContext())
        }
        try { block(model) } finally { http.dispatcher.cancelAll() }
    }

    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        private val mutex = Mutex()
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = mutex.withLock {
            transform(data.value).also { data.value = it }
        }
    }

    private class FixtureCipher : SessionSecretCipher {
        override fun encrypt(plaintext: String) = "enc:" + plaintext.reversed()
        override fun decrypt(ciphertext: String) = ciphertext.removePrefix("enc:").reversed()
        override fun isEncrypted(value: String) = value.startsWith("enc:")
    }

    private companion object {
        const val TEAM = """{"expires_at":"2027-12-31T23:59:59+08:00","member_count":1,"member_limit":5,"traffic_limit_bytes":1073741824000,"traffic_used_bytes":5368709120,"renew_day":1,"settings":{"active_video_delivery_limit":3,"allow_download":true}}"""
        const val MEMBER = """{"id":"01JABCDEF0123456789ABCDEFG","username":"preview-member","expires_at":"2027-06-30T23:59:59+08:00","traffic_limit_bytes":107374182400,"traffic_used_bytes":5368709120,"renew_day":1,"active_video_delivery_limit":2,"allow_download":true,"session_count":1}"""
        const val COVERS = """[{"id":"collection-a","name":"精选电影","has_custom_cover":true,"poster_url":"/offline-movie.webp"},{"id":"collection-b","name":"剧集收藏","has_custom_cover":false,"poster_url":"/offline-series.webp"}]"""
    }
}
