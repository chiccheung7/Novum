package com.novum.tv.data.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shares the process DataStore while keeping configuration outside all session/secret keys. */
class DataStoreServerProfileStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : ServerProfileStore {
    override suspend fun read(serviceKind: ServiceKind): ServerProfile? {
        migrateLegacyProfile()
        return dataStore.data.first().profile(serviceKind)
    }

    override suspend fun save(
        serviceKind: ServiceKind,
        apiBaseUrl: String,
        webBaseUrl: String?,
    ): ServerProfile {
        val api = requireNotNull(normalizeAddress(apiBaseUrl)) { "Invalid API base URL" }
        val web = webBaseUrl?.let {
            requireNotNull(normalizeAddress(it, httpsOnly = true)) { "Invalid web base URL" }
        }
        migrateLegacyProfile()
        var saved: ServerProfile? = null
        dataStore.edit { preferences ->
            val existing = preferences.profile(serviceKind)
            val sameServer = existing?.apiBaseUrl == api
            val profile = ServerProfile(
                id = existing?.id ?: UUID.randomUUID().toString(),
                serviceKind = serviceKind,
                apiBaseUrl = api,
                webBaseUrl = web ?: existing?.webBaseUrl?.takeIf { sameServer },
                lastLoginMethod = existing?.lastLoginMethod?.takeIf { sameServer },
            )
            preferences.writeProfile(profile)
            saved = profile
        }
        return requireNotNull(saved)
    }

    override suspend fun markLoginSuccess(
        serviceKind: ServiceKind,
        method: LoginMethod,
        apiBaseUrl: String?,
    ) {
        val expectedAddress = apiBaseUrl?.let { requireNotNull(normalizeAddress(it)) }
        migrateLegacyProfile()
        dataStore.edit { preferences ->
            val profile = preferences.profile(serviceKind) ?: return@edit
            if (expectedAddress != null && profile.apiBaseUrl != expectedAddress) return@edit
            preferences[ProfileKeys.lastProvider] = serviceKind.name
            preferences.writeProfile(profile.copy(lastLoginMethod = method))
        }
    }

    override suspend fun lastProvider(): ServiceKind {
        migrateLegacyProfile()
        return parseProvider(dataStore.data.first()[ProfileKeys.lastProvider]) ?: ServiceKind.Emby
    }

    override suspend fun forget(serviceKind: ServiceKind) {
        migrateLegacyProfile()
        dataStore.edit { preferences ->
            val keys = ProfileKeys.forProvider(serviceKind)
            preferences.remove(keys.id)
            preferences.remove(keys.api)
            preferences.remove(keys.web)
            preferences.remove(keys.method)
            // Do not clear the migration marker: forgetting must not re-import the legacy address.
            if (preferences[ProfileKeys.lastProvider] == serviceKind.name) {
                preferences.remove(ProfileKeys.lastProvider)
            }
        }
    }

    private suspend fun migrateLegacyProfile() {
        if (dataStore.data.first()[ProfileKeys.migrated] == true) return
        dataStore.edit { preferences ->
            if (preferences[ProfileKeys.migrated] == true) return@edit
            // Old releases had one global address. Bind it only to the recorded provider.
            // A missing kind belongs to pre-UHDNow releases; an unknown kind is never Emby.
            val rawKind = preferences[ProfileKeys.legacyProvider]
            val provider = if (rawKind == null) ServiceKind.Emby else parseProvider(rawKind)
            val address = preferences[ProfileKeys.legacyServer]?.let(::normalizeAddress)
            if (provider != null && address != null) {
                if (preferences.profile(provider) == null) {
                    preferences.writeProfile(ServerProfile(
                        id = UUID.randomUUID().toString(),
                        serviceKind = provider,
                        apiBaseUrl = address,
                    ))
                }
                if (preferences[ProfileKeys.lastProvider] == null) {
                    preferences[ProfileKeys.lastProvider] = provider.name
                }
            }
            preferences[ProfileKeys.migrated] = true
        }
    }
}

private object ProfileKeys {
    val migrated = booleanPreferencesKey("server_profiles_migrated_v1")
    val lastProvider = stringPreferencesKey("server_profiles_last_provider")
    val legacyServer = stringPreferencesKey("session_server")
    val legacyProvider = stringPreferencesKey("session_service_kind")

    data class ProviderKeys(val providerId: String) {
        val id = stringPreferencesKey("server_profile_${providerId}_id")
        val api = stringPreferencesKey("server_profile_${providerId}_api")
        val web = stringPreferencesKey("server_profile_${providerId}_web")
        val method = stringPreferencesKey("server_profile_${providerId}_method")
    }

    fun forProvider(kind: ServiceKind): ProviderKeys = ProviderKeys(when (kind) {
        ServiceKind.Emby -> "emby"
        ServiceKind.Jellyfin -> "jellyfin"
        ServiceKind.UhdNow -> "uhdnow"
    })
}

private fun Preferences.profile(kind: ServiceKind): ServerProfile? {
    val keys = ProfileKeys.forProvider(kind)
    val id = this[keys.id]?.takeIf { it.isNotBlank() } ?: return null
    val api = this[keys.api]?.let(::normalizeAddress) ?: return null
    return ServerProfile(
        id = id,
        serviceKind = kind,
        apiBaseUrl = api,
        webBaseUrl = this[keys.web]?.let { normalizeAddress(it, httpsOnly = true) },
        lastLoginMethod = this[keys.method]?.let { value ->
            LoginMethod.entries.firstOrNull { it.name == value }
        },
    )
}

private fun MutablePreferences.writeProfile(profile: ServerProfile) {
    val keys = ProfileKeys.forProvider(profile.serviceKind)
    this[keys.id] = profile.id
    this[keys.api] = profile.apiBaseUrl
    val web = profile.webBaseUrl
    if (web == null) remove(keys.web) else this[keys.web] = web
    val method = profile.lastLoginMethod
    if (method == null) remove(keys.method) else this[keys.method] = method.name
}

private fun parseProvider(value: String?): ServiceKind? = ServiceKind.entries.firstOrNull { it.name == value }

/** Ordinary preferences must never retain credentials embedded in a URL. */
private fun normalizeAddress(value: String, httpsOnly: Boolean = false): String? = value.trim()
    .toHttpUrlOrNull()
    ?.takeIf {
        (!httpsOnly || it.isHttps) && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null
    }
    ?.toString()
    ?.trimEnd('/')
