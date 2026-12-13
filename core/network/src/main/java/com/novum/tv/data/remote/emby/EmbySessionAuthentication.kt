package com.novum.tv.data.remote.emby

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.novum.tv.data.session.ServiceKind

/** Capture once per Call, while checking the captured origin on every redirect hop. */
fun OkHttpClient.Builder.addEmbySessionAuthentication(
    sessionHolder: SessionHolder,
    includeClientDescription: Boolean = false,
    uhdDeliveryOrigin: () -> String? = { null },
    uhdAccountNamespace: () -> String? = { null },
    skipAuthentication: () -> Boolean = { false },
): OkHttpClient.Builder =
    addInterceptor { chain ->
        val request = chain.request()
        if (skipAuthentication()) {
            val unauthenticated = request.newBuilder()
                .removeHeader("Authorization")
                .removeHeader("X-Emby-Token")
                .removeHeader("X-Emby-Authorization")
                .tag(CallAuthentication::class.java, CallAuthentication(request.url, null, false, false, "", bypass = true))
                .build()
            return@addInterceptor chain.proceed(unauthenticated)
        }
        val mediaScope = request.tag(MediaRequestOrigin::class.java)
        val session = mediaScope?.owner ?: request.tag(SessionSnapshot::class.java) ?: sessionHolder.capture()
        val origin = mediaScope?.origin ?: request.url
        val delivery = if (session.serviceKind == ServiceKind.UhdNow &&
            uhdAccountNamespace() == session.playbackPrefsNamespace() && session.playbackPrefsNamespace() != null
        ) uhdDeliveryOrigin()?.toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null &&
                it.scheme == request.url.scheme && it.host == request.url.host && it.port == request.url.port
        } else null
        val access = if (session.serviceKind == ServiceKind.UhdNow) {
            sessionHolder.uhdAccessServer(session).toHttpUrlOrNull()?.takeIf {
                it.scheme == request.url.scheme && it.host == request.url.host && it.port == request.url.port
            }
        } else null
        val jellyfin = session.serviceKind == ServiceKind.Jellyfin
        val authentication = CallAuthentication(delivery ?: access ?: origin,
            if (delivery != null || access != null) session.token.takeIf { it.isNotBlank() } else session.tokenForUrl(origin.toString()),
            rawAuthorization = session.serviceKind == ServiceKind.UhdNow,
            jellyfin = jellyfin,
            clientDescription = session.authorizationHeader())
        val builder = request.newBuilder()
            .removeHeader(TOKEN_HEADER)
            .removeHeader(CLIENT_DESCRIPTION_HEADER)
            .tag(CallAuthentication::class.java, authentication)
        if (authentication.rawAuthorization || jellyfin) builder.removeHeader("Authorization")
        if (includeClientDescription && session.serviceKind != ServiceKind.UhdNow) {
            builder.header(if (jellyfin) JELLYFIN_AUTHORIZATION_HEADER else CLIENT_DESCRIPTION_HEADER, session.authorizationHeader())
        }
        chain.proceed(builder.build())
    }.addNetworkInterceptor { chain ->
        val request = chain.request()
        val builder = request.newBuilder().removeHeader(TOKEN_HEADER)
        val authentication = request.tag(CallAuthentication::class.java)
        if (authentication?.bypass == true) {
            builder.removeHeader("Authorization").removeHeader(CLIENT_DESCRIPTION_HEADER)
            return@addNetworkInterceptor chain.proceed(builder.build())
        }
        if (authentication?.rawAuthorization == true || authentication?.jellyfin == true) builder.removeHeader("Authorization")
        if (authentication?.matchesOrigin(request.url) != true) {
            builder.removeHeader(CLIENT_DESCRIPTION_HEADER)
        }
        if (authentication?.jellyfin == true) {
            authentication.jellyfinAuthorization(request.url)?.let { builder.header(JELLYFIN_AUTHORIZATION_HEADER, it) }
        } else {
            authentication?.tokenForUrl(request.url)?.let { token ->
                builder.header(if (authentication.rawAuthorization) "Authorization" else TOKEN_HEADER, token)
            }
        }
        chain.proceed(builder.build())
    }

private const val TOKEN_HEADER = "X-Emby-Token"
private const val CLIENT_DESCRIPTION_HEADER = "X-Emby-Authorization"
private const val JELLYFIN_AUTHORIZATION_HEADER = "Authorization"

private class CallAuthentication(
    private val origin: HttpUrl,
    private val token: String?,
    val rawAuthorization: Boolean,
    val jellyfin: Boolean,
    private val clientDescription: String,
    val bypass: Boolean = false,
) {
    fun matchesOrigin(url: HttpUrl): Boolean =
        origin.scheme == url.scheme && origin.host == url.host && origin.port == url.port

    fun tokenForUrl(url: HttpUrl): String? = token.takeIf { matchesOrigin(url) }

    fun jellyfinAuthorization(url: HttpUrl): String? = if (!matchesOrigin(url)) null else buildString {
        append(clientDescription)
        tokenForUrl(url)?.takeIf { it.isNotBlank() }?.let { append(", Token=\"$it\"") }
    }
}
