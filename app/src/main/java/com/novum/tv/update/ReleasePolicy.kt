package com.novum.tv.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
internal data class GithubRelease(
    @SerialName("tag_name") val tag: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val body: String? = null,
    val assets: List<ReleaseAsset> = emptyList(),
)

@Serializable
internal data class ReleaseAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long = 0,
    val digest: String? = null,
)

data class AppRelease(
    val version: String,
    val notes: String,
    val downloadUrl: String,
    val size: Long,
    val sha256: String?,
)

/** Release tags are numeric stable versions; pre-release/build suffixes never become stable updates. */
internal fun stableVersion(tag: String): List<Int>? {
    val value = tag.trim().removePrefix("v").removePrefix("V")
    if (!value.matches(Regex("[0-9]+(?:\\.[0-9]+){1,3}"))) return null
    return value.split('.').map { it.toIntOrNull() ?: return null }
}

internal fun isNewerVersion(candidate: String, installed: String): Boolean {
    val next = stableVersion(candidate) ?: return false
    val current = stableVersion(installed) ?: return false
    for (index in 0 until maxOf(next.size, current.size)) {
        val comparison = (next.getOrElse(index) { 0 }).compareTo(current.getOrElse(index) { 0 })
        if (comparison != 0) return comparison > 0
    }
    return false
}

internal const val MAX_UPDATE_BYTES = 512L * 1024 * 1024

internal fun trustedAssetUrl(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    return url.scheme == "https" && url.host == "github.com" && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() &&
        url.encodedPath.startsWith("/chiccheung7/Novum/releases/download/")
}

/** Prefer universal APKs, then the first ABI supported by the device. Never select a known foreign ABI. */
internal fun GithubRelease.toAppRelease(abis: List<String>): AppRelease? {
    if (draft || prerelease || stableVersion(tag) == null) return null
    val knownAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    fun assetAbi(name: String): String? = knownAbis.firstOrNull {
        Regex("(?:^|[-_.])${Regex.escape(it)}(?:[-_.]|$)").containsMatchIn(name)
    }
    val candidates = assets.filter {
        val name = it.name.lowercase()
        name.endsWith(".apk") && !name.contains("debug") && !name.contains("unsigned") &&
            it.size in 1..MAX_UPDATE_BYTES && trustedAssetUrl(it.url)
            && (assetAbi(name) == null || assetAbi(name) in abis)
    }
    val asset = candidates.minByOrNull {
        val name = it.name.lowercase()
        when {
            name.contains("universal") -> -2
            assetAbi(name) == null -> -1
            else -> abis.indexOf(assetAbi(name))
        }
    } ?: return null
    val digest = asset.digest?.let {
        if (!it.matches(Regex("sha256:[a-fA-F0-9]{64}"))) return null
        it.substringAfter(':').lowercase()
    }
    // Metadata is bounded by AppUpdater; the notes formatter applies the single visible
    // length limit and marks omissions. Truncating raw Markdown here silently loses its tail.
    return AppRelease(tag.removePrefix("v").removePrefix("V"), body.orEmpty(), asset.url, asset.size, digest)
}
