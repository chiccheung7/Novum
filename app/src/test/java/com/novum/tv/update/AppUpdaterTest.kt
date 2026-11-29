package com.novum.tv.update

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** All HTTP calls terminate in an interceptor; these tests never connect to GitHub or a media server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppUpdaterTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun aMissingPublicReleaseIsCurrentRatherThanANetworkFailure() = runBlocking<Unit> {
        fixture { request -> response(request, 404) }.use { fixture ->
            fixture.updater.check()
            assertEquals(UpdatePhase.Current, fixture.updater.awaitPhase(UpdatePhase.Current).phase)
        }
    }

    @Test
    fun rateLimitResponsesHaveTheirOwnRetryableFailure() = runBlocking<Unit> {
        for (status in listOf(403, 429)) {
            fixture { request -> response(request, status) }.use { fixture ->
                fixture.updater.check()
                val failure = fixture.updater.awaitPhase(UpdatePhase.Failed)
                assertEquals(UpdateError.RateLimited, failure.error)
                assertNull(failure.release)
            }
        }
    }

    @Test
    fun serverErrorsAreExposedAsNetworkFailures() = runBlocking<Unit> {
        fixture { request -> response(request, 500) }.use { fixture ->
            fixture.updater.check()
            assertEquals(UpdateError.Network, fixture.updater.awaitPhase(UpdatePhase.Failed).error)
        }
    }

    @Test
    fun anInstalledReleaseDoesNotRequireACompatibleDownloadAsset() = runBlocking<Unit> {
        fixture { request -> response(request, 200, """{"tag_name":"v0.2.8","assets":[]}""") }.use { fixture ->
            fixture.updater.check()
            assertEquals(UpdatePhase.Current, fixture.updater.awaitPhase(UpdatePhase.Current).phase)
        }
    }

    @Test
    fun aNewReleaseExposesItsDownloadAndNeverSendsEmbyCredentials() = runBlocking<Unit> {
        fixture { request -> response(request, 200, metadata()) }.use { fixture ->
            fixture.updater.check()
            val available = fixture.updater.awaitPhase(UpdatePhase.Available)

            assertEquals("0.2.9", available.release?.version)
            assertEquals(DOWNLOAD_URL, available.release?.downloadUrl)
            val request = fixture.requests.single()
            assertEquals("https://api.github.com/repos/chiccheung7/Novum/releases/latest", request.url.toString())
            assertEquals("application/vnd.github+json", request.header("Accept"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("X-Emby-Token"))
            assertNull(request.header("X-Emby-Authorization"))
        }
    }

    @Test
    fun aNewReleaseWithOnlyForeignApksShowsCompatibilityFailure() = runBlocking<Unit> {
        fixture { request -> response(request, 200, metadata(name = "Novum-x86_64.apk")) }.use { fixture ->
            fixture.updater.check()
            assertEquals(UpdateError.NoCompatibleApk, fixture.updater.awaitPhase(UpdatePhase.Failed).error)
        }
    }

    @Test
    fun repeatedCheckKeysCannotQueueOverlappingRequests() = runBlocking<Unit> {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fixture { request ->
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            response(request, 404)
        }.use { fixture ->
            try {
                fixture.updater.check()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                repeat(5) { fixture.updater.check() }
                assertEquals(UpdatePhase.Checking, fixture.updater.state.value.phase)
                assertEquals(1, fixture.requests.size)
            } finally {
                release.countDown()
            }
            fixture.updater.awaitPhase(UpdatePhase.Current)
        }
    }

    @Test
    fun aDownloadWithTheWrongLengthCannotBecomeInstallable() = runBlocking<Unit> {
        fixture { request ->
            if (request.url.host == "api.github.com") response(request, 200, metadata(size = 4))
            else response(request, 200, "abc")
        }.use { fixture ->
            fixture.updater.check()
            fixture.updater.awaitPhase(UpdatePhase.Available)
            fixture.updater.download()
            val failure = fixture.updater.awaitPhase(UpdatePhase.Failed)

            assertEquals(UpdateError.InvalidApk, failure.error)
            assertEquals("0.2.9", failure.release?.version)
            assertNoDownloadFiles(fixture)
        }
    }

    @Test
    fun checksumFailureDeletesTheDownloadedPartialFile() = runBlocking<Unit> {
        val bytes = "not-an-apk"
        fixture { request ->
            if (request.url.host == "api.github.com") {
                response(request, 200, metadata(size = bytes.length, digest = "sha256:${"00".repeat(32)}"))
            } else response(request, 200, bytes)
        }.use { fixture ->
            fixture.updater.check()
            fixture.updater.awaitPhase(UpdatePhase.Available)
            fixture.updater.download()

            assertEquals(UpdateError.InvalidApk, fixture.updater.awaitPhase(UpdatePhase.Failed).error)
            assertNoDownloadFiles(fixture)
        }
    }

    @Test
    fun aVerifiedCompatibleApkBecomesReadyAndReplacesThePreviousDownload() = runBlocking<Unit> {
        val bytes = "Simulated APK contents"
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it) }
        fixture { request ->
            if (request.url.host == "api.github.com") {
                response(request, 200, metadata(size = bytes.length, digest = "sha256:$sha256"))
            } else response(request, 200, bytes)
        }.use { fixture ->
            val oldApk = File(fixture.filesDir, "updates/update.apk")
            assertTrue(oldApk.parentFile!!.mkdirs())
            oldApk.writeText("Previous downloaded version")
            registerArchive(fixture, compatiblePackage())

            fixture.updater.check()
            fixture.updater.awaitPhase(UpdatePhase.Available)
            fixture.updater.download()
            val ready = fixture.updater.awaitPhase(UpdatePhase.Ready)

            assertEquals(oldApk.absolutePath, ready.apk?.absolutePath)
            assertEquals(bytes, ready.apk?.readText())
            assertEquals(bytes.length.toLong(), ready.downloadedBytes)
            assertEquals(sha256, ready.release?.sha256)
            assertNull(ready.error)
            assertFalse(File(fixture.filesDir, "updates/update.part").exists())
            assertEquals(2, fixture.requests.size)
            assertEquals("application/octet-stream", fixture.requests.last().header("Accept"))
        }
    }

    @Test
    fun packageValidationRejectsForeignPackagesDowngradesAndUnsupportedAndroidVersions() = runBlocking<Unit> {
        val incompatible = listOf(
            "foreign package" to compatiblePackage().apply { packageName = "org.example.anotherapp" },
            "same version" to compatiblePackage().apply { setLongVersionCode(BuildConfig.VERSION_CODE.toLong()) },
            "downgrade" to compatiblePackage().apply { setLongVersionCode(BuildConfig.VERSION_CODE.toLong() - 1) },
            "newer Android required" to compatiblePackage().apply {
                applicationInfo!!.minSdkVersion = Build.VERSION.SDK_INT + 1
            },
        )
        for ((reason, packageInfo) in incompatible) {
            fixture { request ->
                if (request.url.host == "api.github.com") response(request, 200, metadata(size = 4))
                else response(request, 200, "data")
            }.use { fixture ->
                registerArchive(fixture, packageInfo)
                fixture.updater.check()
                fixture.updater.awaitPhase(UpdatePhase.Available)
                fixture.updater.download()

                assertEquals(reason, UpdateError.InvalidApk, fixture.updater.awaitPhase(UpdatePhase.Failed).error)
                assertNoDownloadFiles(fixture)
            }
        }
    }

    @Test
    fun failedStreamsDeletePartialFilesAndKeepTheReleaseAvailableForRetry() = runBlocking<Unit> {
        fixture { request ->
            if (request.url.host == "api.github.com") response(request, 200, metadata(size = 20))
            else response(request, 200).newBuilder().body(failingBody()).build()
        }.use { fixture ->
            fixture.updater.check()
            fixture.updater.awaitPhase(UpdatePhase.Available)
            fixture.updater.download()

            val failure = fixture.updater.awaitPhase(UpdatePhase.Failed)
            assertEquals(UpdateError.Network, failure.error)
            assertEquals(DOWNLOAD_URL, failure.release?.downloadUrl)
            assertNoDownloadFiles(fixture)
        }
    }

    @Test
    fun anUncreatableUpdateDirectoryIsAStorageFailure() = runBlocking<Unit> {
        fixture { request -> response(request, 200, metadata()) }.use { fixture ->
            File(fixture.filesDir, "updates").writeText("A file occupies the directory path")
            fixture.updater.check()
            fixture.updater.awaitPhase(UpdatePhase.Available)
            fixture.updater.download()

            assertEquals(UpdateError.Storage, fixture.updater.awaitPhase(UpdatePhase.Failed).error)
            assertEquals("No download should start without a writable directory", 1, fixture.requests.size)
        }
    }

    @Test
    fun cancellationReturnsToTheAvailableReleaseAfterCleanup() = runBlocking<Unit> {
        val downloadEntered = CountDownLatch(1)
        val releaseDownload = CountDownLatch(1)
        fixture { request ->
            if (request.url.host == "api.github.com") response(request, 200, metadata())
            else {
                downloadEntered.countDown()
                check(releaseDownload.await(5, TimeUnit.SECONDS))
                response(request, 200, "data")
            }
        }.use { fixture ->
            try {
                fixture.updater.check()
                fixture.updater.awaitPhase(UpdatePhase.Available)
                fixture.updater.download()
                assertTrue(downloadEntered.await(5, TimeUnit.SECONDS))
                fixture.updater.cancelDownload()
                fixture.updater.cancelDownload()
                val available = fixture.updater.awaitPhase(UpdatePhase.Available)

                assertEquals("0.2.9", available.release?.version)
                assertNull(available.error)
                assertNoDownloadFiles(fixture)
            } finally {
                releaseDownload.countDown()
            }
        }
    }

    private suspend fun AppUpdater.awaitPhase(phase: UpdatePhase): UpdateState = withTimeout(5_000) {
        state.first { it.phase == phase }
    }

    private fun assertNoDownloadFiles(fixture: Fixture) {
        assertFalse(File(fixture.filesDir, "updates/update.part").exists())
        assertFalse(File(fixture.filesDir, "updates/update.apk").exists())
    }

    private fun compatiblePackage() = PackageInfo().apply {
        packageName = ApplicationProvider.getApplicationContext<Context>().packageName
        setLongVersionCode(BuildConfig.VERSION_CODE.toLong() + 1)
        applicationInfo = ApplicationInfo().apply { minSdkVersion = 24 }
    }

    private fun registerArchive(fixture: Fixture, packageInfo: PackageInfo) {
        val packageManager = ApplicationProvider.getApplicationContext<Context>().packageManager
        shadowOf(packageManager).setPackageArchiveInfo(
            File(fixture.filesDir, "updates/update.part").absolutePath,
            packageInfo,
        )
    }

    private fun fixture(handler: (Request) -> Response): Fixture {
        val files = temporaryFolder.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getFilesDir(): File = files
        }
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            handler(chain.request())
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val updater = AppUpdater(context, client, scope, "0.2.8", listOf("arm64-v8a", "armeabi-v7a"))
        return Fixture(updater, files, requests, client, scope)
    }

    private fun response(request: Request, code: Int, body: String = ""): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Test response")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun failingBody(): ResponseBody = object : ResponseBody() {
        private val source = object : ForwardingSource(Buffer().writeUtf8("partial")) {
            private var readOnce = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (readOnce) throw IOException("Simulated interrupted download")
                readOnce = true
                return super.read(sink, byteCount)
            }
        }.buffer()
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = -1L
        override fun source(): BufferedSource = source
    }

    private fun metadata(size: Int = 4, name: String = "Novum-release.apk", digest: String? = null): String {
        val digestValue = digest?.let { "\"$it\"" } ?: "null"
        return """{"tag_name":"v0.2.9","assets":[{"name":"$name","browser_download_url":"$DOWNLOAD_URL","size":$size,"digest":$digestValue}]}"""
    }

    private data class Fixture(
        val updater: AppUpdater,
        val filesDir: File,
        val requests: List<Request>,
        val client: OkHttpClient,
        val scope: CoroutineScope,
    ) : AutoCloseable {
        override fun close() {
            scope.cancel()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private companion object {
        const val DOWNLOAD_URL = "https://github.com/chiccheung7/Novum/releases/download/v0.2.9/Novum-release.apk"
    }
}
