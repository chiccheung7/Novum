package com.novum.tv.data.repository.uhd

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.remote.uhd.UhdSpeedTestClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopNovumLogger
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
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
        val result = f.repository.measure { it.sample?.let { sample -> samples += sample.downloadedBytes } }
        val measured = (result as NovumResult.Success).value
        assertEquals(UhdSpeedTestClient.TOTAL_BYTES, measured.measurement.downloadedBytes)
        assertTrue(measured.measurement.averageMbps > 0)
        assertTrue(measured.measurement.peakMbps >= measured.measurement.averageMbps)
        assertTrue(measured.measurement.sampleCount > 1)
        assertTrue(measured.reportSubmitted)
        assertEquals("示例地区 · 示例运营商", measured.location)
        assertEquals(listOf("network-info", "session", "download", "report"),
            f.requests.filter { "/speed-test/" in it.url.encodedPath }.map { it.url.pathSegments.last() })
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

    @Test fun reportFailureKeepsLocalResultAndDoesNotRepeatAnyBillableOrWritingRequest() = runBlocking {
        val f = Fixture(reportStatus = 503)
        val result = f.repository.measure() as NovumResult.Success
        assertFalse(result.value.reportSubmitted)
        assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/download") })
        assertEquals(1, f.requests.count { it.url.encodedPath.endsWith("/report") })
        assertNotNull(f.repository.latest())
    }

    @Test fun truncatedAndOversizedBodiesAreNeverReportedAsCompleteMeasurements() = runBlocking {
        for (size in listOf(UhdSpeedTestClient.TOTAL_BYTES - 1, UhdSpeedTestClient.TOTAL_BYTES + 1)) {
            val f = Fixture(bodyBytes = size)
            assertTrue(f.repository.measure() is NovumResult.Failure)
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
                "domains" -> if (resolveFirstMissing && firstResolved) """[{"id":"second","domain":"https://second.example","name":"Second"}]"""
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
        val repository = UhdSpeedTestRepository(client, transfer, sessions, lineProbe, FakeSettingsRepository(AppSettings()))
    }
}
