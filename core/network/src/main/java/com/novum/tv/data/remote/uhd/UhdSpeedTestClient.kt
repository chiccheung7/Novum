package com.novum.tv.data.remote.uhd

import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.SessionHolder
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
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
import okio.BufferedSource

data class UhdSpeedSample(
    val downloadedBytes: Long, val elapsedMs: Long, val averageMbps: Double,
    val instantMbps: Double = averageMbps, val peakMbps: Double = instantMbps,
)
data class UhdSpeedMeasurement(
    val downloadedBytes: Long, val elapsedMs: Long, val averageMbps: Double,
    val peakMbps: Double, val sampleCount: Int,
)

/** Never pass an HTTP exception containing the session URL or response text into settings. */
class UhdSpeedTransferException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { Timeout, Compressed, UnexpectedSize, Connection }
}

/** Binary transfer for the Stream speed-test contract. Bodies are counted, never retained. */
@Singleton
class UhdSpeedTestClient(
    private val sessions: SessionHolder,
    private val http: OkHttpClient,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    @Inject constructor(sessions: SessionHolder, client: UhdNowClient) : this(sessions, client.speedTestTransport()
        // At 5 Mbps, 100 MiB takes 168 s. Keep the idle timeout separate from the whole-call budget.
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(5, TimeUnit.MINUTES)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // A 503 + Retry-After: 0 would replay this billable GET even with connection retries off.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }.build())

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
                    if (continuation.isActive) continuation.resumeWithException(e.transferFailure(call))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            if (sessions.capture() !== owner) throw UhdHttpException(401)
                            if (response.code != 200) throw UhdHttpException(response.code,
                                retryAfterSeconds = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0))
                            if (response.headers("Content-Encoding").any { !it.equals("identity", true) })
                                throw UhdSpeedTransferException(UhdSpeedTransferException.Reason.Compressed)
                            val measurement = measure(response.body.source(), expectedBytes, onSample) {
                                if (!continuation.isActive || call.isCanceled()) throw InterruptedIOException()
                                if (sessions.capture() !== owner) throw UhdHttpException(401)
                            }
                            if (sessions.capture() !== owner) throw UhdHttpException(401)
                            if (continuation.isActive) continuation.resume(measurement)
                        } catch (error: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(error.transferFailure(call))
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }
    }

    private fun IOException.transferFailure(call: Call): IOException = when {
        this is UhdHttpException || this is UhdSpeedTransferException -> this
        this is InterruptedIOException || call.isCanceled() -> UhdSpeedTransferException(UhdSpeedTransferException.Reason.Timeout)
        this is ProtocolException -> UhdSpeedTransferException(UhdSpeedTransferException.Reason.UnexpectedSize)
        else -> UhdSpeedTransferException(UhdSpeedTransferException.Reason.Connection)
    }

    private fun measure(
        source: BufferedSource,
        expectedBytes: Long,
        onSample: (UhdSpeedSample) -> Unit,
        checkActive: () -> Unit,
    ): UhdSpeedMeasurement {
        // Count the time to read every payload byte, including the first block. Exclude setup and EOF framing.
        val started = nanoTime()
        var received = 0L
        var windowStart = started
        var windowStartBytes = 0L
        var previousStart = started
        var previousStartBytes = 0L
        var peak = 0.0
        var samples = 0
        while (true) {
            checkActive()
            // A slow or bursty link may take several sample windows to fill 64 KiB. Count bytes
            // as they arrive, and discard them in place without copying into a ByteArray.
            if (!source.request(1)) throw UhdSpeedTransferException(UhdSpeedTransferException.Reason.UnexpectedSize)
            val count = minOf(source.buffer.size, 64 * 1024L, expectedBytes - received)
            source.skip(count)
            received += count
            val now = nanoTime()
            val complete = received == expectedBytes
            val shortWindow = now - windowStart < SAMPLE_NANOS
            if (shortWindow && !complete) continue
            if (complete && !source.exhausted()) throw UhdSpeedTransferException(UhdSpeedTransferException.Reason.UnexpectedSize)
            checkActive()
            // Merge a sub-250 ms tail with the preceding window so a buffered burst cannot set a false peak.
            val instant = if (shortWindow) mbps(received - previousStartBytes, now - previousStart)
                else mbps(received - windowStartBytes, now - windowStart)
            val average = mbps(received, now - started)
            peak = maxOf(peak, instant, average)
            samples++
            val elapsed = elapsedMs(now - started)
            onSample(UhdSpeedSample(received, elapsed, average, instant, peak))
            if (complete) return UhdSpeedMeasurement(received, elapsed, average, peak, samples)
            previousStart = windowStart
            previousStartBytes = windowStartBytes
            windowStart = now
            windowStartBytes = received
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
