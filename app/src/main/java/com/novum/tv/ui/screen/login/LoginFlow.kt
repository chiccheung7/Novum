package com.novum.tv.ui.screen.login

import com.novum.tv.core.network.ServerAddress
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.data.session.ServiceKind
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class LoginStep { ChooseProvider, ChooseMethod, ConfigureServer, Authenticate }

/** Only implemented capabilities are presented. Device authorization needs a server contract. */
internal data class LoginProviderDescriptor(
    val kind: ServiceKind,
    val name: String,
    val methods: List<LoginMethod>,
)

internal val loginProviders = listOf(
    LoginProviderDescriptor(ServiceKind.Emby, "Emby", listOf(LoginMethod.Password)),
    LoginProviderDescriptor(ServiceKind.UhdNow, "UHDNow", listOf(LoginMethod.Code, LoginMethod.Password)),
)

/** UHDNow uses standard URL ports; Emby retains its existing address/candidate rules. */
internal fun normalizeLoginServer(raw: String, kind: ServiceKind): String? {
    val input = raw.trim()
    if (input.isEmpty() || input.any { it.isWhitespace() }) return null
    val normalized = when (kind) {
        ServiceKind.Emby -> {
            val explicit = input.startsWith("http://", true) || input.startsWith("https://", true)
            ServerAddress.candidates(if (explicit) input else "https://$input").firstOrNull()
        }
        ServiceKind.UhdNow -> {
            val explicit = input.contains("://")
            (if (explicit) input else "https://$input").toHttpUrlOrNull()?.toString()?.trimEnd('/')
        }
    } ?: return null
    val url = normalized.toHttpUrlOrNull() ?: return null
    return normalized.takeIf {
        url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null
    }
}

/** The phone helper uses exactly the configured HTTPS web URL, without API/domain guessing. */
internal fun normalizeLoginWebBase(value: String): String? {
    val input = value.trim()
    if (input.any { it.isWhitespace() }) return null
    return input.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }?.toString()?.trimEnd('/')
}
