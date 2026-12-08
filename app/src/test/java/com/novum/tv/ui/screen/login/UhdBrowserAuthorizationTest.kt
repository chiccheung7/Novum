package com.novum.tv.ui.screen.login

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.LoginIntent
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopAuthRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UhdBrowserAuthorizationTest {
    @get:Rule val dispatcher = MainDispatcherRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val preferences get() = context.getSharedPreferences("uhd_browser_authorization", Context.MODE_PRIVATE)

    @Before fun reset() { preferences.edit().clear().commit() }

    @Test fun callbackRejectsForgedDuplicateAndMalformedParameters() {
        val good = "uhdnow://novum/auth?state=expected&code=04281753"
        assertEquals("04281753", UhdBrowserAuthorization.parseCallback(good, "expected"))
        listOf(
            good.replace("novum", "impostor"), good.replace("/auth", "/other"),
            good.replace("uhdnow:", "https:"), good.replace("expected", "wrong"),
            "$good&state=expected", "$good&code=04281753", "$good&error=access_denied",
            good.replace("04281753", "４２８１７５３"), good.replace("novum", "user@novum"),
            "$good#fragment", good.replace("04281753", "4281753"),
        ).forEach { assertNull(it, UhdBrowserAuthorization.parseCallback(it, "expected")) }
        assertEquals("access_denied", UhdBrowserAuthorization.parseCallback("uhdnow://novum/auth?error=access_denied&state=expected", "expected"))
    }

    @Test fun requestSurvivesProcessRecreationAndIsConsumedExactlyOnce() {
        val first = UhdBrowserAuthorization(context)
        val url = first.begin("https://access.example:8443/api-root", "https://web.example/login", true).toHttpUrl()
        assertEquals("/authorize", url.encodedPath)
        assertEquals("uhdnow://novum/auth", url.queryParameter("callback"))
        val nonce = requireNotNull(url.queryParameter("state"))
        assertEquals(64, nonce.length)
        val restored = UhdBrowserAuthorization(context)
        restored.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        val result = restored.takeResult() as UhdBrowserAuthorization.Result.Code
        assertEquals("https://access.example:8443/api-root", result.apiBase)
        assertEquals("04281753", result.code)
        assertTrue(result.remember)
        assertFalse(restored.waiting)
        assertFalse(preferences.all.values.any { it.toString().contains("04281753") })
        restored.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        assertNull(restored.takeResult())
    }

    @Test fun newRequestInvalidatesPriorStateAndCancelCannotBeReplayed() {
        val authorization = UhdBrowserAuthorization(context)
        val old = authorization.begin("https://api.example", "https://web.example", true).toHttpUrl().queryParameter("state")
        val fresh = authorization.begin("https://api.example", "https://web.example", false).toHttpUrl().queryParameter("state")
        assertNotEquals(old, fresh)
        authorization.receive("uhdnow://novum/auth?state=$old&code=04281753")
        assertNull(authorization.takeResult())
        assertTrue(authorization.waiting)
        assertEquals("", authorization.rememberedWebBase)
        authorization.cancel()
        authorization.receive("uhdnow://novum/auth?state=$fresh&code=04281753")
        assertNull(authorization.takeResult())
    }

    @Test fun expiredPendingRequestNeverConsumesTheCode() {
        val authorization = UhdBrowserAuthorization(context)
        val nonce = authorization.begin("https://api.example", "https://web.example", true).toHttpUrl().queryParameter("state")
        preferences.edit().putLong("started", System.currentTimeMillis() - 11 * 60 * 1000L).commit()
        authorization.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        assertNull(authorization.takeResult())
        assertFalse(authorization.waiting)
    }

    @Test fun validCallbackUsesItsSavedApiAndNeverRetriesAnUncertainExchange() = runTest {
        val authorization = UhdBrowserAuthorization(context)
        val calls = mutableListOf<Pair<String, String?>>()
        val auth = object : AuthRepository by NoopAuthRepository {
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

            override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
                calls += rawServer to code
                assertTrue(username.isEmpty() && password.isEmpty())
                assertFalse(remember)
                return NovumResult.Failure(NovumError.Network())
            }
        }
        val model = LoginViewModel(auth, authorization)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://original-api.example:8443")
        model.onWebBaseChange("https://web.example")
        model.onRememberChange(false)
        val nonce = requireNotNull(model.beginBrowserLogin()).toHttpUrl().queryParameter("state")
        val callback = "uhdnow://novum/auth?state=$nonce&code=04281753"
        authorization.receive(callback)
        authorization.receive(callback)
        assertEquals(listOf("https://original-api.example:8443/" to "04281753"), calls)
        assertFalse(model.state.value.browserWaiting)
        assertFalse(model.state.value.loading)
        assertNotNull(model.state.value.networkError)
    }

    @Test fun editingApiOrSwitchingServiceCancelsPendingAuthorization() {
        val authorization = UhdBrowserAuthorization(context)
        val model = LoginViewModel(NoopAuthRepository, authorization)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://api.example")
        model.onWebBaseChange("https://web.example")
        assertNotNull(model.beginBrowserLogin())
        model.onServerChange("https://another.example")
        assertFalse(authorization.waiting)
        assertFalse(model.state.value.browserWaiting)
        assertNotNull(model.beginBrowserLogin())
        model.onServiceKindChange(ServiceKind.Emby)
        assertFalse(authorization.waiting)
    }

    @Test fun coldCallbackOwnsTheFormEvenWhenOldEmbyPrefillReturnsAfterExchange() = runTest {
        val authorization = UhdBrowserAuthorization(context)
        val nonce = authorization.begin("https://callback-api.example:8443/root", "https://web.example", false)
            .toHttpUrl().queryParameter("state")
        authorization.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        val prefill = CompletableDeferred<Unit>()
        val exchange = CompletableDeferred<Unit>()
        val repository = object : AuthRepository by NoopAuthRepository {
            override suspend fun lastServer(): String { prefill.await(); return "https://old-emby.example" }
            override suspend fun lastUsername() = "previous-user"
            override suspend fun lastPassword() = "previous-password"
            override suspend fun shouldRememberCredentials() = true
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

            override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
                assertEquals("https://callback-api.example:8443/root", rawServer)
                assertFalse(remember)
                exchange.await()
                return NovumResult.Failure(NovumError.Network())
            }
        }
        val model = LoginViewModel(repository, authorization)
        assertTrue(model.state.value.loading)
        assertEquals(ServiceKind.UhdNow, model.state.value.serviceKind)
        assertEquals("https://callback-api.example:8443/root", model.state.value.server)
        assertFalse(model.state.value.remember)
        exchange.complete(Unit)
        prefill.complete(Unit)
        assertFalse(model.state.value.loading)
        assertTrue(model.state.value.prefillComplete)
        assertEquals(ServiceKind.UhdNow, model.state.value.serviceKind)
        assertEquals("https://callback-api.example:8443/root", model.state.value.server)
        assertFalse(model.state.value.remember)
        assertEquals("", model.state.value.username)
        assertEquals("", model.state.value.password)
        assertNotNull(model.state.value.networkError)
    }

    @Test fun changingRememberChoiceInvalidatesPendingCallbackBeforeItCanSaveCredentials() = runTest {
        val authorization = UhdBrowserAuthorization(context)
        var exchanges = 0
        val repository = object : AuthRepository by NoopAuthRepository {
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

            override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
                exchanges++
                return NovumResult.Failure(NovumError.Network())
            }
        }
        val model = LoginViewModel(repository, authorization)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://api.example")
        model.onWebBaseChange("https://web.example")
        val nonce = requireNotNull(model.beginBrowserLogin()).toHttpUrl().queryParameter("state")
        model.onRememberChange(false)
        authorization.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        assertEquals(0, exchanges)
        assertFalse(model.state.value.remember)
        assertFalse(model.state.value.browserWaiting)
        assertFalse(authorization.waiting)
        assertEquals("", authorization.rememberedWebBase)
    }

    @Test fun exchangeKeepsItsIdentityAndChoiceImmutableUntilItFinishes() = runTest {
        val authorization = UhdBrowserAuthorization(context)
        val exchange = CompletableDeferred<Unit>()
        var rememberWrites = 0
        val repository = object : AuthRepository by NoopAuthRepository {
            override suspend fun setRememberCredentials(remember: Boolean) { rememberWrites++ }
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

            override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
                exchange.await()
                return NovumResult.Failure(NovumError.Network())
            }
        }
        val model = LoginViewModel(repository, authorization)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://api.example")
        model.onWebBaseChange("https://web.example")
        val nonce = requireNotNull(model.beginBrowserLogin()).toHttpUrl().queryParameter("state")
        authorization.receive("uhdnow://novum/auth?state=$nonce&code=04281753")
        assertTrue(model.state.value.loading)
        val before = model.state.value
        model.onRememberChange(false)
        model.onServerChange("https://other.example")
        model.onPortChange("8096")
        model.onProtocolChange("http")
        model.onUsernameChange("other-user")
        model.onPasswordChange("other-password")
        model.onLoginCodeChange("87654321")
        model.onWebBaseChange("https://other-web.example")
        assertEquals(before, model.state.value)
        assertEquals(0, rememberWrites)
        exchange.complete(Unit)
        assertFalse(model.state.value.loading)
        model.onRememberChange(false)
        assertFalse(model.state.value.remember)
        assertEquals(1, rememberWrites)
    }

    @Test fun leavingDuringCallbackExchangeRevokesItsIntentAndIgnoresItsLateResult() = runTest {
        val authorization = UhdBrowserAuthorization(context)
        val exchange = CompletableDeferred<Unit>()
        var submittedIntent: LoginIntent? = null
        var revokedIntent: LoginIntent? = null
        val repository = object : AuthRepository by NoopAuthRepository {
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> {
                submittedIntent = intent
                withContext(NonCancellable) { exchange.await() }
                return NovumResult.Success(Session(rawServer, "fixture-token", "viewer", "viewer", "UHDNow", "device", ServiceKind.UhdNow))
            }
            override suspend fun invalidateLoginIntent(intent: LoginIntent) { revokedIntent = intent }
        }
        val model = LoginViewModel(repository, authorization)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://api.example")
        model.onWebBaseChange("https://web.example")
        val nonce = requireNotNull(model.beginBrowserLogin()).toHttpUrl().queryParameter("state")
        authorization.receive("uhdnow://novum/auth?state=$nonce&code=00123456")
        assertTrue(model.state.value.loading)
        assertNotNull(submittedIntent)

        model.back()
        assertSame(submittedIntent, revokedIntent)
        assertEquals(LoginStep.ChooseMethod, model.state.value.step)
        assertFalse(model.state.value.loading)
        exchange.complete(Unit)

        assertFalse(model.state.value.success)
        assertFalse(model.state.value.loading)
        assertEquals(LoginStep.ChooseMethod, model.state.value.step)
        assertNull(model.state.value.networkError)
    }
}
