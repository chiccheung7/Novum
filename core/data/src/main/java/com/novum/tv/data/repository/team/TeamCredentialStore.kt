package com.novum.tv.data.repository.team

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.novum.tv.data.remote.uhd.team.TeamCredential
import com.novum.tv.data.session.SessionSecretCipher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class TeamAuthorizationStatus(val baseUrl: String = "", val hasCredential: Boolean = false, val connected: Boolean = false)

/** Independent team_* keys; playback logout and its credential storage are untouched. */
@Singleton
class TeamCredentialStore @Inject constructor(private val dataStore: DataStore<Preferences>, private val cipher: SessionSecretCipher) {
    val status = dataStore.data.map { values -> TeamAuthorizationStatus(values[BASE].orEmpty(), !values[KEY].isNullOrEmpty(), values[CONNECTED] == true) }

    suspend fun credential(requireConnected: Boolean = true): TeamCredential? {
        val values = dataStore.data.first()
        if (requireConnected && values[CONNECTED] != true) return null
        val key = withContext(Dispatchers.IO) { values[KEY]?.let(cipher::decrypt)?.takeIf { it.isNotBlank() } } ?: return null
        val base = values[BASE]?.takeIf { it.isNotBlank() } ?: return null
        return TeamCredential(base, key, values[REVISION] ?: 0)
    }

    /** Call only after GET /api/v2/team has successfully verified this explicit credential. */
    suspend fun saveVerified(baseUrl: String, apiKey: String) {
        val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(apiKey) }
        require(cipher.isEncrypted(encrypted)) { "团队凭证加密失败。" }
        dataStore.edit { values ->
            values[BASE] = baseUrl; values[KEY] = encrypted; values[CONNECTED] = true
            values[REVISION] = (values[REVISION] ?: 0) + 1
        }
    }

    suspend fun disconnect(expectedRevision: Long? = null) {
        dataStore.edit { values ->
            if (expectedRevision == null || values[REVISION] == expectedRevision) {
                values[CONNECTED] = false
                values[REVISION] = (values[REVISION] ?: 0) + 1
            }
        }
    }

    suspend fun clear() {
        dataStore.edit { values ->
            values.remove(BASE); values.remove(KEY); values.remove(CONNECTED)
            values[REVISION] = (values[REVISION] ?: 0) + 1
        }
    }

    suspend fun isCurrent(credential: TeamCredential): Boolean = dataStore.data.first().let {
        it[CONNECTED] == true && (it[REVISION] ?: 0) == credential.revision && it[BASE] == credential.baseUrl
    }

    private companion object {
        val BASE = stringPreferencesKey("team_management_base")
        val KEY = stringPreferencesKey("team_management_api_key_encrypted")
        val CONNECTED = booleanPreferencesKey("team_management_connected")
        val REVISION = longPreferencesKey("team_management_revision")
    }
}
