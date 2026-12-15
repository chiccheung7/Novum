package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performTextInput
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import com.novum.tv.data.repository.team.TeamCredentialStore
import com.novum.tv.data.repository.team.UhdTeamRepository
import com.novum.tv.data.session.SessionSecretCipher
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class UhdTeamNavigationTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val passwordStarted = CountDownLatch(1)
    private val finishPassword = CountDownLatch(1)

    private fun withTeam(test: (UhdTeamViewModel) -> Unit) {
        val credentials = TeamCredentialStore(MemoryPreferences(), FixtureCipher())
        runBlocking { credentials.saveVerified("https://management.example", "fixture-key") }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val data = when {
                request.url.encodedPath.endsWith("/password") -> {
                    passwordStarted.countDown()
                    check(finishPassword.await(30, TimeUnit.SECONDS))
                    "{}"
                }
                request.url.encodedPath.endsWith("/members") -> """{"items":[$MEMBER]}"""
                request.url.encodedPath.contains("/members/") -> MEMBER
                else -> TEAM
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"ok":true,"data":$data}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        lateinit var model: UhdTeamViewModel
        composeRule.runOnUiThread {
            model = UhdTeamViewModel(
                UhdTeamRepository(UhdTeamClient(Json, http), credentials),
                ApplicationProvider.getApplicationContext(),
            )
        }
        try {
            test(model)
        } finally {
            finishPassword.countDown()
            http.dispatcher.cancelAll()
        }
    }

    @Test
    fun returningFromSidebarKeepsTheSelectedMemberFilterFocused() = withTeam { model ->
        composeRule.setContent {
            val sidebar = remember { SettingsSection.entries.associateWith { FocusRequester() } }
            val entry = remember { FocusRequester() }
            val last = remember { mutableStateOf<FocusRequester?>(null) }
            val inPane = remember { mutableStateOf(false) }
            NovumTheme {
                Row(Modifier.fillMaxSize()) {
                    SettingsCategoryHub(
                        nativeFeaturesAvailable = true, selectedSection = SettingsSection.Team,
                        sectionFocusers = sidebar, onSectionFocused = {},
                        contentFocus = last.value ?: entry, modifier = Modifier.fillMaxWidth(0.32f),
                    )
                    CompositionLocalProvider(LocalSettingsFocus provides last) {
                        Column(
                            Modifier.weight(1f).focusRequester(entry)
                                .onFocusChanged { inPane.value = it.hasFocus }
                                .onKeyEvent {
                                    it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft &&
                                        sidebar.getValue(SettingsSection.Team).requestFocus()
                                }.focusGroup().verticalScroll(rememberScrollState()),
                        ) { UhdTeamSettings(viewModel = model, allowInitialFocus = inPane.value) }
                    }
                }
            }
        }
        waitForOverview(model)
        val team = composeRule.onNodeWithText("团队管理")
        team.assertIsFocused()
        openMemberList(model)
        val filter = composeRule.onNodeWithContentDescription("到期筛选")
        filter.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        team.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        filter.assertIsFocused().assertIsDisplayed()
    }

    private fun waitForOverview(model: UhdTeamViewModel) {
        composeRule.waitUntil(5_000) {
            composeRule.runOnIdle {
                assertNull(model.state.value.error)
                model.state.value.team != null && !model.state.value.loading
            }
        }
    }

    private fun openMemberList(model: UhdTeamViewModel) {
        composeRule.onNodeWithText("成员列表").performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("团队成员").assertExists()
        composeRule.waitUntil(5_000) {
            composeRule.runOnIdle {
                assertNull(model.state.value.error)
                model.state.value.members.isNotEmpty() && !model.state.value.loading
            }
        }
        composeRule.onNodeWithText("返回").assertIsFocused()
    }

    @Test
    fun returningToTheMemberListDuringASaveIsPreservedWhenTheSaveFinishes() {
        withTeam { model ->
            composeRule.setContent {
                NovumTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        UhdTeamSettings(viewModel = model)
                    }
                }
            }
            waitForOverview(model)
            composeRule.onNodeWithText("成员数量").assertIsDisplayed()
            composeRule.onNodeWithText("1").assertIsDisplayed()
            composeRule.onNodeWithText("剩余流量").assertIsDisplayed()
            composeRule.onNodeWithText("100.00 GiB").assertIsDisplayed()
            composeRule.onNodeWithText("到期时间").assertIsDisplayed()
            composeRule.onNodeWithText(formatAccountDateTime("2099-12-31T23:59:59+08:00")).assertIsDisplayed()
            composeRule.onNodeWithText("已占用成员名额").assertDoesNotExist()
            composeRule.onNodeWithText("团队当期流量").assertDoesNotExist()
            openMemberList(model)
            composeRule.onNodeWithContentDescription("fixture-member").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) {
                composeRule.runOnIdle {
                    assertNull(model.state.value.error)
                    model.state.value.member != null && !model.state.value.loading
                }
            }
            composeRule.onNodeWithText("返回").assertIsFocused()
            composeRule.onNodeWithText("返回").performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.onNodeWithText("编辑成员").assertIsFocused()
            composeRule.onNodeWithText("永久删除账号").performScrollTo()
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .performKeyInput { pressKey(Key.DirectionDown) }.assertIsFocused()
            composeRule.onNodeWithText("当期流量").assertIsDisplayed()
            composeRule.onNodeWithText("返回").performScrollTo()
                .performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.onNodeWithText("设置密码").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithContentDescription("新密码").performScrollTo().performTextInput("fixture-password")
            composeRule.onNodeWithText("设置新密码").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithText("设置并撤销会话").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.runOnIdle { passwordStarted.count == 0L } }

            composeRule.onNodeWithText("返回").performScrollTo()
                .performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.onNodeWithText("返回").assertIsFocused().assertIsDisplayed()
            composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.onNodeWithText("返回").assertIsFocused().assertIsDisplayed()
            composeRule.onNodeWithText("团队成员").performScrollTo().assertIsDisplayed()
            finishPassword.countDown()
            composeRule.waitUntil(5_000) {
                composeRule.runOnIdle {
                    assertNull(model.state.value.error)
                    !model.state.value.loading && model.state.value.notice != null
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("团队成员").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("成员详情").assertDoesNotExist()
            composeRule.onNodeWithText("返回").assertIsFocused()
        }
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
        const val TEAM = """{"expires_at":"2099-12-31T23:59:59+08:00","member_count":1,"member_limit":5,"traffic_limit_bytes":107374182400,"traffic_used_bytes":0,"renew_day":1,"settings":{"active_video_delivery_limit":2,"allow_download":true}}"""
        const val MEMBER = """{"id":"01JABCDEF0123456789ABCDEFG","username":"fixture-member","expires_at":"2099-12-31T23:59:59+08:00","traffic_limit_bytes":1073741824,"traffic_used_bytes":0,"renew_day":1,"active_video_delivery_limit":2,"allow_download":true,"session_count":1}"""
    }
}
