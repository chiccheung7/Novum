package com.novum.tv.data.remote.uhd

import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class UhdSpeedSample(
    val downloadedBytes: Long, val elapsedMs: Long, val averageMbps: Double,
    val instantMbps: Double = averageMbps, val peakMbps: Double = instantMbps,
)
data class UhdSpeedMeasurement(
    val downloadedBytes: Long, val elapsedMs: Long, val averageMbps: Double,
    val peakMbps: Double, val sampleCount: Int,
)

/** Binary transfer for the Stream speed-test contract. Bodies are counted, never retained. */
@Singleton
class UhdSpeedTestClient(
    private val sessions: SessionHolder,
    private val http: OkHttpClient,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    @Inject constructor(sessions: SessionHolder) : this(sessions, OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).cache(null)
        .addCleartextOriginGuard(sessions).build())

    suspend fun download(
        identity: UhdIdentity,
        sessionId: String,
        sizeMiB: Int = SIZE_MIB,
        onSample: (UhdSpeedSample) -> Unit = {},
    ): UhdSpeedMeasurement {
        val expectedBytes = totalBytes(sizeMiB)
        return suspendCancellableCoroutine { continuation ->
            val owner = identity.owner
            if (owner == null || sessions.capture() !== owner) {
                continuation.resumeWithException(UhdHttpException(401))
                return@suspendCancellableCoroutine
            }
            val url = identity.server.toHttpUrl().newBuilder().addPathSegments("api/v1/stream/speed-test/download")
                .addQueryParameter("session_id", sessionId).addQueryParameter("size_mb", sizeMiB.toString()).build()
            val request = Request.Builder().url(url)
                .header("Authorization", identity.token).header("Accept", "application/octet-stream")
                .header("Accept-Encoding", "identity").header("Cache-Control", "no-store")
                .header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT).build()
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("Speed test transfer failed"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            if (sessions.capture() !== owner) throw UhdHttpException(401)
                            if (response.code != 200) throw UhdHttpException(response.code,
                                retryAfterSeconds = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0))
                            if (response.header("Content-Encoding")?.let { !it.equals("identity", true) } == true)
                                throw IOException("Compressed speed test response")
                            // The API defines the body size; Content-Length is not a byte counter.
                            val source = response.body.source()
                            val started = nanoTime()
                            var windowStarted = started
                            var windowBytes = 0L
                            var received = 0L
                            var peak = 0.0
                            var samples = 0
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                if (!continuation.isActive || call.isCanceled()) throw IOException("Speed test cancelled")
                                if (sessions.capture() !== owner) throw UhdHttpException(401)
                                val count = source.read(buffer)
                                if (count < 0) break
                                received += count
                                windowBytes += count
                                if (received > expectedBytes) throw IOException("Speed test body exceeds requested size")
                                val now = nanoTime()
                                val windowNanos = now - windowStarted
                                if (windowNanos >= SAMPLE_NANOS) {
                                    val instant = mbps(windowBytes, windowNanos)
                                    peak = maxOf(peak, instant)
                                    samples++
                                    onSample(UhdSpeedSample(received, elapsedMs(now - started),
                                        mbps(received, now - started), instant, peak))
                                    windowStarted = now
                                    windowBytes = 0
                                }
                            }
                            val ended = nanoTime()
                            if (received != expectedBytes) throw IOException("Incomplete speed test response")
                            if (windowBytes > 0) {
                                val instant = mbps(windowBytes, ended - windowStarted)
                                peak = maxOf(peak, instant)
                                samples++
                                onSample(UhdSpeedSample(received, elapsedMs(ended - started),
                                    mbps(received, ended - started), instant, peak))
                            }
                            if (sessions.capture() !== owner) throw UhdHttpException(401)
                            val measurement = UhdSpeedMeasurement(received, elapsedMs(ended - started),
                                mbps(received, ended - started), peak, samples)
                            if (continuation.isActive) continuation.resume(measurement)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }
    }

    companion object {
        const val SIZE_MIB = 32
        const val TOTAL_BYTES = SIZE_MIB * 1024L * 1024
        val SUPPORTED_SIZES_MIB = listOf(32, 64, 100)
        fun totalBytes(sizeMiB: Int): Long {
            require(sizeMiB in SUPPORTED_SIZES_MIB) { "Unsupported speed test size" }
            return sizeMiB * 1024L * 1024
        }
        private const val SAMPLE_NANOS = 250_000_000L
        private fun elapsedMs(nanos: Long): Long = (nanos / 1_000_000).coerceAtLeast(1)
        private fun mbps(bytes: Long, nanos: Long): Double =
            (bytes * 8_000.0 / nanos.coerceAtLeast(1_000_000)).coerceIn(0.0, 1_000_000.0)
    }
}
