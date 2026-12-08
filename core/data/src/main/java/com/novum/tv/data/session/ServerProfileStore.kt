package com.novum.tv.data.session

/** Authentication capabilities are explicit; unsupported methods never become a password login. */
enum class LoginMethod { Code, DeviceAuthorization, Password }

/** Non-secret server configuration. Passwords, login codes and tokens belong to [SessionStore]. */
data class ServerProfile(
    val id: String,
    val serviceKind: ServiceKind,
    val apiBaseUrl: String,
    val webBaseUrl: String? = null,
    val lastLoginMethod: LoginMethod? = null,
)

/**
 * One recent server per provider, independent of the remembered session and its credentials.
 * Reads migrate the legacy server/provider pair once without changing any session keys.
 */
interface ServerProfileStore {
    suspend fun read(serviceKind: ServiceKind): ServerProfile?

    /** Saves an absolute HTTP(S) address before authentication, retaining this profile's stable ID. */
    suspend fun save(
        serviceKind: ServiceKind,
        apiBaseUrl: String,
        webBaseUrl: String? = null,
    ): ServerProfile

    /** The expected address prevents a late result from changing a newly configured server. */
    suspend fun markLoginSuccess(
        serviceKind: ServiceKind,
        method: LoginMethod,
        apiBaseUrl: String? = null,
    )

    suspend fun lastProvider(): ServiceKind

    /** Explicit removal is the only operation that forgets a server. */
    suspend fun forget(serviceKind: ServiceKind)
}
