package com.novum.tv.data.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataStoreServerProfileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun configurationIsAvailableBeforeLoginAndSurvivesSessionLogoutAndOptOut() = runTest {
        val dataStore = createDataStore()
        val profiles = DataStoreServerProfileStore(dataStore)
        val saved = profiles.save(ServiceKind.UhdNow, "https://api.example:9443/base/")
        val sessions = DataStoreSessionStore(dataStore, TestSecretCipher())

        assertEquals("https://api.example:9443/base", saved.apiBaseUrl)
        assertNull(sessions.load())
        assertEquals("", sessions.lastServer())
        sessions.saveSession(Session("https://other.example", "private-token", "uid", "name", "Emby", "device"), "private-password")
        sessions.clear()
        assertEquals(saved, profiles.read(ServiceKind.UhdNow))
        sessions.setRememberCredentials(false)
        assertEquals(saved, DataStoreServerProfileStore(dataStore).read(ServiceKind.UhdNow))
        assertNull(sessions.rememberedPassword())
        assertNull(sessions.load())
    }

    @Test
    fun providersKeepIndependentAddressesMethodsAndStableIds() = runTest {
        val profiles = DataStoreServerProfileStore(createDataStore())
        val emby = profiles.save(ServiceKind.Emby, "http://emby.example:8096/emby/")
        val jellyfin = profiles.save(ServiceKind.Jellyfin, "https://jellyfin.example/base")
        val uhd = profiles.save(ServiceKind.UhdNow, "https://api.example/base", "https://web.example")
        profiles.markLoginSuccess(ServiceKind.Emby, LoginMethod.Password, emby.apiBaseUrl)
        profiles.markLoginSuccess(ServiceKind.Jellyfin, LoginMethod.Password, jellyfin.apiBaseUrl)
        profiles.markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Code, uhd.apiBaseUrl)

        assertNotEquals(emby.id, uhd.id)
        assertNotEquals(emby.id, jellyfin.id)
        assertEquals(jellyfin.copy(lastLoginMethod = LoginMethod.Password), profiles.read(ServiceKind.Jellyfin))
        assertEquals(emby.copy(lastLoginMethod = LoginMethod.Password), profiles.read(ServiceKind.Emby))
        assertEquals(uhd.copy(lastLoginMethod = LoginMethod.Code), profiles.read(ServiceKind.UhdNow))
        assertEquals(ServiceKind.UhdNow, profiles.lastProvider())
        val same = profiles.save(ServiceKind.UhdNow, "https://API.EXAMPLE:443/base/")
        assertEquals(uhd.id, same.id)
        assertEquals(uhd.webBaseUrl, same.webBaseUrl)
        assertEquals(LoginMethod.Code, same.lastLoginMethod)
    }

    @Test
    fun changingServerClearsOldWebAddressAndMethodWithoutChangingAnotherProvider() = runTest {
        val profiles = DataStoreServerProfileStore(createDataStore())
        val emby = profiles.save(ServiceKind.Emby, "https://emby.example")
        val old = profiles.save(ServiceKind.UhdNow, "https://old.example", "https://old-web.example")
        profiles.markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Password)
        val changed = profiles.save(ServiceKind.UhdNow, "https://new.example")

        assertEquals(old.id, changed.id)
        assertNull(changed.webBaseUrl)
        assertNull(changed.lastLoginMethod)
        assertEquals(emby, profiles.read(ServiceKind.Emby))
        profiles.markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Password, "https://old.example")
        assertNull(profiles.read(ServiceKind.UhdNow)?.lastLoginMethod)
    }

    @Test
    fun migratesOnlyTheLegacyProviderWithoutReadingOrChangingItsSecrets() = runTest {
        val dataStore = createDataStore()
        dataStore.edit {
            it[stringPreferencesKey("session_server")] = "https://api.example/base/"
            it[stringPreferencesKey("session_service_kind")] = "UhdNow"
            it[stringPreferencesKey("session_token")] = "encrypted-token-fixture"
            it[stringPreferencesKey("session_password_ciphertext")] = "encrypted-password-fixture"
        }
        val before = dataStore.data.first().asMap().filterKeys { it.name.startsWith("session_") }
        val profiles = DataStoreServerProfileStore(dataStore)

        assertEquals("https://api.example/base", profiles.read(ServiceKind.UhdNow)?.apiBaseUrl)
        assertNull(profiles.read(ServiceKind.Emby))
        assertEquals(ServiceKind.UhdNow, profiles.lastProvider())
        assertEquals(before, dataStore.data.first().asMap().filterKeys { it.name.startsWith("session_") })
        val first = profiles.read(ServiceKind.UhdNow)
        assertEquals(first, DataStoreServerProfileStore(dataStore).read(ServiceKind.UhdNow))
    }

    @Test
    fun migrationDoesNotOverwriteNewProfilesOrReplayAfterForget() = runTest {
        val dataStore = createDataStore()
        dataStore.edit {
            it[stringPreferencesKey("session_server")] = "https://legacy.example"
            it[stringPreferencesKey("session_service_kind")] = "UhdNow"
            it[stringPreferencesKey("server_profile_uhdnow_id")] = "existing-id"
            it[stringPreferencesKey("server_profile_uhdnow_api")] = "https://new.example"
            it[stringPreferencesKey("server_profile_uhdnow_method")] = "Password"
            it[stringPreferencesKey("server_profiles_last_provider")] = "Emby"
        }
        val profiles = DataStoreServerProfileStore(dataStore)
        assertEquals(ServerProfile("existing-id", ServiceKind.UhdNow, "https://new.example", lastLoginMethod = LoginMethod.Password), profiles.read(ServiceKind.UhdNow))
        assertEquals(ServiceKind.Emby, profiles.lastProvider())
        profiles.forget(ServiceKind.UhdNow)
        assertNull(DataStoreServerProfileStore(dataStore).read(ServiceKind.UhdNow))
        assertEquals("https://legacy.example", dataStore.data.first()[stringPreferencesKey("session_server")])
    }

    @Test
    fun preProviderLegacyInstallMigratesToEmbyButUnknownProviderDoesNot() = runTest {
        val legacy = createDataStore()
        legacy.edit { it[stringPreferencesKey("session_server")] = "http://emby.example:8096" }
        val oldStore = DataStoreServerProfileStore(legacy)
        assertEquals("http://emby.example:8096", oldStore.read(ServiceKind.Emby)?.apiBaseUrl)
        assertNull(oldStore.read(ServiceKind.UhdNow))

        val unknown = createDataStore()
        unknown.edit {
            it[stringPreferencesKey("session_server")] = "https://unknown.example"
            it[stringPreferencesKey("session_service_kind")] = "FutureProvider"
        }
        val unknownStore = DataStoreServerProfileStore(unknown)
        assertNull(unknownStore.read(ServiceKind.Emby))
        assertNull(unknownStore.read(ServiceKind.UhdNow))
    }

    @Test
    fun noProfileOrSuccessfulLoginDefaultsToEmbyAndDoesNotInventAServer() = runTest {
        val profiles = DataStoreServerProfileStore(createDataStore())
        assertEquals(ServiceKind.Emby, profiles.lastProvider())
        assertNull(profiles.read(ServiceKind.Emby))
        assertNull(profiles.read(ServiceKind.UhdNow))
        profiles.markLoginSuccess(ServiceKind.UhdNow, LoginMethod.Code)
        assertEquals(ServiceKind.Emby, profiles.lastProvider())
    }

    @Test
    fun rejectsCredentialsAndParametersBeforeSavingOrdinaryPreferences() = runTest {
        val dataStore = createDataStore()
        val profiles = DataStoreServerProfileStore(dataStore)
        val invalid = listOf(
            "https://name:private-password@api.example",
            "https://api.example?token=private-token",
            "https://api.example#private-token",
            "ftp://api.example",
            "api.example",
        )
        for (address in invalid) {
            var rejected = false
            try { profiles.save(ServiceKind.UhdNow, address) }
            catch (_: IllegalArgumentException) { rejected = true }
            assertTrue(address, rejected)
        }
        var rejectedWeb = false
        try { profiles.save(ServiceKind.UhdNow, "https://api.example", "http://web.example") }
        catch (_: IllegalArgumentException) { rejectedWeb = true }
        assertTrue(rejectedWeb)
        assertFalse(dataStore.data.first().asMap().values.any { it.toString().contains("private-") })
        assertNull(profiles.read(ServiceKind.UhdNow))
    }

    @Test
    fun invalidLegacyUrlIsNotCopiedIntoProfiles() = runTest {
        val dataStore = createDataStore()
        dataStore.edit { it[stringPreferencesKey("session_server")] = "https://user:password@old.example" }
        val profiles = DataStoreServerProfileStore(dataStore)
        assertNull(profiles.read(ServiceKind.Emby))
        assertFalse(dataStore.data.first().asMap().filterKeys { it.name.startsWith("server_profile_") }.values.any { it.toString().contains("password") })
    }

    @Test
    fun diskReadFailurePropagatesWithoutCreatingEmptyConfiguration() = runTest {
        val failing = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("disk unavailable") }
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw AssertionError("A failed read must not overwrite storage")
        }
        var failed = false
        try { DataStoreServerProfileStore(failing).read(ServiceKind.Emby) }
        catch (_: IOException) { failed = true }
        assertTrue(failed)
    }

    private fun CoroutineScope.createDataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = this,
        produceFile = { File(temporaryFolder.newFolder(), "profiles.preferences_pb") },
    )

    private class TestSecretCipher : SessionSecretCipher {
        override fun encrypt(plaintext: String): String = "test:v1:" + plaintext.reversed()
        override fun decrypt(ciphertext: String): String? = ciphertext.takeIf(::isEncrypted)?.removePrefix("test:v1:")?.reversed()
        override fun isEncrypted(value: String): Boolean = value.startsWith("test:v1:")
    }
}
