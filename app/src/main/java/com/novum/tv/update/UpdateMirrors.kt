package com.novum.tv.update

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val LATEST_RELEASE_URL = "https://api.github.com/repos/chiccheung7/Novum/releases/latest"
private const val PRIMARY_MIRROR = "https://gh-proxy.org/"
private const val SECONDARY_MIRROR = "https://ghproxy.net/"

/** Mirrors are generated only from this repository's original release/API URLs. */
internal fun updateRequestCandidates(original: String, metadata: Boolean): List<String> {
    require(if (metadata) original == LATEST_RELEASE_URL else trustedAssetUrl(original))
    return buildList {
        add(original)
        add(PRIMARY_MIRROR + original)
        if (!metadata) add(SECONDARY_MIRROR + original)
    }
}

/** Release redirects may use GitHub's asset CDN; mirrors never authorize arbitrary download hosts. */
internal fun trustedUpdateTransportUrl(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    return url.host in setOf(
        "github.com", "api.github.com", "objects.githubusercontent.com",
        "release-assets.githubusercontent.com", "releases.githubusercontent.com",
        "gh-proxy.org", "ghproxy.net",
    )
}

internal fun retryableUpdateStatus(code: Int): Boolean =
    code in setOf(403, 408, 425, 429, 500, 502, 503, 504)
