package com.novum.tv.update

import kotlinx.serialization.json.Json
import com.novum.tv.ui.screen.settings.formatUpdateReleaseNotes
import com.novum.tv.ui.screen.settings.MAX_UPDATE_RELEASE_NOTES_LENGTH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasePolicyTest {
    @Test
    fun stableUpdateKeepsTheInstalledSplitAndItsOwnDigestOnDualAbiTvs() {
        val arm32 = asset("app-armeabi-v7a-release.apk").copy(digest = "sha256:" + "a".repeat(64))
        val arm64 = asset("app-arm64-v8a-release.apk").copy(digest = "sha256:" + "b".repeat(64))
        val latest = release(arm64, asset("SHA256SUMS.txt"), asset("licenses.zip"), arm32)
        val supported = listOf("arm64-v8a", "armeabi-v7a")
        for ((directory, expected) in listOf("arm" to arm32, "arm64" to arm64)) {
            val abis = installedAppAbis("/data/app/com.novum.tv/lib/$directory", supported)
            val update = requireNotNull(latest.toAppRelease(abis))
            assertEquals(expected.url, update.downloadUrl)
            assertEquals(expected.digest, "sha256:" + update.sha256)
        }
    }

    @Test
    fun comparesNumericVersionComponentsRatherThanLexicographicOrder() {
        assertTrue(isNewerVersion("v0.10.0", "0.9.9"))
        assertTrue(isNewerVersion("V2.0", "1.99.99"))
        assertTrue(isNewerVersion("1.0.0.1", "1.0.0"))
        assertFalse(isNewerVersion("1.0", "1.0.0"))
        assertFalse(isNewerVersion("1.0.0.0", "v1.0"))
        assertFalse(isNewerVersion("0.9.9", "0.10.0"))
    }

    @Test
    fun rejectsUnstableOrMalformedTagsWithoutOfferingAnUpdate() {
        listOf("", "latest", "1", "1.0-beta", "v1.0.0-rc.1", "1.0+build", "1..0", "-1.0", "1.0.0.0.1", "999999999999.0").forEach { tag ->
            assertNull("Invalid stable tag: $tag", stableVersion(tag))
            assertFalse(isNewerVersion(tag, "0.2.8"))
            assertNull(release().copy(tag = tag).toAppRelease(listOf("arm64-v8a")))
        }
        assertFalse("An unknown installed version must not be guessed", isNewerVersion("1.0", "unknown"))
    }

    @Test
    fun draftAndPrereleaseMetadataNeverOfferStableUpdates() {
        assertNull(release().copy(draft = true).toAppRelease(listOf("arm64-v8a")))
        assertNull(release().copy(prerelease = true).toAppRelease(listOf("arm64-v8a")))
    }

    @Test
    fun prefersUniversalApkRegardlessOfReleaseAssetOrder() {
        val universal = asset("Novum-0.2.9-universal-release.apk")
        val selected = release(asset("Novum-0.2.9-arm64-v8a.apk"), universal)
            .toAppRelease(listOf("arm64-v8a", "armeabi-v7a"))

        assertEquals(universal.url, selected?.downloadUrl)
    }

    @Test
    fun choosesTheDevicesPreferredAbiInsteadOfTheFirstAsset() {
        val arm32 = asset("Novum-0.2.9-armeabi-v7a.apk")
        val arm64 = asset("Novum-0.2.9-arm64-v8a.apk")
        val candidates = release(arm32, asset("Novum-0.2.9-x86_64.apk"), arm64)

        assertEquals(arm64.url, candidates.toAppRelease(listOf("arm64-v8a", "armeabi-v7a"))?.downloadUrl)
        assertEquals(arm32.url, candidates.toAppRelease(listOf("armeabi-v7a"))?.downloadUrl)
    }

    @Test
    fun selectsTheReleaseAssetForTheAbiOfTheInstalledPackage() {
        val arm32 = asset("Novum-0.2.9-armeabi-v7a.apk")
        val arm64 = asset("Novum-0.2.9-arm64-v8a.apk")
        val installedAbis = installedAppAbis("/data/app/com.novum.tv/lib/arm", listOf("arm64-v8a", "armeabi-v7a"))

        assertEquals(arm32.url, release(arm64, arm32).toAppRelease(installedAbis)?.downloadUrl)
    }

    @Test
    fun cannotSelectAnApkForAForeignAbi() {
        assertNull(release(asset("Novum-0.2.9-arm64-v8a.apk"))
            .toAppRelease(listOf("armeabi-v7a")))
        assertNull(release(asset("Novum-0.2.9-x86_64.apk"), asset("Novum-0.2.9-x86.apk"))
            .toAppRelease(listOf("arm64-v8a", "armeabi-v7a")))
    }

    @Test
    fun anUnlabelledReleaseApkIsAvailableWhenNoAbiIsSpecifiedInItsName() {
        val apk = asset("Novum-0.2.9-release.apk")
        assertEquals(apk.url, release(apk).toAppRelease(listOf("arm64-v8a"))?.downloadUrl)
    }

    @Test
    fun ignoresDebugUnsignedNonApkAndInvalidSizeAssets() {
        val invalid = listOf(
            asset("Novum-debug.apk"),
            asset("Novum-UNSIGNED.apk"),
            asset("Novum-release.apk.sha256"),
            asset("Novum-release.zip"),
            asset("Novum-empty.apk").copy(size = 0),
            asset("Novum-negative.apk").copy(size = -1),
            asset("Novum-oversized.apk").copy(size = MAX_UPDATE_BYTES + 1),
        )
        invalid.forEach { assertNull("Unsafe asset: ${it.name}", release(it).toAppRelease(listOf("arm64-v8a"))) }

        val compatible = asset("Novum-release.apk")
        assertEquals(compatible.url, release(*(invalid + compatible).toTypedArray())
            .toAppRelease(listOf("arm64-v8a"))?.downloadUrl)
    }

    @Test
    fun acceptsOnlyHttpsAssetsFromTheProjectsOwnGithubReleasePath() {
        assertTrue(trustedAssetUrl("https://github.com/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk"))
        assertTrue(trustedAssetUrl("https://github.com:443/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk"))
        listOf(
            "http://github.com/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk",
            "https://github.com.evil.example/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk",
            "https://github.com:9443/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk",
            "https://viewer:password@github.com/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk",
            "https://github.com/other/Novum/releases/download/v0.2.9/Novum.apk",
            "https://github.com/chiccheung7/other/releases/download/v0.2.9/Novum.apk",
            "https://github.com/chiccheung7/Novum/releases/download/../../../../other/Novum.apk",
            "https://github.com/chiccheung7/Novum/releases/download-other/v0.2.9/Novum.apk",
            "https://api.github.com/repos/chiccheung7/Novum/releases/assets/1234",
            "/chiccheung7/Novum/releases/download/v0.2.9/Novum.apk",
        ).forEach { url ->
            assertFalse("Untrusted download URL: $url", trustedAssetUrl(url))
            assertNull(release(asset().copy(url = url)).toAppRelease(listOf("arm64-v8a")))
        }
    }

    @Test
    fun normalizesValidSha256DigestsAndRejectsInvalidDigests() {
        val uppercase = "AB".repeat(32)
        val selected = release(asset().copy(digest = "sha256:$uppercase"))
            .toAppRelease(listOf("arm64-v8a"))
        assertEquals(uppercase.lowercase(), selected?.sha256)
        listOf("", "sha256:abcd", "sha256:${"g".repeat(64)}", "sha512:${"a".repeat(64)}").forEach { digest ->
            assertNull("Malformed checksum: $digest", release(asset().copy(digest = digest))
                .toAppRelease(listOf("arm64-v8a")))
        }
        assertNull(release().toAppRelease(listOf("arm64-v8a"))?.sha256)
    }

    @Test
    fun decodesGithubMetadataWithoutSilentlyTruncatingReleaseNotes() {
        val decoded = JSON.decodeFromString<GithubRelease>(
            """{"tag_name":"v0.2.9","body":null,"published_at":"2026-11-29","assets":[{"name":"Novum-release.apk","browser_download_url":"$DOWNLOAD_PREFIX/Novum-release.apk","size":1024,"digest":null}]}""",
        )
        val selected = decoded.toAppRelease(listOf("arm64-v8a"))
        assertNotNull(selected)
        assertEquals("0.2.9", selected?.version)
        assertEquals("", selected?.notes)
        val notes = "- 常规更新。\n".repeat(700) + "\n## 升级注意\n请先备份设置。"
        val available = requireNotNull(decoded.copy(body = notes).toAppRelease(listOf("arm64-v8a")))
        assertEquals(notes, available.notes)
        assertTrue(formatUpdateReleaseNotes(available.notes).endsWith("升级注意\n\n请先备份设置。"))
        val excessive = decoded.copy(body = "更新说明".repeat(6000)).toAppRelease(listOf("arm64-v8a"))!!
        val formatted = formatUpdateReleaseNotes(excessive.notes)
        assertTrue(formatted.length <= MAX_UPDATE_RELEASE_NOTES_LENGTH)
        assertTrue(formatted.endsWith("\n\n…"))
    }

    private fun release(vararg assets: ReleaseAsset) = GithubRelease(
        tag = "v0.2.9",
        assets = assets.toList().ifEmpty { listOf(asset()) },
    )

    private fun asset(name: String = "Novum-release.apk") = ReleaseAsset(
        name = name,
        url = "$DOWNLOAD_PREFIX/$name",
        size = 1024,
    )

    private companion object {
        const val DOWNLOAD_PREFIX = "https://github.com/chiccheung7/Novum/releases/download/v0.2.9"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
