package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import com.novum.tv.data.repository.team.TeamCredentialStore
import com.novum.tv.data.repository.team.UhdTeamRepository
import com.novum.tv.data.session.SessionSecretCipher
import com.novum.tv.testing.MainDispatcherRule
import java.io.IOException
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
}
