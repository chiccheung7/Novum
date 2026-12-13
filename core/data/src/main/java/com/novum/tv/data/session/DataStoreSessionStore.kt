package com.novum.tv.data.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * 基于 Preferences DataStore 的会话存储。
 *
 * 设备 id 与会话分开：退出登录不清设备 id，保证服务端看到的仍是同一台电视
 * （Emby 用它关联播放进度与设备配置）。
 *
 * @param dataStore 与设置共用的进程级 DataStore。
 */
class DataStoreSessionStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val secretCipher: SessionSecretCipher,
) : SessionStore {

    /** Convenience constructor used by the opt-in instrumentation login seed. */
    constructor(dataStore: DataStore<Preferences>) : this(dataStore, AndroidKeyStoreSessionSecretCipher())

    override val session: Flow<Session?> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences.toSession(secretCipher) }
        .distinctUntilChanged()

    override suspend fun load(): Session? {
        migrateLegacyToken()
        // Session restoration must distinguish an empty store from a failed disk read.
        // Startup surfaces IO errors so the entry screen can offer a retry.
        return dataStore.data.first().toSession(secretCipher)
    }

    override suspend fun save(
        server: String,
        token: String,
        userId: String,
        userName: String,
        serverName: String,
        rememberedPassword: String?,
    ) {
        saveSession(Session(server, token, userId, userName, serverName, deviceId()), rememberedPassword)
    }

    override suspend fun saveSession(value: Session, rememberedPassword: String?) {
        val encryptedToken = secretCipher.encrypt(value.token)
        val encryptedPassword = rememberedPassword?.let(secretCipher::encrypt)
        dataStore.edit { preferences ->
            preferences[SessionKeys.Server] = value.server
            preferences[SessionKeys.Token] = encryptedToken
            preferences[SessionKeys.UserId] = value.userId
            preferences[SessionKeys.UserName] = value.userName
            preferences[SessionKeys.ServerName] = value.serverName
            preferences[SessionKeys.LastUsername] = value.userName
            preferences[SessionKeys.ServiceKind] = value.serviceKind.name
            preferences[SessionKeys.AccountServer] = value.accountServer
            val expiry = value.expiresAt
            if (expiry == null) preferences.remove(SessionKeys.ExpiresAt)
            else preferences[SessionKeys.ExpiresAt] = expiry
            // A login code is consumed once and must never be stored as a password.
            preferences[SessionKeys.RememberCredentials] = value.serviceKind == ServiceKind.UhdNow || encryptedPassword != null
            if (encryptedPassword == null) {
                preferences.remove(SessionKeys.RememberedPassword)
            } else {
                preferences[SessionKeys.RememberedPassword] = encryptedPassword
            }
            if (preferences[SessionKeys.DeviceId].isNullOrBlank()) {
                preferences[SessionKeys.DeviceId] = UUID.randomUUID().toString()
            }
        }
    }

    override suspend fun lastServiceKind(): ServiceKind = dataStore.data.first().let {
        runCatching { ServiceKind.valueOf(it[SessionKeys.ServiceKind].orEmpty()) }.getOrDefault(ServiceKind.Emby)
    }

    override suspend fun saveIdentity(server: String, username: String) = saveIdentity(server, username, ServiceKind.Emby)

    override suspend fun saveIdentity(server: String, username: String, serviceKind: ServiceKind) {
        dataStore.edit { preferences ->
            preferences[SessionKeys.Server] = server
            preferences[SessionKeys.LastUsername] = username
            preferences[SessionKeys.ServiceKind] = serviceKind.name
            // 未选择记住凭证：确保不残留 token 或密码。
            preferences.clearSessionAndSecrets()
            preferences[SessionKeys.RememberCredentials] = false
        }
    }

    override suspend fun clear() {
        dataStore.edit { preferences ->
            // 刻意保留 Server / LastUsername：登录页需要预填，减少遥控器输入
            preferences.clearSession(preserveRememberedPassword = true)
        }
    }

    override suspend fun lastServer(): String = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences[SessionKeys.Server].orEmpty() }
        .first()

    override suspend fun lastUsername(): String = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences[SessionKeys.LastUsername].orEmpty() }
        .first()

    override suspend fun rememberedPassword(): String? = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences[SessionKeys.RememberedPassword]?.let(secretCipher::decrypt) }
        .first()

    override suspend fun shouldRememberCredentials(): Boolean = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences -> preferences[SessionKeys.RememberCredentials] ?: true }
        .first()

    override suspend fun setRememberCredentials(remember: Boolean) {
        dataStore.edit { preferences ->
            preferences[SessionKeys.RememberCredentials] = remember
            if (!remember) preferences.clearSessionAndSecrets()
        }
    }

    override suspend fun deviceId(): String {
        val existing = dataStore.data
            .catch { throwable ->
                if (throwable is IOException) emit(emptyPreferences()) else throw throwable
            }
            .map { preferences -> preferences[SessionKeys.DeviceId] }
            .first()
        if (!existing.isNullOrBlank()) return existing

        val generated = UUID.randomUUID().toString()
        dataStore.edit { preferences ->
            if (preferences[SessionKeys.DeviceId].isNullOrBlank()) {
                preferences[SessionKeys.DeviceId] = generated
            }
        }
        return dataStore.data.first()[SessionKeys.DeviceId] ?: generated
    }

    /** Encrypts tokens written by older releases before continuing automatic sign-in. */
    private suspend fun migrateLegacyToken() {
        val snapshot = dataStore.data.first()
        val storedToken = snapshot[SessionKeys.Token]?.takeIf { it.isNotBlank() } ?: return
        if (secretCipher.isEncrypted(storedToken)) return

        // If Keystore migration fails, discard the plaintext token rather than retain it at rest.
        val encryptedToken = runCatching { secretCipher.encrypt(storedToken) }.getOrNull()
        dataStore.edit { preferences ->
            if (preferences[SessionKeys.Token] == storedToken) {
                if (encryptedToken == null) {
                    preferences.clearSessionAndSecrets()
                    preferences[SessionKeys.RememberCredentials] = false
                } else {
                    preferences[SessionKeys.Token] = encryptedToken
                }
            }
        }
    }

}

/** 键位保持稳定，重命名会导致用户被登出。 */
private object SessionKeys {
    val Server = stringPreferencesKey("session_server")
    val Token = stringPreferencesKey("session_token")
    val UserId = stringPreferencesKey("session_uid")
    val UserName = stringPreferencesKey("session_uname")
    val ServerName = stringPreferencesKey("session_sname")
    val DeviceId = stringPreferencesKey("session_device_id")
    val ServiceKind = stringPreferencesKey("session_service_kind")
    val ExpiresAt = stringPreferencesKey("session_expires_at")
    val AccountServer = stringPreferencesKey("session_account_server")
    val RememberedPassword = stringPreferencesKey("session_password_ciphertext")
    val RememberCredentials = booleanPreferencesKey("session_remember_credentials")
    /** 「记住登录」关闭时也保留的用户名，仅用于预填；不参与会话判定。 */
    val LastUsername = stringPreferencesKey("session_last_username")
}

/** 从偏好快照构造会话；任一关键字段缺失即视为未登录。 */
private fun Preferences.toSession(secretCipher: SessionSecretCipher): Session? {
    val server = this[SessionKeys.Server].orEmpty()
    val storedToken = this[SessionKeys.Token].orEmpty()
    if (!secretCipher.isEncrypted(storedToken)) return null
    val token = secretCipher.decrypt(storedToken).orEmpty()
    val userId = this[SessionKeys.UserId].orEmpty()
    val kind = runCatching { ServiceKind.valueOf(this[SessionKeys.ServiceKind].orEmpty()) }
        .getOrDefault(ServiceKind.Emby)
    if (server.isBlank() || token.isBlank() || (kind != ServiceKind.UhdNow && userId.isBlank())) return null
    return Session(
        server = server,
        token = token,
        userId = userId,
        userName = this[SessionKeys.UserName].orEmpty(),
        serverName = this[SessionKeys.ServerName].orEmpty(),
        deviceId = this[SessionKeys.DeviceId].orEmpty(),
        serviceKind = kind,
        expiresAt = this[SessionKeys.ExpiresAt],
        accountServer = this[SessionKeys.AccountServer] ?: server,
    )
}

private fun androidx.datastore.preferences.core.MutablePreferences.clearSessionAndSecrets() {
    clearSession(preserveRememberedPassword = false)
}

private fun androidx.datastore.preferences.core.MutablePreferences.clearSession(
    preserveRememberedPassword: Boolean,
) {
    remove(SessionKeys.Token)
    remove(SessionKeys.UserId)
    remove(SessionKeys.UserName)
    remove(SessionKeys.ServerName)
    remove(SessionKeys.ExpiresAt)
    remove(SessionKeys.AccountServer)
    if (!preserveRememberedPassword || this[SessionKeys.RememberCredentials] != true) {
        remove(SessionKeys.RememberedPassword)
    }
}
