package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import com.novum.tv.data.repository.team.TeamCredentialStore
import com.novum.tv.data.repository.team.UhdTeamRepository
import com.novum.tv.data.session.SessionSecretCipher
import com.novum.tv.testing.MainDispatcherRule
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UhdTeamViewModelTest {
    @get:Rule val dispatcher = MainDispatcherRule()

    @Test
    fun failedAuthorizationReadShowsAnErrorInsteadOfCrashingSettings() {
        val storage = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("storage unavailable") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                error("No write expected")
        }
        val cipher = object : SessionSecretCipher {
            override fun encrypt(plaintext: String): String = error("No encryption expected")
            override fun decrypt(ciphertext: String): String? = error("No decryption expected")
            override fun isEncrypted(value: String): Boolean = false
        }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val model = UhdTeamViewModel(UhdTeamRepository(UhdTeamClient(Json), TeamCredentialStore(storage, cipher)), context)

        assertFalse(model.state.value.loading)
        assertFalse(model.state.value.authorization.connected)
        assertNull(model.state.value.team)
        assertEquals(context.getString(R.string.uhd_team_error_network), model.state.value.error)
    }

    @Test
    fun lateInitialAuthorizationCannotUnlockAnInFlightConnection() {
        pendingConnectionRetainsItsActionLock(delayInitialAuthorization = true)
    }

    @Test
    fun unrelatedPreferencesCannotUnlockAnInFlightConnection() {
        pendingConnectionRetainsItsActionLock(delayInitialAuthorization = false)
    }

    @Test
    fun authorizationReadFailureCannotUnlockAnInFlightConnection() {
        pendingConnectionRetainsItsActionLock(delayInitialAuthorization = true, failAuthorization = true)
    }

    private fun pendingConnectionRetainsItsActionLock(delayInitialAuthorization: Boolean, failAuthorization: Boolean = false) {
        val storage = PausingPreferences(delayInitialAuthorization, failAuthorization)
        val cipher = object : SessionSecretCipher {
            override fun encrypt(plaintext: String): String = error("No encryption expected")
            override fun decrypt(ciphertext: String): String? = error("No decryption expected")
            override fun isEncrypted(value: String): Boolean = false
        }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val model = UhdTeamViewModel(UhdTeamRepository(UhdTeamClient(Json), TeamCredentialStore(storage, cipher)), context)
        try {
            model.connect("https://management.example", "fixture-key")
            assertTrue(storage.credentialReadStarted.isCompleted)
            assertTrue(model.state.value.loading)

            if (delayInitialAuthorization) storage.allowAuthorization.complete(Unit)
            else storage.changeUnrelatedPreference()

            // The authorization observer cannot finish the independent connect action.
            assertTrue(model.state.value.loading)
            model.connect("https://replacement.example", "replacement-key")
            model.disconnect(clear = true)
            assertEquals(1, storage.credentialReadCount)
            assertEquals(0, storage.credentialWrites)

            storage.finishCredentialRead.complete(Unit)
            assertFalse(model.state.value.loading)
            assertEquals(context.getString(R.string.uhd_team_error_network), model.state.value.error)
            assertNull(model.state.value.notice)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    private class PausingPreferences(delayInitialAuthorization: Boolean, private val failAuthorization: Boolean) : DataStore<Preferences> {
        private val values = MutableStateFlow(emptyPreferences())
        private var collectionCount = 0
        val allowAuthorization = CompletableDeferred<Unit>().apply {
            if (!delayInitialAuthorization) complete(Unit)
        }
        val credentialReadStarted = CompletableDeferred<Unit>()
        val finishCredentialRead = CompletableDeferred<Unit>()
        var credentialReadCount = 0
            private set
        var credentialWrites = 0
            private set

        override val data = flow {
            if (collectionCount++ == 0) {
                allowAuthorization.await()
                if (failAuthorization) throw IOException("authorization read unavailable")
                emitAll(values)
            } else {
                credentialReadCount++
                credentialReadStarted.complete(Unit)
                finishCredentialRead.await()
                throw IOException("credential read unavailable")
            }
        }

        fun changeUnrelatedPreference() {
            values.value = values.value.toMutablePreferences().apply {
                this[stringPreferencesKey("unrelated_playback_preference")] = "changed"
            }
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            credentialWrites++
            return transform(values.value).also { values.value = it }
        }
    }
}
