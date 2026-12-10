package com.novum.tv.ui.screen.login

import androidx.lifecycle.SavedStateHandle
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.failureOf
import com.novum.tv.core.result.successOf
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.data.session.ServerProfile
import com.novum.tv.data.session.ServerProfileStore
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Acceptance coverage for the native step flow, independently from the legacy form API. */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginFlowViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun firstUhdLoginChoosesAMethodBeforeConfiguringItsServer() = runTest {
        val profiles = FlowProfiles()
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        assertEquals(LoginStep.ChooseProvider, viewModel.state.value.step)

        viewModel.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        assertEquals(LoginStep.ChooseMethod, viewModel.state.value.step)
        assertEquals("", viewModel.state.value.server)
        viewModel.selectMethod(LoginMethod.Code)
        assertEquals(LoginStep.ConfigureServer, viewModel.state.value.step)
        assertEquals(LoginMethod.Code, viewModel.state.value.loginMethod)
        viewModel.onServerDraftChange("https://api.example/base")
        viewModel.saveServer()
        runCurrent()

        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals(LoginMethod.Code, viewModel.state.value.loginMethod)
        assertEquals("https://api.example/base", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        assertNull(profiles.read(ServiceKind.Emby))
    }

    @Test
    fun returningToEitherProviderReusesOnlyItsOwnConfiguredServer() = runTest {
        val profiles = FlowProfiles().apply {
            save(ServiceKind.Emby, "http://emby.example:8096/emby")
            save(ServiceKind.UhdNow, "https://api.example/base")
        }
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.Emby)
        runCurrent()
        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals(LoginMethod.Password, viewModel.state.value.loginMethod)
        assertEquals("http://emby.example:8096/emby", viewModel.state.value.server)
        viewModel.onPasswordChange("emby-only-password")
        viewModel.back()

        viewModel.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        assertEquals(LoginStep.ChooseMethod, viewModel.state.value.step)
        viewModel.selectMethod(LoginMethod.Password)
        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("https://api.example/base", viewModel.state.value.server)
        assertEquals("", viewModel.state.value.password)
        viewModel.back()
        viewModel.back()
        viewModel.selectProvider(ServiceKind.Emby)
        runCurrent()
        assertEquals("http://emby.example:8096/emby", viewModel.state.value.server)
        assertEquals("", viewModel.state.value.password)
    }

    @Test
    fun cancellingServerEditRestoresTheAuthenticationPageAndSavedAddress() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://saved.example") }
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        viewModel.selectMethod(LoginMethod.Code)
        viewModel.editServer()
        assertEquals(LoginStep.ConfigureServer, viewModel.state.value.step)
        assertEquals("https://saved.example", viewModel.state.value.serverDraft)
        viewModel.onServerDraftChange("https://unsaved.example")
        viewModel.back()

        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("https://saved.example", viewModel.state.value.server)
        assertEquals("https://saved.example", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        viewModel.editServer()
        assertEquals("https://saved.example", viewModel.state.value.serverDraft)
    }

    @Test
    fun splitServerSetupUsesProtocolDefaultsAndSavesTheChosenPortAndProxyPath() = runTest {
        val profiles = FlowProfiles()
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        viewModel.selectMethod(LoginMethod.Code)
        assertEquals(LoginServerInput(), viewModel.state.value.serverInput)

        viewModel.onProtocolChange("http")
        assertEquals("80", viewModel.state.value.serverInput.port)
        viewModel.onProtocolChange("https")
        assertEquals("443", viewModel.state.value.serverInput.port)
        viewModel.onServerChange("[2001:db8::2]/proxy/api")
        viewModel.onPortChange("9443")
        viewModel.saveServer()
        runCurrent()

        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("https://[2001:db8::2]:9443/proxy/api", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        assertEquals(LoginServerInput("https", "[2001:db8::2]/proxy/api", "9443"), viewModel.state.value.serverInput)
    }

    @Test
    fun invalidSplitPortsStayOnSetupWithoutSavingAProfile() = runTest {
        for (port in listOf("", "0", "65536", "-1", "+443", "443.5", "wrong")) {
            val profiles = FlowProfiles()
            val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
            runCurrent()
            viewModel.selectProvider(ServiceKind.Emby)
            viewModel.onServerChange("media.example")
            viewModel.onPortChange(port)
            viewModel.saveServer()
            runCurrent()

            assertEquals("Invalid port: $port", LoginUiState.LoginField.Port, viewModel.state.value.missingField)
            assertEquals(LoginStep.ConfigureServer, viewModel.state.value.step)
            assertFalse(viewModel.state.value.loading)
            assertNull(profiles.read(ServiceKind.Emby))
        }
    }

    @Test
    fun cancellingSplitEditsRestoresTheSavedFieldsAndRetainsAuthenticationInput() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.Emby, "https://media.example:9443/emby") }
        val viewModel = LoginViewModel(FlowAuth(
            rememberedServer = "https://media.example:9443/emby",
            rememberedUsername = "saved-viewer",
            rememberedPassword = "private-saved-password",
        ), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.Emby)
        assertEquals("private-saved-password", viewModel.state.value.password)
        viewModel.editServer()
        assertEquals(LoginServerInput("https", "media.example/emby", "9443"), viewModel.state.value.serverInput)

        viewModel.onProtocolChange("http")
        viewModel.onServerChange("another.example/new-proxy")
        viewModel.onPortChange("9000")
        assertEquals("https://media.example:9443/emby", viewModel.state.value.configuredServer)
        assertEquals("private-saved-password", viewModel.state.value.password)
        viewModel.back()

        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals(LoginServerInput("https", "media.example/emby", "9443"), viewModel.state.value.serverInput)
        assertEquals("saved-viewer", viewModel.state.value.username)
        assertEquals("private-saved-password", viewModel.state.value.password)
        assertEquals("https://media.example:9443/emby", profiles.read(ServiceKind.Emby)?.apiBaseUrl)
    }

    @Test
    fun savingAChangedSplitServerClearsCredentialsOnlyAfterTheSave() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example") }
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        viewModel.selectMethod(LoginMethod.Password)
        viewModel.onUsernameChange("viewer")
        viewModel.onPasswordChange("typed-password")
        viewModel.editServer()
        viewModel.onServerChange("new-api.example")
        viewModel.onPortChange("8443")
        assertEquals("typed-password", viewModel.state.value.password)
        assertEquals("https://api.example", viewModel.state.value.server)
        viewModel.saveServer()
        runCurrent()

        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("https://new-api.example:8443", viewModel.state.value.server)
        assertEquals("", viewModel.state.value.username)
        assertEquals("", viewModel.state.value.password)
        assertEquals(LoginMethod.Password, viewModel.state.value.loginMethod)
    }

    @Test
    fun failedCodeExchangeStaysOnCodePageClearsCodeAndKeepsConfiguration() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example/base") }
        val auth = FlowAuth(result = failureOf(NovumError.Unauthorized()))
        val viewModel = LoginViewModel(auth, profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        viewModel.selectMethod(LoginMethod.Code)
        viewModel.onLoginCodeChange("00123456")
        viewModel.submit()
        runCurrent()

        assertEquals(listOf("00123456"), auth.submittedCodes)
        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("", viewModel.state.value.loginCode)
        assertTrue(viewModel.state.value.networkError is NovumError.Unauthorized)
        assertFalse(viewModel.state.value.success)
        assertEquals("https://api.example/base", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        assertNull(profiles.read(ServiceKind.UhdNow)?.lastLoginMethod)
        runCurrent()
        assertEquals("A failed one-time code is not automatically retried", 1, auth.submittedCodes.size)
    }

    @Test
    fun successfulMethodIsRememberedButNeverSkipsTheUhdMethodPage() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example") }
        val first = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        first.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        first.selectMethod(LoginMethod.Password)
        first.onUsernameChange("viewer")
        first.onPasswordChange("password-fixture")
        first.submit()
        runCurrent()

        assertTrue(first.state.value.success)
        assertEquals(LoginMethod.Password, profiles.read(ServiceKind.UhdNow)?.lastLoginMethod)
        assertEquals(ServiceKind.UhdNow, profiles.lastProvider())
        val next = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        assertEquals(LoginStep.ChooseProvider, next.state.value.step)
        next.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        assertEquals(LoginStep.ChooseMethod, next.state.value.step)
        assertEquals(LoginMethod.Password, next.state.value.loginMethod)
    }

    @Test
    fun processRecreationRestoresOnlyTheNonSecretRoute() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example") }
        val handle = SavedStateHandle()
        val original = LoginViewModel(FlowAuth(), profiles = profiles, savedStateHandle = handle)
        runCurrent()
        original.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        original.selectMethod(LoginMethod.Password)
        original.onUsernameChange("viewer")
        original.onPasswordChange("private-password-fixture")
        original.onLoginCodeChange("00123456")

        val savedValues = handle.keys().associateWith { handle.get<Any?>(it) }
        assertFalse(savedValues.values.any { it.toString().contains("private-password-fixture") })
        assertFalse(savedValues.values.any { it.toString().contains("00123456") })
        val recreated = LoginViewModel(FlowAuth(), profiles = profiles, savedStateHandle = SavedStateHandle(savedValues))
        runCurrent()
        assertEquals(LoginStep.Authenticate, recreated.state.value.step)
        assertEquals(ServiceKind.UhdNow, recreated.state.value.serviceKind)
        assertEquals(LoginMethod.Password, recreated.state.value.loginMethod)
        assertFalse(recreated.state.value.uhdUseCode)
        assertEquals("https://api.example", recreated.state.value.server)
        assertEquals("", recreated.state.value.password)
        assertEquals("", recreated.state.value.loginCode)
        assertFalse(recreated.state.value.success)
    }

    @Test
    fun completedConfigurationSaveCannotReopenAnAbandonedPage() = runTest {
        val saveStarted = CompletableDeferred<Unit>()
        val finishSave = CompletableDeferred<Unit>()
        val profiles = FlowProfiles(beforeSave = {
            saveStarted.complete(Unit)
            withContext(NonCancellable) { finishSave.await() }
        })
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        runCurrent()
        viewModel.selectMethod(LoginMethod.Code)
        viewModel.onServerDraftChange("https://api.example")
        viewModel.saveServer()
        runCurrent()
        assertTrue(saveStarted.isCompleted)
        viewModel.back()
        assertEquals(LoginStep.ChooseMethod, viewModel.state.value.step)
        finishSave.complete(Unit)
        runCurrent()

        assertEquals(LoginStep.ChooseMethod, viewModel.state.value.step)
        assertFalse(viewModel.state.value.loading)
        assertFalse(viewModel.state.value.success)
    }

    @Test
    fun expiredSessionReopensTheCorrectProviderWithoutAskingForItsAddress() = runTest {
        val profiles = FlowProfiles().apply {
            save(ServiceKind.UhdNow, "https://api.example")
            markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Code)
        }
        val viewModel = LoginViewModel(FlowAuth(lastKind = ServiceKind.UhdNow), profiles = profiles)
        runCurrent()
        viewModel.enterReauthentication()
        runCurrent()

        assertEquals(LoginStep.ChooseMethod, viewModel.state.value.step)
        assertEquals(ServiceKind.UhdNow, viewModel.state.value.serviceKind)
        viewModel.selectMethod(LoginMethod.Code)
        assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
        assertEquals("https://api.example", viewModel.state.value.server)
    }

    @Test
    fun rememberedCredentialsNeverFollowTheOtherProviderOrANewConfiguredAddress() = runTest {
        val profiles = FlowProfiles().apply {
            save(ServiceKind.Emby, "https://new-emby.example")
            save(ServiceKind.UhdNow, "https://api.example")
            markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Password)
        }
        val viewModel = LoginViewModel(FlowAuth(
            lastKind = ServiceKind.Emby,
            rememberedServer = "https://old-emby.example",
            rememberedUsername = "saved-viewer",
            rememberedPassword = "private-saved-password",
        ), profiles = profiles)
        runCurrent()
        assertEquals(ServiceKind.UhdNow, viewModel.state.value.serviceKind)
        assertEquals("", viewModel.state.value.username)
        assertEquals("", viewModel.state.value.password)
        viewModel.selectProvider(ServiceKind.Emby)
        runCurrent()
        assertEquals("https://new-emby.example", viewModel.state.value.server)
        assertEquals("", viewModel.state.value.username)
        assertEquals("", viewModel.state.value.password)
    }

    @Test
    fun matchingRememberedCredentialsAreBoundToTheOriginalUsername() = runTest {
        val profiles = FlowProfiles().apply {
            save(ServiceKind.UhdNow, "https://api.example")
            markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Password)
        }
        val viewModel = LoginViewModel(FlowAuth(
            lastKind = ServiceKind.UhdNow,
            rememberedServer = "https://API.EXAMPLE:443/",
            rememberedUsername = "saved-viewer",
            rememberedPassword = "private-saved-password",
        ), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        viewModel.selectMethod(LoginMethod.Password)
        assertEquals("saved-viewer", viewModel.state.value.username)
        assertEquals("private-saved-password", viewModel.state.value.password)
        viewModel.onUsernameChange("another-viewer")
        assertEquals("", viewModel.state.value.password)
    }

    @Test
    fun uhdWebBaseCanBeSavedForThePhoneCodeHelperWithoutChangingTheApiServer() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example/base") }
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        viewModel.selectMethod(LoginMethod.Code)

        assertTrue(viewModel.saveWebBase("https://web.example/login"))
        runCurrent()

        assertEquals("https://api.example/base", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        assertEquals("https://web.example/login", profiles.read(ServiceKind.UhdNow)?.webBaseUrl)
        assertEquals("https://web.example/login", viewModel.state.value.webBase)
        val restored = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        assertEquals("https://web.example/login", restored.state.value.webBase)
        viewModel.editServer()
        viewModel.onServerChange("new-api.example")
        viewModel.saveServer()
        runCurrent()
        assertEquals("", viewModel.state.value.webBase)
        assertNull(profiles.read(ServiceKind.UhdNow)?.webBaseUrl)
    }

    @Test
    fun phoneCodeHelperRejectsNonHttpsWebAddresses() = runTest {
        val profiles = FlowProfiles().apply { save(ServiceKind.UhdNow, "https://api.example") }
        val viewModel = LoginViewModel(FlowAuth(), profiles = profiles)
        runCurrent()
        viewModel.selectProvider(ServiceKind.UhdNow)
        viewModel.selectMethod(LoginMethod.Code)

        assertFalse(viewModel.saveWebBase("http://web.example/login"))
        assertEquals(LoginUiState.LoginField.WebAddress, viewModel.state.value.missingField)
        assertNull(profiles.read(ServiceKind.UhdNow)?.webBaseUrl)
    }
}

private class FlowProfiles(
    private val beforeSave: suspend () -> Unit = {},
) : ServerProfileStore {
    private val profiles = mutableMapOf<ServiceKind, ServerProfile>()
    private var lastKind = ServiceKind.Emby

    override suspend fun read(serviceKind: ServiceKind): ServerProfile? = profiles[serviceKind]

    override suspend fun save(serviceKind: ServiceKind, apiBaseUrl: String, webBaseUrl: String?): ServerProfile {
        beforeSave()
        val old = profiles[serviceKind]
        val normalized = apiBaseUrl.trimEnd('/')
        return ServerProfile(
            id = old?.id ?: "profile-${serviceKind.name}",
            serviceKind = serviceKind,
            apiBaseUrl = normalized,
            webBaseUrl = webBaseUrl ?: old?.takeIf { it.apiBaseUrl == normalized }?.webBaseUrl,
            lastLoginMethod = old?.takeIf { it.apiBaseUrl == normalized }?.lastLoginMethod,
        ).also { profiles[serviceKind] = it }
    }

    override suspend fun markLoginSuccess(serviceKind: ServiceKind, method: LoginMethod, apiBaseUrl: String?) {
        val old = profiles[serviceKind] ?: return
        if (apiBaseUrl != null && old.apiBaseUrl != apiBaseUrl.trimEnd('/')) return
        profiles[serviceKind] = old.copy(lastLoginMethod = method)
        lastKind = serviceKind
    }

    override suspend fun lastProvider(): ServiceKind = lastKind

    override suspend fun forget(serviceKind: ServiceKind) { profiles.remove(serviceKind) }
}

private class FlowAuth(
    private val result: NovumResult<Session> = successOf(Session("https://api.example", "token-fixture", "viewer", "viewer", "UHDNow", "device", ServiceKind.UhdNow)),
    private val lastKind: ServiceKind = ServiceKind.Emby,
    private val rememberedServer: String = "",
    private val rememberedUsername: String = "",
    private val rememberedPassword: String? = null,
) : AuthRepository {
    val submittedCodes = mutableListOf<String?>()
    override suspend fun login(rawServer: String, username: String, password: String, remember: Boolean): NovumResult<Session> = result
    override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
        submittedCodes += code
        return result
    }
    override suspend fun lastServiceKind(): ServiceKind = lastKind
    override suspend fun lastServer(): String = rememberedServer
    override suspend fun lastUsername(): String = rememberedUsername
    override suspend fun lastPassword(): String? = rememberedPassword
    override suspend fun restore(): Session? = null
    override suspend fun logout() = Unit
}
