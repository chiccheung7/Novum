package com.novum.tv.data.repository.uhd

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.line.uhdAccessBaseUrl
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.remote.uhd.UhdSpeedMeasurement
import com.novum.tv.data.remote.uhd.UhdSpeedSample
import com.novum.tv.data.remote.uhd.UhdSpeedTestClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.pinnedCleartextLineFor
import com.novum.tv.data.settings.pinnedLineUrlFor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class UhdSpeedTestResult(
    val lineName: String, val location: String, val measurement: UhdSpeedMeasurement,
    val reportSubmitted: Boolean,
    val sizeMiB: Int = UhdSpeedTestClient.SIZE_MIB,
)
enum class UhdSpeedTestPhase { Route, Resolve, Session, Download, Report }

data class UhdSpeedTestProgress(
    val lineName: String = "", val sample: UhdSpeedSample? = null,
    val phase: UhdSpeedTestPhase = UhdSpeedTestPhase.Route,
    val sizeMiB: Int = UhdSpeedTestClient.SIZE_MIB,
) {
    val reporting: Boolean get() = phase == UhdSpeedTestPhase.Report
}

/** Explicit, billable transfer of the selected size; opening settings never downloads. */
@Singleton
class UhdSpeedTestRepository @Inject constructor(
    private val client: UhdNowClient,
    private val transfer: UhdSpeedTestClient,
    private val sessions: SessionHolder,
    private val lines: LineProbe,
    private val settings: SettingsRepository,
) {
    val available: Boolean get() = sessions.capture().serviceKind == ServiceKind.UhdNow
    private val mutex = Mutex()
    private class Cached(val owner: SessionSnapshot, val at: Long, val route: String?, val result: UhdSpeedTestResult)
    @Volatile private var cached: Cached? = null
    private class Cooldown(val owner: SessionSnapshot, val until: Long)
    @Volatile private var cooldown: Cooldown? = null

    private fun currentCache(): Cached? = cached?.takeIf {
        it.owner === sessions.capture() && System.nanoTime() - it.at in 0 until CACHE_NANOS
    }

    fun latest(): UhdSpeedTestResult? = currentCache()?.result

    /** A newly opened page follows playback. A measurement on another route belongs to that route only. */
    fun latestForRoute(baseUrl: String?): UhdSpeedTestResult? = currentCache()?.takeIf { it.route == baseUrl }?.result

    suspend fun measure(
        sizeMiB: Int = UhdSpeedTestClient.SIZE_MIB,
        testLineUrl: String? = null,
        onProgress: (UhdSpeedTestProgress) -> Unit = {},
    ): NovumResult<UhdSpeedTestResult> {
        if (sizeMiB !in UhdSpeedTestClient.SUPPORTED_SIZES_MIB)
            return NovumResult.Failure(NovumError.Server(400, "仅支持 32 / 64 / 100 MiB 测速"))
        val owner = sessions.capture()
        if (owner.serviceKind != ServiceKind.UhdNow || owner.token.isBlank()) return NovumResult.Failure(NovumError.Unauthorized())
        if (!mutex.tryLock()) return NovumResult.Failure(NovumError.Server(409, "测速正在进行中"))
        try {
            val remaining = cooldown?.takeIf { it.owner === owner }?.let { it.until - System.nanoTime() } ?: 0L
            if (remaining > 0) return NovumResult.Failure(NovumError.Server(429, "请在 ${(remaining / 1_000_000_000L) + 1} 秒后重试测速"))
            val accountKey = owner.playbackPrefsNamespace()
            val preferences = settings.settings.first()
            checkOwner(owner)
            val pinned = preferences.speedLine(accountKey)
            // A manual test line is scoped to this request. Never grant it the pinned line's HTTP permission.
            val route = testLineUrl ?: pinned
            suspend fun lineChanged(): Boolean {
                if (testLineUrl != null) {
                    currentCoroutineContext().ensureActive()
                    checkOwner(owner)
                    return !sessions.isCleartextAllowed(testLineUrl)
                }
                val current = settings.settings.first()
                currentCoroutineContext().ensureActive()
                checkOwner(owner)
                return current.speedLine(accountKey) != pinned
            }
            // Refresh latency measurements when the user explicitly requests a speed test.
            lines.invalidate()
            sessions.setPinnedLineCleartextPermission(pinned, accountKey, preferences.pinnedLineCleartextConfirmed)
            val target = resolveTarget(owner, route) { phase, line ->
                onProgress(UhdSpeedTestProgress(line, phase = phase, sizeMiB = sizeMiB))
            }
            val identity = client.identity(target.delivery, owner.token).copy(owner = owner)
            val domainId = target.domainId
            val label = target.label
            val network = try {
                client.get("speed-test/network-info", identity = identity) as? JsonObject
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: UhdHttpException) { if (error.status in setOf(401, 429)) throw error else null }
            catch (_: Exception) { null }
            onProgress(UhdSpeedTestProgress(label, phase = UhdSpeedTestPhase.Session, sizeMiB = sizeMiB))
            if (lineChanged()) return lineChangedFailure()
            val session = client.post("speed-test/session", buildJsonObject {
                put("parent_domain_id", domainId)
                put("size_mib", sizeMiB)
            }, identity) as? JsonObject ?: throw SerializationException("Speed test session missing")
            val sessionId = session.text("session_id")?.takeIf { it.isNotBlank() }
                ?: throw SerializationException("Speed test session missing")
            val reportToken = session.text("report_token")?.takeIf { it.isNotBlank() }
                ?: throw SerializationException("Speed test report credential missing")
            onProgress(UhdSpeedTestProgress(label, phase = UhdSpeedTestPhase.Download, sizeMiB = sizeMiB))
            if (lineChanged()) return lineChangedFailure()
            val measured = transfer.download(identity, sessionId, sizeMiB) { sample ->
                onProgress(UhdSpeedTestProgress(label, sample, UhdSpeedTestPhase.Download, sizeMiB))
            }
            checkOwner(owner)
            val location = listOfNotNull(network?.text("display_location"), network?.text("isp"))
                .filter { it.isNotBlank() }.joinToString(" · ")
            val local = UhdSpeedTestResult(label, location, measured, reportSubmitted = false, sizeMiB = sizeMiB)
            // A completed, billable download remains usable if the report is cancelled or rejected.
            cached = Cached(owner, System.nanoTime(), route, local)
            onProgress(UhdSpeedTestProgress(label, UhdSpeedSample(measured.downloadedBytes, measured.elapsedMs,
                measured.averageMbps, peakMbps = measured.peakMbps), UhdSpeedTestPhase.Report, sizeMiB))
            currentCoroutineContext().ensureActive()
            // A failed report must never cause an automatic second download or report POST.
            val submitted = try {
                client.post("speed-test/report", buildJsonObject {
                    put("session_id", sessionId)
                    put("report_token", reportToken)
                    put("average_mbps", measured.averageMbps)
                    put("peak_mbps", measured.peakMbps)
                    put("elapsed_ms", measured.elapsedMs)
                    put("sample_count", measured.sampleCount)
                    put("server_downloaded_bytes", measured.downloadedBytes)
                }, identity)
                true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: UhdHttpException) {
                rememberCooldown(owner, error)
                false
            }
            catch (_: Exception) { false }
            checkOwner(owner)
            val result = if (submitted) local.copy(reportSubmitted = true) else local
            cached = Cached(owner, System.nanoTime(), route, result)
            return NovumResult.Success(result)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: UhdHttpException) {
            rememberCooldown(owner, error)
            val mapped = if (error.status == 401) NovumError.Unauthorized() else NovumError.Server(error.status, when (error.status) {
                403 -> "当前订阅、剩余流量或线路权限不足，暂不能测速"
                404 -> "当前线路暂不支持测速，请切换线路"
                429 -> "测速请求较多，请稍后重试"
                else -> "测速服务暂不可用，请重试"
            })
            return NovumResult.Failure(mapped)
        } catch (error: Exception) { return NovumResult.Failure(error.toNovumError()) }
        finally { mutex.unlock() }
    }

    private fun checkOwner(owner: SessionSnapshot) {
        if (sessions.capture() !== owner) throw UhdHttpException(401)
    }

    private data class Target(val domainId: String, val delivery: String, val label: String)

    private suspend fun resolveTarget(
        owner: SessionSnapshot,
        pinned: String?,
        onPhase: (UhdSpeedTestPhase, String) -> Unit,
    ): Target {
        var excluded: String? = null
        repeat(2) { attempt ->
            onPhase(UhdSpeedTestPhase.Route, "")
            val directory = lines.discoverUhdDomains(owner)
            val chosen = if (pinned != null) {
                // Do not consume quota on a different route when a user-selected line disappears.
                val target = uhdAccessBaseUrl(pinned)
                directory.entries.firstOrNull { it.line.baseUrl == target && sessions.isCleartextAllowed(it.line.baseUrl) }
                    ?.line ?: throw UhdHttpException(404)
            } else {
                lines.rankUhdDomains(owner, directory, excludeBaseUrl = excluded)
                    .firstOrNull { sessions.isCleartextAllowed(it.baseUrl) } ?: throw UhdHttpException(503)
            }
            checkOwner(owner)
            val id = directory.entries.first { it.line.baseUrl == chosen.baseUrl }.id
            val access = client.identity(chosen.baseUrl, owner.token).copy(owner = owner)
            try {
                onPhase(UhdSpeedTestPhase.Resolve, chosen.name?.takeIf { it.isNotBlank() }.orEmpty())
                val delivery = client.resolveDomain(id, access)
                checkOwner(owner)
                return Target(id, delivery, chosen.name?.takeIf { it.isNotBlank() }.orEmpty())
            } catch (error: UhdHttpException) {
                if (error.status != 404 || attempt != 0 || pinned != null) throw error
                // A disappeared route is rediscovered once, before any billable transfer.
                excluded = chosen.baseUrl
                lines.invalidate()
            }
        }
        throw UhdHttpException(503)
    }

    private fun rememberCooldown(owner: SessionSnapshot, error: UhdHttpException) {
        if (error.status == 429 && sessions.capture() === owner) {
            val seconds = (error.retryAfterSeconds ?: 30L).coerceIn(1, Long.MAX_VALUE / 1_000_000_000L / 2)
            cooldown = Cooldown(owner, System.nanoTime() + seconds * 1_000_000_000L)
        }
    }

    private companion object {
        const val CACHE_NANOS = 10 * 60 * 1_000_000_000L
        fun AppSettings.speedLine(accountKey: String?) = pinnedLineUrlFor(accountKey)?.takeUnless {
            it.startsWith("http://") && pinnedCleartextLineFor(accountKey) == null
        }
        fun lineChangedFailure() = NovumResult.Failure(NovumError.Server(409, "播放线路已更改，请重新测速"))
        fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
