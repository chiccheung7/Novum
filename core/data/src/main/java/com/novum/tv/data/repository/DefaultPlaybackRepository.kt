package com.novum.tv.data.repository

import com.novum.tv.core.capability.CapabilityProvider
import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.network.toNovumError
import com.novum.tv.core.network.ServerAddress
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.result.failureOf
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.core.result.successOf
import androidx.media3.common.MimeTypes
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.PlaybackInfoRequestDto
import com.novum.tv.data.remote.emby.PlaybackProgressDto
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.pinnedLineUrlFor
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.SubtitleSource
import com.novum.tv.model.TrackOption
import com.novum.tv.model.VideoSpec
import java.net.URI
import java.net.URLDecoder
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 播放仓储默认实现。
 *
 * 地址选择策略：服务端原样直连优先，其次是无编码变化的转封装直通；
 * 两者均不可用时回落 Emby 标准静态流 `/Videos/{id}/stream?Static=true`。
 * 所有 PlaybackInfo 请求都显式关闭服务端转码，轨道选择和解码留给本机 Media3。
 *
 * 之所以必须用服务端下发的地址：托管商可能改写路径（UHDNOW 给的是 `/play/video/...`），
 * 硬编码标准路径会 404。
 *
 * @param clients Emby API 提供者。
 * @param sessionHolder 当前会话，提供服务器地址、用户 id 与 Token。
 * @param settings 设置仓储：提供版本策略和线路选择偏好。
 * @param capability 设备能力：用于显示 Dolby Vision 提示。
 * @param dispatchers 调度器。
 * @param logger 日志门面。
 */
class DefaultPlaybackRepository @Inject constructor(
    private val clients: EmbyApiProvider,
    private val sessionHolder: SessionHolder,
    private val settings: SettingsRepository,
    private val capability: CapabilityProvider,
    private val dispatchers: DispatcherProvider,
    private val logger: NovumLogger,
    private val lineProbe: LineProbe,
    private val strings: MediaStrings,
    private val playbackSync: PlaybackProgressSync = PlaybackProgressSync(sessionHolder),
) : PlaybackRepository {

    override suspend fun plan(
        itemId: String,
        startPositionMs: Long,
        excludeLine: String?,
        mediaSourceId: String?,
    ): NovumResult<PlaybackPlan> {
        if (itemId.startsWith("uhd.")) return failureOf(NovumError.Unauthorized())
        val owner = sessionHolder.capture()
        return withContext(dispatchers.io) {
            val server = owner.server
            if (!isCurrent(owner)) return@withContext failureOf(NovumError.Unauthorized())
            val snapshot = runCatchingSuspend { settings.settings.first() }.getOrNull()
            if (!isCurrent(owner)) return@withContext failureOf(NovumError.Unauthorized())

            val bestLine = runCatchingSuspend {
                lineProbe.lines(
                    excludeBaseUrl = excludeLine,
                    pinnedLine = snapshot?.pinnedLineUrlFor(owner.playbackPrefsNamespace()),
                    pinnedLineCleartextConfirmed = snapshot?.pinnedLineCleartextConfirmed == true,
                ).firstOrNull()
            }.getOrNull()
            if (!isCurrent(owner)) return@withContext failureOf(NovumError.Unauthorized())
            val mediaServer = bestLine?.baseUrl ?: server
            val lineLabel = bestLine?.let {
                if (it.latencyMs in 1 until Long.MAX_VALUE) "${it.displayName} · API ${it.latencyMs}ms"
                else it.displayName
            }
            val token = owner.tokenForUrl(mediaServer)

            fun staticFallback(selectedSourceId: String? = mediaSourceId): PlaybackPlan =
                fallbackPlan(mediaServer, itemId, startPositionMs, token, selectedSourceId).copy(
                    lineLabel = lineLabel,
                    lineBaseUrl = mediaServer,
                    accountNamespace = owner.playbackPrefsNamespace(),
                )

            try {
                val info = requestPlan(owner, itemId, mediaSourceId, startPositionMs.coerceAtLeast(0L))
                if (!isCurrent(owner)) return@withContext failureOf(NovumError.Unauthorized())
                val requestedSource = mediaSourceId?.let { id -> info.MediaSources.firstOrNull { it.Id == id } }
                val source = requestedSource ?: pickVersionByStrategy(info.MediaSources, snapshot?.versionStrategy)
                    ?: return@withContext successOf(staticFallback())
                val directUrl = source.DirectStreamUrl
                    ?.takeIf { source.SupportsDirectPlay || source.SupportsDirectStream }
                    ?.takeIf { path ->
                        !queryParameter(path, "SubtitleMethod").equals("Encode", ignoreCase = true) &&
                            !queryParameter(path, "Static").equals("false", ignoreCase = true) &&
                            !path.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
                    }
                    .toAbsoluteUrl(mediaServer)
                val actualSourceId = source.Id ?: mediaSourceId
                val url = directUrl ?: fallbackPlan(mediaServer, itemId, startPositionMs, token, actualSourceId).url
                val method = when {
                    directUrl == null -> PlayMethod.DirectPlay
                    source.SupportsDirectPlay -> PlayMethod.DirectPlay
                    else -> PlayMethod.DirectStream
                }
                successOf(
                    PlaybackPlan(
                        url = url,
                        method = method,
                        audioTracks = source.tracksOfType("Audio", strings),
                        subtitleTracks = source.tracksOfType("Subtitle", strings),
                        subtitles = source.externalSubtitles(server, itemId, owner.tokenForUrl(server)),
                        durationMs = source.RunTimeTicks?.let { it / TICKS_PER_MS },
                        startPositionMs = startPositionMs.coerceAtLeast(0L),
                        lineLabel = lineLabel,
                        lineBaseUrl = mediaServer,
                        accountNamespace = owner.playbackPrefsNamespace(),
                        videoSpec = source.videoSpec(),
                        playSessionId = info.PlaySessionId,
                        fileName = source.danmuFileName(),
                        mediaSourceId = actualSourceId,
                        dolbyVisionWarning = !capability.capabilities.supportsDolbyVision && source.isDolbyVisionProfile5(),
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                if (!isCurrent(owner)) return@withContext failureOf(NovumError.Unauthorized())
                val error = throwable.toNovumError()
                if (error is NovumError.Unauthorized) failureOf(error)
                else {
                    logger.w(TAG, "PlaybackInfo 失败，回落到 Emby 静态直连流", throwable)
                    successOf(staticFallback())
                }
            }
        }
    }

    /** PlaybackInfo only negotiates direct playback and direct stream; server encoding is disabled. */
    private suspend fun requestPlan(
        owner: SessionSnapshot,
        itemId: String,
        mediaSourceId: String?,
        startPositionMs: Long,
    ) = clients.api(owner.server, owner).playbackInfo(
        itemId = itemId,
        userId = owner.userId,
        body = PlaybackInfoRequestDto(
            MediaSourceId = mediaSourceId,
            StartTimeTicks = startPositionMs.coerceIn(0L, Long.MAX_VALUE / TICKS_PER_MS) * TICKS_PER_MS,
            EnableDirectPlay = true,
            EnableDirectStream = true,
            EnableTranscoding = false,
            IsPlayback = true,
        ),
    )

    /**
     * 优先视频质量选版本（mediaSourceId 未指定时）：
     * - **默认（空）**= 服务端顺序首个（服务器片源默认版本）；
     * - **dolby / hdr / sdr** = 有对应动态范围的片源时优先选之（HDR 含
     *   HDR10/HDR10+/HLG），没有则回落服务端默认；
     * - **bitrate** = 优先视频流码率，缺失时按体积与时长估算平均码率；
     *   所有版本都无法取得码率时才按文件体积兜底；
     * - **ask（每次询问）** = 详情页在点击播放时已弹版本层并把选中版本经路由传入
     *   （mediaSourceId 命中上面第一分支）；走到这里说明入口无法询问（如首页
     *   Hero 播放 CTA），按服务端默认版本处理。
     */
    private fun pickVersionByStrategy(
        sources: List<MediaSourceDto>,
        strategy: String?,
    ): MediaSourceDto? {
        val fallback = sources.firstOrNull() ?: return null
        when (strategy?.lowercase()) {
            "dolby", "hdr", "sdr" -> {
                val matched = sources.firstOrNull { source ->
                    val video = source.MediaStreams.firstOrNull { it.Type == "Video" }
                    val vrt = video?.VideoRangeType.orEmpty()
                    val vr = video?.VideoRange.orEmpty()
                    when (strategy.lowercase()) {
                        "dolby" -> vrt.startsWith("DOVI", true) || vrt.contains("Dolby", true)
                        "hdr" -> vrt.contains("HDR", true) || vrt.contains("HLG", true) ||
                            vr.contains("HDR", true)
                        else -> vrt.contains("SDR", true) || vr.contains("SDR", true)
                    }
                }
                return matched ?: fallback
            }

            "bitrate" -> return sources
                .mapNotNull { source -> source.selectionBitrate()?.let { source to it } }
                .maxByOrNull { (_, bitrate) -> bitrate }?.first
                ?: sources.maxByOrNull { it.Size?.coerceAtLeast(0L) ?: 0L }
                ?: fallback

            else -> return fallback
        }
    }

    override suspend fun reportStarted(
        itemId: String,
        positionMs: Long,
        method: PlayMethod,
        playSessionId: String?,
    ) {
        report(sessionHolder.capture(), itemId, positionMs, method, playSessionId, ReportEvent.Started)
    }

    override suspend fun reportProgress(
        itemId: String,
        positionMs: Long,
        method: PlayMethod,
        playSessionId: String?,
    ) {
        report(sessionHolder.capture(), itemId, positionMs, method, playSessionId, ReportEvent.Progress)
    }

    override suspend fun reportStopped(
        itemId: String,
        positionMs: Long,
        method: PlayMethod,
        playSessionId: String?,
    ) {
        report(sessionHolder.capture(), itemId, positionMs, method, playSessionId, ReportEvent.Stopped)
    }

    override suspend fun reportState(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?, isPaused: Boolean) {
        report(sessionHolder.capture(), itemId, positionMs, method, playSessionId, ReportEvent.Progress, isPaused)
    }

    override fun sessionReporter(): PlaybackReporter {
        val owner = sessionHolder.capture()
        return object : PlaybackReporter {
            override suspend fun reportStarted(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) {
                report(owner, itemId, positionMs, method, playSessionId, ReportEvent.Started)
            }

            override suspend fun reportProgress(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) {
                report(owner, itemId, positionMs, method, playSessionId, ReportEvent.Progress)
            }

            override suspend fun reportState(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?, isPaused: Boolean) {
                report(owner, itemId, positionMs, method, playSessionId, ReportEvent.Progress, isPaused)
            }

            override suspend fun reportStopped(itemId: String, positionMs: Long, method: PlayMethod, playSessionId: String?) {
                report(owner, itemId, positionMs, method, playSessionId, ReportEvent.Stopped)
            }
        }
    }

    private enum class ReportEvent { Started, Progress, Stopped }

    private fun isCurrent(owner: SessionSnapshot): Boolean =
        sessionHolder.capture() === owner && owner.serviceKind in setOf(ServiceKind.Emby, ServiceKind.Jellyfin) && owner.server.isNotBlank() &&
            owner.userId.isNotBlank() && owner.token.isNotBlank()

    /** 排队的收尾请求不能在换账号后借用新身份。失败只记日志，不打断播放。 */
    private suspend fun report(
        owner: SessionSnapshot,
        itemId: String,
        positionMs: Long,
        method: PlayMethod,
        playSessionId: String?,
        event: ReportEvent,
        isPaused: Boolean = false,
    ) {
        if (itemId.startsWith("uhd.")) return
        playbackSync.report(owner, itemId, playSessionId, when (event) {
            ReportEvent.Started -> PlaybackProgressSync.Event.Started
            ReportEvent.Progress -> PlaybackProgressSync.Event.Progress
            ReportEvent.Stopped -> PlaybackProgressSync.Event.Stopped
        }) {
            withContext(dispatchers.io) {
                if (!isCurrent(owner)) return@withContext
                val api = runCatching { clients.api(owner.server, owner) }.getOrNull() ?: return@withContext
                runCatchingSuspend {
                    val body = progressBody(itemId, positionMs, method, playSessionId, isPaused)
                    when (event) {
                        ReportEvent.Started -> api.reportPlaybackStarted(body)
                        ReportEvent.Progress -> api.reportPlaybackProgress(body)
                        ReportEvent.Stopped -> api.reportPlaybackStopped(body)
                    }
                }.onFailure { logger.w(TAG, "播放进度上报失败", it) }
            }
        }
    }

    private fun progressBody(
        itemId: String,
        positionMs: Long,
        method: PlayMethod,
        playSessionId: String?,
        isPaused: Boolean,
    ) = PlaybackProgressDto(
        ItemId = itemId,
        PositionTicks = positionMs.coerceIn(0L, Long.MAX_VALUE / TICKS_PER_MS) * TICKS_PER_MS,
        IsPaused = isPaused,
        CanSeek = true,
        PlayMethod = when (method) {
            PlayMethod.DirectPlay -> "DirectPlay"
            PlayMethod.DirectStream -> "DirectStream"
        },
        PlaySessionId = playSessionId,
    )

    /** 无播放信息时的兜底：Emby 标准静态流。 */
    private fun fallbackPlan(
        server: String,
        itemId: String,
        startPositionMs: Long,
        token: String?,
        mediaSourceId: String? = null,
    ): PlaybackPlan {
        val url = requireNotNull(ServerAddress.resourceUrlBuilder(server, "Videos", itemId, "stream"))
            .setQueryParameter("Static", "true").apply {
                if (!token.isNullOrBlank()) {
                    setQueryParameter("api_key", token)
                }
                if (!mediaSourceId.isNullOrBlank()) {
                    setQueryParameter("MediaSourceId", mediaSourceId)
                }
            }.build().toString()
        return PlaybackPlan(
            url = url,
            method = PlayMethod.DirectPlay,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            subtitles = emptyList(),
            durationMs = null,
            startPositionMs = startPositionMs,
            mediaSourceId = mediaSourceId,
        )
    }

    private companion object {
        const val TAG = "PlaybackRepo"

        /** 1 tick = 100ns。 */
        const val TICKS_PER_MS = 10_000L
    }
}

private val dolbyVisionMarker = Regex("""(?i)\b(?:dolby[ -]?vision|dovi|dvhe|dvh1|dva1|dvav|dav1|dv\b)""")
private val dolbyVisionProfileTag = Regex("""(?i)\b(?:dvhe|dvh1|dva1|dvav|dav1)\.(\d{1,2})\b""")
private val dolbyVisionProfileName = Regex("""(?i)\b(?:dolby[ -]?vision|dovi|dv)[ ._-]*(?:p(?:rofile)?\s*)?(\d{1,2})\b""")
private val numericProfile = Regex("""(?i)(?:p(?:rofile)?\s*)?(\d{1,2})""")

private fun MediaStreamDto.isDolbyVision(): Boolean =
    DvProfile?.let { it > 0 } == true ||
        listOfNotNull(VideoRangeType, VideoRange, CodecTag, Profile).any(dolbyVisionMarker::containsMatchIn)

/** 服务器明确的档位优先。dvhe.08.05 的 08 是档位，05 是级别。 */
private fun MediaStreamDto.dolbyVisionProfile(): Int? {
    DvProfile?.takeIf { it > 0 }?.let { return it }
    if (!isDolbyVision()) return null
    for (field in listOfNotNull(CodecTag, Profile, VideoRangeType, VideoRange)) {
        val match = dolbyVisionProfileTag.find(field) ?: dolbyVisionProfileName.find(field)
        if (match != null) return match.groupValues[1].toInt()
    }
    return numericProfile.matchEntire(Profile.orEmpty().trim())?.groupValues?.get(1)?.toInt()
}

/** Profile 5 has no HDR10 base layer; other DV profiles must not show the color warning. */
internal fun MediaSourceDto.isDolbyVisionProfile5(): Boolean =
    MediaStreams.firstOrNull { it.Type == "Video" }?.dolbyVisionProfile() == 5

/** 相对地址补全为绝对地址；空值原样返回 null。 */
private fun String?.toAbsoluteUrl(server: String): String? {
    val path = this?.takeIf { it.isNotBlank() } ?: return null
    return ServerAddress.resolveUrl(server, path)
}

/** Reads a query value from either a relative Emby path or an absolute URL. */
private fun queryParameter(path: String, name: String): String? =
    runCatching {
        URI(path).rawQuery?.split('&')?.firstNotNullOfOrNull { pair ->
            val key = pair.substringBefore('=')
            if (URLDecoder.decode(key, "UTF-8") == name) {
                URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            } else null
        }
    }.getOrNull()

/** Compare rates in bits/second; raw file bytes cannot be compared with a stream's BitRate. */
private fun MediaSourceDto.selectionBitrate(): Double? {
    MediaStreams.firstOrNull { it.Type == "Video" }?.BitRate
        ?.takeIf { it > 0L }?.let { return it.toDouble() }
    val bytes = Size?.takeIf { it > 0L } ?: return null
    val ticks = RunTimeTicks?.takeIf { it > 0L } ?: return null
    return bytes.toDouble() * 80_000_000.0 / ticks
}

/**
 * 弹幕匹配用的资源文件名：优先 `Path` 的文件段（去目录与查询串），
 * 缺 Path 时回落 `Name`；两者都空返回 null（弹幕只能手动搜索匹配）。
 */
internal fun MediaSourceDto.danmuFileName(): String? {
    val fromPath = Path?.substringBefore('?')?.substringAfterLast('/')?.substringAfterLast('\\')
        ?.takeIf { it.isNotBlank() }
    return fromPath ?: Name?.takeIf { it.isNotBlank() }
}

/**
 * 从媒体源提取视频规格，供播放器信息面板展示。
 *
 * HDR 只认服务端明确标注的动态范围和杜比视界档位，SDR 保持 null。
 */
private fun MediaSourceDto.videoSpec(): VideoSpec? {
    val video = MediaStreams.firstOrNull { it.Type == "Video" } ?: return null
    val audio = MediaStreams.firstOrNull { it.Type == "Audio" }
    return VideoSpec(
        width = video.Width,
        height = video.Height,
        codec = video.Codec,
        bitrate = video.BitRate,
        frameRate = sequenceOf(video.FrameRate, video.AverageFrameRate, video.RealFrameRate)
            .filterNotNull().firstOrNull { it.isFinite() && it > 0f },
        hdr = if (video.isDolbyVision()) {
            video.dolbyVisionProfile()?.let { "Dolby Vision P$it" } ?: "Dolby Vision"
        } else {
            sequenceOf(video.VideoRangeType, video.VideoRange).filterNotNull().firstOrNull { range ->
                range.contains("HDR", ignoreCase = true) || range.equals("HLG", ignoreCase = true)
            }
        },
        container = Container,
        audioCodec = audio?.Codec,
        audioChannels = audio?.Channels,
    )
}

/**
 * 外挂字幕源收集。
 *
 * 优先使用服务端提供的 DeliveryUrl；外部字幕缺少该地址时，按 Emby 标准端点构造。
 * 内嵌字幕随容器播放，不需要单独的字幕地址。
 */
private fun MediaSourceDto.externalSubtitles(
    server: String,
    itemId: String,
    token: String?,
): List<SubtitleSource> =
    MediaStreams
        .mapIndexed { index, stream ->
            if (stream.Type != "Subtitle") return@mapIndexed null
            val streamIndex = stream.Index ?: index
            // 优先使用服务端地址；外部字幕缺少该地址时按 Emby 标准端点构造。
            val delivered = stream.DeliveryUrl.toAbsoluteUrl(server)
            val constructed = if (stream.IsExternal && !stream.Codec.isNullOrBlank()) {
                ServerAddress.resourceUrlBuilder(server, "Videos", itemId, Id.orEmpty(), "Subtitles",
                    streamIndex.toString(), "Stream.${stream.Codec?.lowercase()}")
                    ?.apply {
                        if (!token.isNullOrBlank()) setQueryParameter("api_key", token)
                    }
                    ?.build()?.toString()
            } else {
                null
            }
            val url = delivered ?: constructed ?: return@mapIndexed null
            val mimeType = stream.Codec.toSubtitleMime() ?: return@mapIndexed null
            SubtitleSource(
                id = "sub-$streamIndex-${stream.Language.orEmpty()}",
                url = url,
                language = stream.Language.normalizeLanguage(),
                label = stream.DisplayTitle ?: stream.Title,
                mimeType = mimeType,
            )
        }.mapNotNull { it }

private fun String?.normalizeLanguage(): String? = this
    ?.substringBefore('&')
    ?.substringBefore(' ')
    ?.trim()
    ?.takeIf { it.isNotBlank() && it != "und" }

/** Unsupported binary formats must never be advertised as plain-text SRT. */
internal fun String?.toSubtitleMime(): String? = when (this?.lowercase()) {
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    "vtt", "webvtt" -> MimeTypes.TEXT_VTT
    "ttml" -> MimeTypes.APPLICATION_TTML
    "mov_text" -> MimeTypes.APPLICATION_SUBRIP
    "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
    "pgs", "pgssub", "hdmv_pgs_subtitle", "sup" -> MimeTypes.APPLICATION_PGS
    // Raw DVB/VobSub deliveries need initialization/palette data not carried by SubtitleSource.
    // Embedded DVB/PGS cues are rendered from the container through the native subtitle view.
    else -> null
}

/** 过滤出指定类型的轨，并生成可展示的选项。 */
private fun MediaSourceDto.tracksOfType(type: String, strings: MediaStrings): List<TrackOption> =
    MediaStreams.filter { it.Type == type && (type != "Subtitle" || it.Index?.let { index -> index >= 0 } == true) }
        .mapIndexed { index, stream ->
            TrackOption(
                index = stream.Index ?: index,
                label = stream.displayLabel(type, index, strings),
                language = stream.Language.normalizeLanguage(),
            )
        }

/** 轨道展示名：优先服务端标题，其次「语言 · 编码」（兜底文案经 [MediaStrings]）。 */
private fun MediaStreamDto.displayLabel(type: String, index: Int, strings: MediaStrings): String {
    // 兜底名自带序号（「音轨 2」），只拼后面的规格段
    val prefix = if (type == "Audio") strings.audioTrackLabel(index + 1) else strings.subtitleTrackLabel(index + 1)
    val title = DisplayTitle?.takeIf { it.isNotBlank() }
    val detail = listOfNotNull(
        Language?.takeIf { it.isNotBlank() && it != "und" },
        Codec?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    return when {
        title != null && detail.isNotEmpty() -> "$title（$detail）"
        title != null -> title
        detail.isNotEmpty() -> "$prefix · $detail"
        else -> prefix
    }
}
