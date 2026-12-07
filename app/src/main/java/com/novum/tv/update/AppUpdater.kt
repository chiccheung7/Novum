package com.novum.tv.update

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.novum.tv.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.coroutineContext

enum class UpdatePhase { Idle, Checking, Current, Available, Downloading, Ready, Failed }

data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.Idle,
    val release: AppRelease? = null,
    val downloadedBytes: Long = 0,
    val apk: File? = null,
    val error: UpdateError? = null,
)

enum class UpdateError { Network, RateLimited, NoCompatibleApk, InvalidApk, Storage }

/** Own HTTPS client: GitHub must never receive Emby credentials or private-server interceptors. */
@Singleton
class AppUpdater internal constructor(
    private val context: Context,
    client: OkHttpClient,
    private val scope: CoroutineScope,
    private val installedVersion: String,
    private val supportedAbis: List<String>,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        context,
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false).build(),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        BuildConfig.VERSION_NAME,
        installedAppAbis(context.applicationInfo.nativeLibraryDir, Build.SUPPORTED_ABIS.toList()),
    )
    private val client = client.newBuilder().followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            if (!trustedUpdateTransportUrl(chain.request().url.toString())) {
                throw UpdateFailure(UpdateError.Network)
            }
            chain.proceed(chain.request())
        }.build()
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableState = MutableStateFlow(UpdateState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    @Volatile private var activeDownloadCall: Call? = null
    private var cancelling = false

    /** Calls originate on the main thread; set the busy state before dispatch to reject repeated keys. */
    fun check() {
        if (state.value.phase in listOf(UpdatePhase.Checking, UpdatePhase.Downloading)) return
        mutableState.value = UpdateState(phase = UpdatePhase.Checking)
        job = scope.launch {
            try {
                val release = withMirrorFallback(LATEST_RELEASE_URL, metadata = true) { response ->
                    if (response.code == 404) null else {
                        if (!response.isSuccessful) throw UpdateFailure(UpdateError.Network)
                        val source = response.body.source()
                        // Parse and integrity errors are terminal; mirrors only recover transport failures.
                        source.request(1024L * 1024 + 1)
                        if (source.buffer.size > 1024L * 1024) throw UpdateFailure(UpdateError.Network)
                        json.decodeFromString<GithubRelease>(source.readUtf8())
                    }
                }
                if (release == null) {
                    mutableState.value = UpdateState(UpdatePhase.Current)
                    return@launch
                }
                if (release.draft || release.prerelease || stableVersion(release.tag) == null) {
                    throw UpdateFailure(UpdateError.NoCompatibleApk)
                }
                if (!isNewerVersion(release.tag, installedVersion)) {
                    mutableState.value = UpdateState(UpdatePhase.Current)
                } else {
                    val available = release.toAppRelease(supportedAbis)
                        ?: throw UpdateFailure(UpdateError.NoCompatibleApk)
                    mutableState.value = UpdateState(UpdatePhase.Available, release = available)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = UpdateState(UpdatePhase.Failed, error = (failure as? UpdateFailure)?.reason ?: (failure as? RetryableUpdateFailure)?.reason ?: UpdateError.Network)
            }
        }
    }

    fun download() {
        val snapshot = state.value
        val release = snapshot.release ?: return
        if (snapshot.phase !in listOf(UpdatePhase.Available, UpdatePhase.Failed)) return
        mutableState.value = UpdateState(UpdatePhase.Downloading, release)
        job = scope.launch {
            val directory = File(context.filesDir, "updates")
            val partial = File(directory, "update.part")
            val apk = File(directory, "update.apk")
            var completedState: UpdateState
            try {
                if (!directory.isDirectory && !directory.mkdirs()) throw UpdateFailure(UpdateError.Storage)
                if (apk.exists() && !apk.delete()) throw UpdateFailure(UpdateError.Storage)
                withMirrorFallback(release.downloadUrl, metadata = false, beforeAttempt = {
                    if (partial.exists() && !partial.delete()) throw UpdateFailure(UpdateError.Storage)
                    mutableState.value = UpdateState(UpdatePhase.Downloading, release)
                }) { response ->
                    if (!response.isSuccessful) throw UpdateFailure(UpdateError.Network)
                    val body = response.body
                    val contentLength = body.contentLength()
                    if (contentLength > 0 && contentLength != release.size) throw UpdateFailure(UpdateError.InvalidApk)
                    if (!hasDownloadSpace(directory, release.size)) throw UpdateFailure(UpdateError.Storage)
                    val digest = MessageDigest.getInstance("SHA-256")
                    body.byteStream().use { input ->
                        val output = try { partial.outputStream().buffered() } catch (_: IOException) {
                            throw UpdateFailure(UpdateError.Storage)
                        }
                        try {
                            val buffer = ByteArray(64 * 1024)
                            var received = 0L
                            var lastPublished = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                received += count
                                if (received > release.size || received > MAX_UPDATE_BYTES) throw UpdateFailure(UpdateError.InvalidApk)
                                try { output.write(buffer, 0, count) } catch (_: IOException) {
                                    throw UpdateFailure(UpdateError.Storage)
                                }
                                digest.update(buffer, 0, count)
                                if (received - lastPublished >= 256 * 1024 || received == release.size) {
                                    mutableState.value = UpdateState(UpdatePhase.Downloading, release, received)
                                    lastPublished = received
                                }
                            }
                            if (received != release.size) throw UpdateFailure(UpdateError.InvalidApk)
                            try { output.flush() } catch (_: IOException) {
                                throw UpdateFailure(UpdateError.Storage)
                            }
                        } finally {
                            // A failed disk close is terminal too; it must not be mistaken for a bad mirror.
                            try { output.close() } catch (_: IOException) {
                                throw UpdateFailure(UpdateError.Storage)
                            }
                        }
                    }
                    if (release.sha256 != null && digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
                        throw UpdateFailure(UpdateError.InvalidApk)
                    }
                }
                validateApk(partial)
                coroutineContext.ensureActive()
                if (!partial.renameTo(apk)) throw UpdateFailure(UpdateError.Storage)
                completedState = UpdateState(UpdatePhase.Ready, release, release.size, apk)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Closing a cancelled response can surface as IOException rather than CancellationException.
                coroutineContext.ensureActive()
                completedState = UpdateState(UpdatePhase.Failed, release, error = (failure as? UpdateFailure)?.reason ?: (failure as? RetryableUpdateFailure)?.reason ?: UpdateError.Network)
            } finally {
                activeDownloadCall = null
                partial.delete()
            }
            // Publish retry/install actions only after the previous worker relinquishes its files and call.
            mutableState.value = completedState
        }
    }

    fun cancelDownload() {
        if (state.value.phase != UpdatePhase.Downloading || cancelling) return
        cancelling = true
        // Wait for old stream cleanup before allowing a retry to write the same partial file.
        val downloadJob = job
        val release = state.value.release
        downloadJob?.cancel()
        activeDownloadCall?.cancel()
        scope.launch {
            downloadJob?.join()
            cancelling = false
            mutableState.value = UpdateState(UpdatePhase.Available, release)
        }
    }

    @Suppress("DEPRECATION")
    private fun validateApk(file: File) {
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: throw UpdateFailure(UpdateError.InvalidApk)
        if (info.packageName != context.packageName ||
            PackageInfoCompat.getLongVersionCode(info) <= BuildConfig.VERSION_CODE ||
            (info.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT
        ) throw UpdateFailure(UpdateError.InvalidApk)
        // Android's installer validates signing-certificate compatibility before replacing an installed app.
    }

    /** Conservative estimate on API 24+, without requesting eviction of the user's cached media images. */
    @SuppressLint("UsableSpace")
    private fun hasDownloadSpace(directory: File, bytes: Long): Boolean =
        directory.usableSpace >= bytes + 16L * 1024 * 1024

    private suspend fun <T> withMirrorFallback(
        originalUrl: String,
        metadata: Boolean,
        beforeAttempt: () -> Unit = {},
        consume: suspend (Response) -> T,
    ): T {
        val candidates = updateRequestCandidates(originalUrl, metadata)
        var rateLimitFailure: RetryableUpdateFailure? = null
        for ((index, candidate) in candidates.withIndex()) {
            coroutineContext.ensureActive()
            try {
                beforeAttempt()
                return request(candidate, download = !metadata, metadata = metadata).use { response ->
                    if (retryableUpdateStatus(response.code)) {
                        throw RetryableUpdateFailure(
                            if (metadata && response.code in setOf(403, 429)) UpdateError.RateLimited else UpdateError.Network,
                        )
                    }
                    consume(response)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                coroutineContext.ensureActive()
                if (failure is UpdateFailure) throw failure
                if (failure is RetryableUpdateFailure && failure.reason == UpdateError.RateLimited) {
                    rateLimitFailure = failure
                }
                if (index == candidates.lastIndex) throw rateLimitFailure ?: failure
            } finally {
                if (!metadata) activeDownloadCall = null
            }
        }
        error("No update transport candidates")
    }

    private suspend fun request(url: String, download: Boolean = false, metadata: Boolean = false): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url)
            .header("User-Agent", "Novum/${BuildConfig.VERSION_NAME}")
            .header("Accept", if (metadata) "application/vnd.github+json" else "application/octet-stream")
            .build())
        call.timeout().timeout(if (download) 180L else 15L, TimeUnit.SECONDS)
        if (download) activeDownloadCall = call
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, resource, _ -> resource.close() }
            }
        })
    }
}

private class UpdateFailure(val reason: UpdateError) : IOException()

private class RetryableUpdateFailure(val reason: UpdateError) : IOException()
