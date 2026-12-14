package com.novum.tv.data.repository.uhd

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.remote.uhd.UhdSpeedTestClient
import com.novum.tv.data.remote.uhd.UhdSpeedTransferException
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopNovumLogger
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class UhdSpeedTestRepositoryTest {
    @Test fun resolvePrecedesAllFourDeliveryRequestsAndReportsOnlyReadBodyBytes() = runBlocking {
        val f = Fixture()
        val samples = CopyOnWriteArrayList<Long>()
        val phases = CopyOnWriteArrayList<UhdSpeedTestPhase>()
        val result = f.repository.measure {
            phases += it.phase
            assertEquals(32, it.sizeMiB)
            assertEquals(it.phase == UhdSpeedTestPhase.Report, it.reporting)
            it.sample?.let { sample -> samples += sample.downloadedBytes }
        }
        val measured = (result as NovumResult.Success).value
        assertEquals(32, measured.sizeMiB)
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, measured.measurement.downloadedBytes)
        assertTrue(measured.measurement.averageMbps > 0)
        assertTrue(measured.measurement.peakMbps >= measured.measurement.averageMbps)
        assertTrue(measured.measurement.sampleCount > 1)
        assertTrue(measured.reportSubmitted)
        assertEquals("示例地区 · 示例运营商", measured.location)
        assertEquals(listOf("network-info", "session", "download", "report"),
            f.requests.filter { "/speed-test/" in it.url.encodedPath }.map { it.url.pathSegments.last() })
        assertEquals(UhdSpeedTestPhase.entries, phases.distinct())
        assertTrue(f.requests.filter { "/speed-test/" in it.url.encodedPath }.all { it.url.host == "delivery.example" })
        assertTrue(f.requests.all { it.header("Authorization") == "fixture-speed-token" })
        val download = f.requests.single { it.url.encodedPath.endsWith("/download") }
        assertEquals("test-session", download.url.queryParameter("session_id"))
        assertEquals("32", download.url.queryParameter("size_mb"))
        assertEquals("identity", download.header("Accept-Encoding"))
        assertNull(download.url.queryParameter("token"))
        val report = f.bodies.getValue("report")
        assertEquals("report-secret", report["report_token"]!!.jsonPrimitive.content)
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, report["server_downloaded_bytes"]!!.jsonPrimitive.long)
        assertFalse("The exported UI result never contains the private report token", measured.toString().contains("report-secret"))
        assertTrue(samples.size > 1)
        assertSame(measured, f.repository.latest())
        f.sessions.update(null)
        assertNull(f.repository.latest())
    }

    @Test fun everyAllowedSizeIsUsedForSessionDownloadValidationAndResult() = runBlocking {
        for (sizeMiB in listOf(32, 64, 100)) {
            val expectedBytes = sizeMiB * 1024L * 1024
            val f = Fixture(bodyBytes = expectedBytes)
            val result = f.repository.measure(sizeMiB) as NovumResult.Success
            assertEquals(sizeMiB, result.value.sizeMiB)
            assertEquals(expectedBytes, result.value.measurement.downloadedBytes)
            assertEquals(sizeMiB.toLong(), f.bodies.getValue("session")["size_mib"]!!.jsonPrimitive.long)
            val download = f.requests.single { it.url.encodedPath.endsWith("/download") }
            assertEquals(sizeMiB.toString(), download.url.queryParameter("size_mb"))
            assertEquals(expectedBytes, f.bodies.getValue("report")["server_downloaded_bytes"]!!.jsonPrimitive.long)
            assertEquals(sizeMiB, f.repository.latest()?.sizeMiB)
        }
    }

    @Test fun anUnsupportedSizeIsRejectedBeforeAnyNetworkOrProgress() = runBlocking {
        val f = Fixture()
        for (sizeMiB in listOf(-1, 0, 31, 33, 65, 101, Int.MAX_VALUE)) {
            val result = f.repository.measure(sizeMiB) { error("Invalid size must not start a test") }
            assertTrue(result is NovumResult.Failure)
            assertEquals(400, ((result as NovumResult.Failure).error as NovumError.Server).code)
        }
        assertTrue(f.requests.isEmpty())
        assertNull(f.repository.latest())
    }

    @Test fun aDefaultSizedBodyCannotCompleteASelectedLargerTest() = runBlocking {
        val f = Fixture()
        assertTrue(f.repository.measure(64) is NovumResult.Failure)
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/report") })
        assertNull(f.repository.latest())
    }

    @Test fun reportFailureKeepsLocalResultAndDoesNotRepeatAnyBillableOrWritingRequest() = runBlocking {
        for (status in listOf(401, 503)) {
            val f = Fixture(reportStatus = status)
            val result = f.repository.measure {
                if (it.reporting) assertEquals(it.sample?.downloadedBytes, f.repository.latest()?.measurement?.downloadedBytes)
            } as NovumResult.Success
            assertFalse(result.value.reportSubmitted)
            assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/download") })
            assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/report") })
            assertSame(result.value, f.repository.latest())
        }
    }

    @Test fun explicitTestLineUsesItsOwnDomainWithoutChangingPlaybackOrRestoringItsReadingOnAnotherLine() = runBlocking {
        val f = Fixture(pinned = "https://access.example", multipleLines = true)
        val playback = f.settings.settings.first()
        val result = f.repository.measure(testLineUrl = "https://second.example") as NovumResult.Success
        assertEquals("Second", result.value.lineName)
        assertEquals("second.example", f.requests.single { it.url.encodedPath.endsWith("/resolve") }.url.host)
        assertEquals("second", f.bodies.getValue("session")["parent_domain_id"]!!.jsonPrimitive.content)
        assertEquals(playback, f.settings.settings.first())
        assertNull(f.repository.latestForRoute(null))
        assertNull(f.repository.latestForRoute(playback.pinnedLineUrl))
        assertSame(result.value, f.repository.latestForRoute("https://second.example"))

        val followed = f.repository.measure() as NovumResult.Success
        assertEquals("First", followed.value.lineName)
        assertEquals("first", f.bodies.getValue("session")["parent_domain_id"]!!.jsonPrimitive.content)
        assertSame(followed.value, f.repository.latestForRoute(playback.pinnedLineUrl))
    }

    @Test fun missingOrUnapprovedTestLineNeverFallsBackToABillablePlaybackRoute() = runBlocking {
        val f = Fixture(pinned = "https://access.example", multipleLines = true)
        for (line in listOf("https://gone.example", "http://unconfirmed.example")) {
            val failed = f.repository.measure(testLineUrl = line) as NovumResult.Failure
            assertEquals(404, (failed.error as NovumError.Server).code)
        }
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/resolve") || "/speed-test/" in it.url.encodedPath })
        assertFalse(f.sessions.isCleartextAllowed("http://unconfirmed.example"))
        assertNull(f.repository.latest())
    }

    @Test fun missingPinnedLineNeverChargesForATestOnAnotherLine() = runBlocking {
        val f = Fixture(pinned = "https://gone.example")
        val failed = f.repository.measure() as NovumResult.Failure
        assertEquals(404, (failed.error as NovumError.Server).code)
        assertFalse(f.requests.any { "/speed-test/" in it.url.encodedPath })
        assertNull(f.repository.latest())
    }

    @Test fun changingLinesDuringPreparationDoesNotDownloadOnThePreviousLine() = runBlocking {
        for (phase in listOf(UhdSpeedTestPhase.Session, UhdSpeedTestPhase.Download)) {
            val f = Fixture(pinned = "https://access.example")
            val failed = f.repository.measure { progress ->
                if (progress.phase == phase) runBlocking {
                    f.settings.update { it.copy(pinnedLineUrl = "https://second.example") }
                }
            } as NovumResult.Failure
            assertEquals(409, (failed.error as NovumError.Server).code)
            assertEquals(if (phase == UhdSpeedTestPhase.Session) 0 else 1,
                f.requests.count { it.url.encodedPath.endsWith("/session") })
            assertFalse(f.requests.any { it.url.encodedPath.endsWith("/download") || it.url.encodedPath.endsWith("/report") })
            assertNull(f.repository.latest())
        }
    }

    @Test fun cancellingBeforeReportKeepsTheLocalReadingAndReleasesTheTestLock() = runBlocking {
        val f = Fixture()
        val job = launch { f.repository.measure { if (it.reporting) cancel() } }
        job.join()
        assertTrue(job.isCancelled)
        val local = requireNotNull(f.repository.latest())
        assertFalse(local.reportSubmitted)
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, local.measurement.downloadedBytes)
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/report") })
        assertTrue(f.repository.measure() is NovumResult.Success)
        assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/report") })
    }

    @Test fun truncatedAndOversizedBodiesAreNeverReportedAsCompleteMeasurements() = runBlocking {
        for (size in listOf(UhdSpeedTestClient.TOTAL_BYTES - 1, UhdSpeedTestClient.TOTAL_BYTES + 1)) {
            val f = Fixture(bodyBytes = size)
            val failed = f.repository.measure() as NovumResult.Failure
            val error = (failed.error as NovumError.Network).cause as UhdSpeedTransferException
            assertEquals(UhdSpeedTransferException.Reason.UnexpectedSize, error.reason)
            assertFalse(f.requests.any { it.url.encodedPath.endsWith("/report") })
            assertNull(f.repository.latest())
        }
    }

    @Test fun resolve404RefreshesDirectoryAndReselectsBeforeCreatingASession() = runBlocking {
        val f = Fixture(resolveFirstMissing = true)
        assertTrue(f.repository.measure() is NovumResult.Success)
        assertEquals(2, f.requests.count { it.url.encodedPath.endsWith("/resolve") })
        assertEquals(2, f.requests.count { it.url.host == "access.example" && it.url.encodedPath.endsWith("/domains") })
        assertEquals("second", f.bodies.getValue("session")["parent_domain_id"]!!.jsonPrimitive.content)
        assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/session") })
    }

    @Test fun rateLimitedDownloadRespectsCooldownAndDoesNotCreateAnotherSession() = runBlocking {
        val f = Fixture(downloadStatus = 429)
        val first = f.repository.measure() as NovumResult.Failure
        assertEquals(429, (first.error as NovumError.Server).code)
        val count = f.requests.size
        val second = f.repository.measure() as NovumResult.Failure
        assertEquals(429, (second.error as NovumError.Server).code)
        assertEquals(count, f.requests.size)
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/report") })
    }

    @Test fun switchingLoginDuringTheDownloadPreventsReportAndCachePublication() = runBlocking {
        val f = Fixture(switchDuringBody = true)
        assertTrue(f.repository.measure() is NovumResult.Failure)
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/report") })
        assertNull(f.repository.latest())
    }

    private class Fixture(
        val bodyBytes: Long = UhdSpeedTestClient.TOTAL_BYTES,
        val reportStatus: Int = 200,
        val downloadStatus: Int = 200,
        val resolveFirstMissing: Boolean = false,
        val switchDuringBody: Boolean = false,
        val pinned: String = "",
        val multipleLines: Boolean = false,
    ) {
        val sessions = SessionHolder().apply {
            update(Session("https://access.example", "fixture-speed-token", "user", "", "", "device", ServiceKind.UhdNow))
        }
        val requests = CopyOnWriteArrayList<Request>()
        val bodies = java.util.concurrent.ConcurrentHashMap<String, kotlinx.serialization.json.JsonObject>()
        private val clock = AtomicLong()
        @Volatile private var firstResolved = false
        private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val endpoint = request.url.pathSegments.last()
            request.body?.let { body -> bodies[endpoint] = Json.parseToJsonElement(Buffer().also { body.writeTo(it) }.readUtf8()).jsonObject }
            var status = 200
            val data = when (endpoint) {
                "domains" -> if (multipleLines) """[
                    {"id":"first","domain":"https://access.example","name":"First"},
                    {"id":"second","domain":"https://second.example","name":"Second"},
                    {"id":"http","domain":"http://unconfirmed.example","name":"HTTP"}
                ]"""
                    else if (resolveFirstMissing && firstResolved) """[{"id":"second","domain":"https://second.example","name":"Second"}]"""
                    else """[{"id":"first","domain":"https://access.example","name":"First"}]"""
                "resolve" -> {
                    if (resolveFirstMissing && request.url.pathSegments.contains("first")) { status = 404; firstResolved = true }
                    """{"domain":"https://delivery.example"}"""
                }
                "network-info" -> """{"ip":"private-ip","display_location":"示例地区","isp":"示例运营商"}"""
                "session" -> """{"session_id":"test-session","report_token":"report-secret"}"""
                "report" -> { status = reportStatus; "{}" }
                "download" -> { status = downloadStatus; "{}" }
                else -> error("Unexpected fixture endpoint")
            }
            val body = if (endpoint == "download" && status == 200) object : ResponseBody() {
                // Deliberately false: the contract requires measured bytes, not this header.
                override fun contentLength() = 7L
                override fun contentType() = "application/octet-stream".toMediaType()
                private val buffered = object : Source {
                    private var remaining = bodyBytes
                    private val chunk = ByteArray(8192)
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (remaining == 0L) return -1
                        if (switchDuringBody && remaining < bodyBytes / 2) sessions.update(null)
                        val count = minOf(remaining, byteCount, chunk.size.toLong()).toInt()
                        sink.write(chunk, 0, count)
                        remaining -= count
                        return count.toLong()
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
                override fun source() = buffered
            } else """{"ok":${status == 200},"data":$data}""".toResponseBody("application/json".toMediaType())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .header("Retry-After", "30").body(body).build()
        }.build()
        private val client = UhdNowClient(Json, sessions, http)
        private val transfer = UhdSpeedTestClient(sessions, http) { clock.addAndGet(10_000_000L) }
        private val lineProbe = LineProbe(object : EmbyApiProvider {
            override fun api(baseUrl: String): EmbyApi = error("Speed tests must not query Emby")
        }, sessions, NoopNovumLogger, client)
        val settings = FakeSettingsRepository(AppSettings(pinnedLineUrl = pinned,
            pinnedLineAccountKey = requireNotNull(sessions.playbackPrefsNamespace())))
        val repository = UhdSpeedTestRepository(client, transfer, sessions, lineProbe, settings)
    }
}
