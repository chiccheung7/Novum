package com.novum.tv.data.repository.uhd

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.line.UhdAccessDomain
import com.novum.tv.data.line.UhdDomainDirectory
import com.novum.tv.data.line.uhdAccessBaseUrl
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdIdentity
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.repository.PlaybackReporter
import com.novum.tv.data.repository.PlaybackProgressSync
import com.novum.tv.data.repository.PlaybackRepository
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.pinnedLineUrlFor
import com.novum.tv.data.settings.pinnedCleartextLineFor
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.SubtitleSource
import com.novum.tv.model.TrackOption
import com.novum.tv.model.VideoSpec
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Direct playback uses native assets and resolves a fresh delivery domain for every plan. */
class UhdPlaybackRepository @Inject constructor(
    private val client: UhdNowClient,
    private val sessions: SessionHolder,
    private val settings: SettingsRepository,
    private val dispatchers: DispatcherProvider,
    private val lineProbe: LineProbe,
    private val playbackSync: PlaybackProgressSync = PlaybackProgressSync(sessions),
) : PlaybackRepository {
    private data class Event(val endpoint: String, val positionMs: Long, val terminal: Boolean)
    private class Binding(val owner: SessionSnapshot, val identity: UhdIdentity, val itemId: String,
        val ref: UhdMediaId.Ref, val assetId: String) {
        var pending: Event? = null
        var terminal = false
        override fun toString(): String = "NativePlaybackBinding(redacted)"
    }
    private val bindings = object : LinkedHashMap<String, Binding>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Binding>?): Boolean = size > 64
    }

    override suspend fun plan(itemId: String, startPositionMs: Long,
        excludeLine: String?, mediaSourceId: String?): NovumResult<PlaybackPlan> {
        // Bind the request before it enters the IO dispatcher. This prevents a queued
        // playback action from using a newly signed-in account after a switch.
        val owner = sessions.capture()
        if (owner.serviceKind != ServiceKind.UhdNow || owner.token.isBlank() || owner.server.isBlank()) {
            return NovumResult.Failure(NovumError.Unauthorized())
        }
        return withContext(dispatchers.io) {
            try {
                ensureOwner(owner)
                val ref = uhdRef(itemId, "movie", "episode")
                val preferences = settings.settings.first()
                ensureOwner(owner)
                val pin = preferences.pinnedLineUrlFor(owner.playbackPrefsNamespace())
                sessions.setPinnedLineCleartextPermission(pin, owner.playbackPrefsNamespace(),
                    preferences.pinnedCleartextLineFor(owner.playbackPrefsNamespace()) != null)
                val pinned = uhdAccessBaseUrl(pin)
                val excluded = uhdAccessBaseUrl(excludeLine)
                var line = chooseLine(owner, lineProbe.discoverUhdDomains(owner), pinned, excluded)
                    ?: return@withContext unavailable()
                var identity = client.identity(line.line.baseUrl, owner.token).copy(owner = owner)
                val delivery = try {
                    client.resolveDomain(line.id, identity)
                } catch (error: UhdHttpException) {
                    if (error.status != 404) throw error
                    line = chooseLine(owner, lineProbe.discoverUhdDomains(owner), pinned, excluded)
                        ?: return@withContext unavailable()
                    identity = client.identity(line.line.baseUrl, owner.token).copy(owner = owner)
                    client.resolveDomain(line.id, identity)
                }
                ensureOwner(owner)
                val endpoint = if (ref.kind == "movie") "movies" else "episodes"
                val assets = client.get(nativePath(endpoint, ref.rawId, "assets"), identity = identity).asObject()
                val videos = assets.rows("videos").filter { asset ->
                    if (ref.kind == "movie") asset.text("media_id") == ref.rawId && asset.text("episode_id") == null
                    else asset.text("episode_id") == ref.rawId
                }
                val chosen = if (mediaSourceId != null) videos.firstOrNull { it.text("asset_id") == mediaSourceId }
                    else chooseVersion(videos, preferences.versionStrategy)
                chosen ?: return@withContext unavailable()
                val assetId = chosen.requiredText("asset_id")
                val url = UhdNowClient.resolveResource(delivery, chosen.requiredText("play_url")) ?: return@withContext unavailable()
                val external = assets.rows("subtitles").mapNotNull { subtitle ->
                    val format = subtitle.text("format")?.lowercase() ?: return@mapNotNull null
                    val mime = subtitleMime(format) ?: return@mapNotNull null
                    val resolved = subtitle.text("play_url")?.let { UhdNowClient.resolveResource(delivery, it) } ?: return@mapNotNull null
                    SubtitleSource(subtitle.requiredText("asset_id"), resolved,
                        (subtitle["languages"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.takeIf { it.isNotBlank() },
                        subtitle.text("display_name") ?: subtitle.text("name"), mime)
                }
                val audio = chosen.rows("audio_tracks")
                val subtitles = chosen.rows("subtitle_tracks")
                val firstAudio = audio.firstOrNull { it.flag("is_default") } ?: audio.firstOrNull()
                val planId = UUID.randomUUID().toString()
                val plan = PlaybackPlan(
                    url = url, method = PlayMethod.DirectPlay,
                    audioTracks = audio.map { TrackOption(it.int("index") ?: throw SerializationException("UHD audio index missing"), it.trackLabel(), it.text("language")) },
                    subtitleTracks = subtitles.map { TrackOption(it.int("index") ?: throw SerializationException("UHD subtitle index missing"), it.trackLabel(), it.text("language")) },
                    subtitles = external,
                    durationMs = chosen.long("duration")?.takeIf { it > 0 }?.times(1000),
                    startPositionMs = startPositionMs.coerceIn(0, MAX_POSITION_MS),
                    videoSpec = VideoSpec(chosen.int("width")?.takeIf { it > 0 }, chosen.int("height")?.takeIf { it > 0 },
                        chosen.text("encoding"), chosen.long("bit_rate"), frameRate(chosen.text("frame_rate")),
                        chosen.text("video_range"), chosen.text("container"), firstAudio?.text("codec_name"), firstAudio?.int("channels")),
                    lineLabel = line.line.name, lineBaseUrl = identity.server,
                    // This is a local immutable asset binding, never a server-issued play-session token.
                    playSessionId = planId, fileName = chosen.text("name"), mediaSourceId = assetId,
                    accountNamespace = owner.playbackPrefsNamespace(),
                    authorizationOrigin = origin(delivery),
                )
                ensureOwner(owner)
                sessions.setUhdAccessLine(owner, identity.server)
                synchronized(bindings) {
                    bindings.entries.removeAll { it.value.owner !== owner }
                    bindings[planId] = Binding(owner, identity, itemId, ref, assetId)
                }
                NovumResult.Success(plan)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NovumResult.Failure(error.toUhdError())
            }
        }
    }

    private suspend fun chooseLine(
        owner: SessionSnapshot,
        directory: UhdDomainDirectory,
        pinned: String?,
        excluded: String?,
    ): UhdAccessDomain? {
        val eligible = directory.entries.filter {
            it.line.baseUrl != excluded && sessions.isCleartextAllowed(it.line.baseUrl)
        }
        eligible.firstOrNull { it.line.baseUrl == pinned }?.let { return it }
        if (eligible.size < 2) return eligible.firstOrNull()
        val byUrl = eligible.associateBy { it.line.baseUrl }
        val ranked = lineProbe.rankUhdDomains(owner, directory, excluded)
        return ranked.firstNotNullOfOrNull { byUrl[it.baseUrl] } ?: eligible.first()
    }

    override fun sessionReporter(): PlaybackReporter = Reporter(sessions.capture())
    override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        submit(sessions.capture(), itemId, positionMs, playSessionId, "progress", false)
    override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        submit(sessions.capture(), itemId, positionMs, playSessionId, "progress", false)
    override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        submit(sessions.capture(), itemId, positionMs, playSessionId, "stopped", true)

    override suspend fun reportFinished(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
        submit(sessions.capture(), itemId, positionMs, playSessionId, "finished", true)

    private inner class Reporter(private val owner: SessionSnapshot) : PlaybackReporter {
        override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
            submit(owner, itemId, positionMs, playSessionId, "progress", false)
        override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
            submit(owner, itemId, positionMs, playSessionId, "progress", false)
        override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
            submit(owner, itemId, positionMs, playSessionId, "stopped", true)
        override suspend fun reportFinished(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) =
            submit(owner, itemId, positionMs, playSessionId, "finished", true)
    }

    private suspend fun submit(owner: SessionSnapshot, itemId: String, positionMs: Long, planId: String?, endpoint: String, terminal: Boolean) {
        if (planId == null || sessions.capture() !== owner) return
        val binding = synchronized(bindings) { bindings[planId] }?.takeIf { it.owner === owner && it.itemId == itemId } ?: return
        synchronized(binding) {
            if (binding.terminal) return
            binding.pending = Event(endpoint, positionMs.coerceIn(0, MAX_POSITION_MS), terminal)
            if (terminal) binding.terminal = true
        }
        // Register before dispatching: a resumed page must wait even when the final
        // report is still queued for IO. The existing binding keeps native coalescing.
        playbackSync.report(owner) {
            withContext(dispatchers.io) {
                while (true) {
                    val event = synchronized(binding) { binding.pending.also { binding.pending = null } } ?: break
                    if (sessions.capture() !== owner) break
                    try {
                        client.post("playback/${event.endpoint}", buildJsonObject {
                            put("item_type", binding.ref.kind)
                            put("item_id", binding.ref.rawId)
                            put("asset_id", binding.assetId)
                            put("position_ms", event.positionMs)
                        }, binding.identity)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Reports never crash playback and are not blindly replayed after a failure.
                    }
                    if (event.terminal) synchronized(bindings) { bindings.remove(planId) }
                }
            }
        }
    }

    private fun ensureOwner(owner: SessionSnapshot) { if (sessions.capture() !== owner) throw UhdHttpException(401) }
    private fun unavailable(): NovumResult.Failure = NovumResult.Failure(NovumError.PlaybackUnavailable(NovumError.PlaybackFailure.SourceUnavailable))
    private fun chooseVersion(videos: List<JsonObject>, strategy: String): JsonObject? = when (strategy) {
        "bitrate" -> videos.maxByOrNull { it.long("bit_rate") ?: 0L }
        "dolby" -> videos.firstOrNull { it.text("video_range").orEmpty().contains("dolby", true) || it.text("video_range").orEmpty().contains("dv", true) } ?: videos.firstOrNull()
        "hdr" -> videos.firstOrNull { it.text("video_range").orEmpty().contains("hdr", true) } ?: videos.firstOrNull()
        "sdr" -> videos.firstOrNull { it.text("video_range").equals("sdr", true) } ?: videos.firstOrNull()
        else -> videos.firstOrNull()
    }
    private fun origin(base: String): String = base.toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString()?.trimEnd('/')
        ?: throw SerializationException("UHD delivery origin invalid")
    private fun subtitleMime(format: String): String? = when (format) {
        "srt", "subrip" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "vtt", "webvtt" -> "text/vtt"
        "ttml", "xml" -> "application/ttml+xml"
        else -> null
    }
    private companion object { const val MAX_POSITION_MS = 604_800_000L }
}
