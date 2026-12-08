package com.novum.tv.ui.screen.login

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.LoginIntent
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.testing.MainDispatcherRule
import com.novum.tv.testing.NoopAuthRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UhdLoginViewModelTest {
    @get:Rule val dispatcher = MainDispatcherRule()

    @Test fun codeKeepsLeadingZerosAndIsDiscardedAfterOneRedemption() = runTest {
        var received: String? = null
        var calls = 0
        val auth = object : AuthRepository by NoopAuthRepository {
            override suspend fun loginUhdForIntent(
                intent: LoginIntent, rawServer: String, username: String, password: String,
                code: String?, remember: Boolean,
            ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

            override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
                received = code; calls++
                return NovumResult.Failure(NovumError.Server(409, "new code required"))
            }
        }
        val model = LoginViewModel(auth)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onServerChange("https://access.example")
        model.onLoginCodeChange("00123456")
        model.submit()
        assertEquals("00123456", received)
        assertEquals("", model.state.value.loginCode)
        model.submit()
        assertEquals(1, calls)
        assertEquals(LoginUiState.LoginField.Code, model.state.value.missingField)
    }

    @Test fun changingServiceDoesNotReuseTheOtherProvidersPassword() {
        val model = LoginViewModel(NoopAuthRepository)
        model.onUsernameChange("fixture-user")
        model.onPasswordChange("fixture-password")
        model.onServiceKindChange(ServiceKind.UhdNow)
        assertEquals("", model.state.value.password)
        assertEquals("", model.state.value.username)
        assertTrue(model.state.value.uhdUseCode)
    }

    @Test fun selectingTheActiveMethodKeepsTheCurrentInput() {
        val model = LoginViewModel(NoopAuthRepository)
        model.onServiceKindChange(ServiceKind.UhdNow)
        model.onLoginCodeChange("00123456")
        model.onUhdMethodChange(true)
        assertEquals("00123456", model.state.value.loginCode)

        model.onUhdMethodChange(false)
        assertEquals("", model.state.value.loginCode)
        model.onPasswordChange("fixture-password")
        model.onUhdMethodChange(false)
        assertEquals("fixture-password", model.state.value.password)
    }
}
