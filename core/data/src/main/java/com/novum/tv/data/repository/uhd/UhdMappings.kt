package com.novum.tv.data.repository.uhd

import com.novum.tv.core.error.NovumError
import com.novum.tv.core.network.toNovumError
import com.novum.tv.data.remote.uhd.UhdHttpException
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.model.Episode
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.SubtitleSource
import com.novum.tv.model.VersionSelection
import com.novum.tv.model.hasDolbyVisionMarker
import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
internal fun JsonObject.requiredText(key: String): String = text(key) ?: throw SerializationException("UHD $key missing")
internal fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
internal fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.number(key: String): Double? = (get(key) as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.flagOrNull(key: String): Boolean? = (get(key) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.flag(key: String): Boolean = flagOrNull(key) == true
/** A completed item starts a rewatch at zero even if the server retains its last position. */
internal fun JsonObject.resumePositionMs(): Long =
    if (flag("played")) 0L else (long("position_ms") ?: 0L).coerceAtLeast(0L)
internal fun JsonObject.obj(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.rows(key: String): List<JsonObject> = (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
internal fun JsonElement.asObject(): JsonObject = this as? JsonObject ?: throw SerializationException("UHD object missing")
internal fun uhdRef(value: String, vararg kinds: String): UhdMediaId.Ref =
    UhdMediaId.decode(value)?.takeIf { it.kind in kinds } ?: throw IllegalArgumentException("Invalid native media reference")
internal fun nativePath(vararg segments: String): String = segments.joinToString("/") { UhdNowClient.segment(it) }
internal fun JsonObject.resource(server: String, key: String): String? = text(key)?.let { UhdNowClient.resolveResource(server, it) }
internal fun JsonObject.rating(): Float? = number("rating")?.takeIf { it in 0.0..100.0 }?.div(10)?.toFloat()
internal fun JsonObject.minutes(): Int? = long("duration")?.takeIf { it > 0 }?.div(60)?.coerceAtLeast(1)?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
internal fun JsonObject.genres(): List<String> = rows("genres").mapNotNull { it.text("name") }
internal fun Throwable.toUhdError(): NovumError = when (this) {
    is UhdHttpException -> when (status) {
        401 -> NovumError.Unauthorized()
        404 -> NovumError.NotFound()
        else -> NovumError.Server(status)
    }
    is IllegalArgumentException -> NovumError.Parse()
    else -> toNovumError()
}

internal fun JsonObject.mediaItem(server: String): MediaItem = MediaItem(
    id = UhdMediaId.encode(requiredText("type"), requiredText("id")),
    title = requiredText("title"),
    type = if (text("type") == "movie") "Movie" else "Series",
    year = int("release_year")?.takeIf { it > 0 },
    rating = rating(),
    imageUrl = resource(server, "poster_url"),
    subtitle = int("release_year")?.takeIf { it > 0 }?.toString(),
)

internal fun JsonObject.homeEntry(server: String): HomeEntry {
    val state = obj("user_state")
    return HomeEntry(
        id = UhdMediaId.encode(requiredText("type"), requiredText("id")),
        title = requiredText("title"),
        subtitle = int("release_year")?.takeIf { it > 0 }?.toString(),
        imageUrl = resource(server, "fanart_url") ?: resource(server, "poster_url"),
        posterUrl = resource(server, "poster_url"),
        backdropUrl = resource(server, "fanart_url"),
        logoUrl = resource(server, "logo_url"),
        overview = text("description"),
        rating = rating(), year = int("release_year")?.takeIf { it > 0 },
        type = if (text("type") == "movie") "Movie" else "Series",
        progress = state.int("progress_pct")?.takeIf { it in 1..99 }?.div(100f),
        runtimeMinutes = minutes(), genres = genres(),
        isFavorite = state.flag("favorite"), isPlayed = state.flag("played"),
    )
}

internal fun JsonObject.playbackEntry(server: String, nextUp: Boolean): HomeEntry {
    val episode = requiredText("item_type") == "episode"
    val position = long("position_ms") ?: 0L
    val durationMs = (long("duration") ?: 0L) * 1000
    return HomeEntry(
        id = UhdMediaId.encode(if (episode) "episode" else "movie", requiredText("item_id")),
        title = if (episode) text("series_title") ?: requiredText("title") else requiredText("title"),
        subtitle = if (episode) "S${int("season_number") ?: 0}E${int("episode_number") ?: 0} · ${text("title").orEmpty()}" else null,
        imageUrl = resource(server, "thumb_url") ?: resource(server, "fanart_url") ?: resource(server, "poster_url"),
        posterUrl = resource(server, "poster_url"), backdropUrl = resource(server, "fanart_url"),
        logoUrl = (if (episode) resource(server, "series_logo_url") else null) ?: resource(server, "logo_url"),
        type = if (episode) "Episode" else "Movie",
        seriesId = if (episode) UhdMediaId.encode("tv", requiredText("media_id")) else null,
        progress = int("progress_pct")?.takeIf { it in 1..99 }?.div(100f)
            ?: if (position > 0 && durationMs > position) position.toFloat() / durationMs else null,
        remainingMinutes = if (position > 0 && durationMs > position) ((durationMs - position) / 60_000).coerceAtLeast(1).toInt() else null,
        isNextUp = nextUp,
    )
}

internal fun JsonObject.episode(server: String, seasonNumber: Int, seasonRawId: String? = null): Episode {
    val state = obj("user_state")
    return Episode(
        id = UhdMediaId.encode("episode", requiredText("id")),
        title = text("title") ?: "E${int("episode_number") ?: 0}",
        seasonIndex = seasonNumber, index = int("episode_number") ?: 0,
        played = state.flag("played"), progressMs = state.resumePositionMs(),
        runtimeMinutes = minutes(), imageUrl = resource(server, "thumb_url"), overview = text("description"),
        premiereDate = text("air_date"),
        seasonId = (text("season_id") ?: seasonRawId)?.let { UhdMediaId.encode("season", it) },
    )
}

/** Version choices and direct playback must describe the same movie or exact episode. */
internal fun JsonObject.videosFor(ref: UhdMediaId.Ref): List<JsonObject> = rows("videos").filter { asset ->
    when (ref.kind) {
        "movie" -> asset.text("media_id") == ref.rawId && asset.text("episode_id") == null
        "episode" -> asset.text("episode_id") == ref.rawId
        else -> false
    }
}.distinctBy { it.requiredText("asset_id") }

internal fun JsonObject.bitrateBps(): Long? = long("bit_rate")?.takeIf { it > 0 }
    ?: long("video_bit_rate")?.takeIf { it > 0 }

internal fun JsonObject.versionSelection(): VersionSelection {
    val range = text("video_range").orEmpty()
    return VersionSelection(
        dolby = hasDolbyVisionMarker(range, text("encoding")),
        hdr = range.contains("hdr", true),
        sdr = range.equals("sdr", true),
        bitrateBps = bitrateBps()?.toDouble(),
    )
}

/** The assets endpoint lists sidecars separately from each video's embedded tracks. */
internal fun JsonObject.externalSubtitles(ref: UhdMediaId.Ref, server: String): List<SubtitleSource> =
    rows("subtitles").mapNotNull { subtitle ->
        val episodeId = subtitle.text("episode_id")
        if (episodeId != null && (ref.kind != "episode" || episodeId != ref.rawId)) return@mapNotNull null
        val mediaId = subtitle.text("media_id")
        if (ref.kind == "movie" && mediaId != null && mediaId != ref.rawId) return@mapNotNull null
        val id = subtitle.text("asset_id") ?: return@mapNotNull null
        val mime = when (subtitle.text("format")?.lowercase()) {
            "srt", "subrip" -> "application/x-subrip"
            "ass", "ssa" -> "text/x-ssa"
            "vtt", "webvtt" -> "text/vtt"
            "ttml", "xml" -> "application/ttml+xml"
            else -> return@mapNotNull null
        }
        val resolved = subtitle.resource(server, "play_url") ?: return@mapNotNull null
        val language = ((subtitle["languages"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)
            ?.contentOrNull?.takeIf { it.isNotBlank() }
        val label = subtitle.text("display_name") ?: subtitle.text("name")
            ?.substringBefore('?')?.substringBefore('#')?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.takeIf { it.isNotBlank() }
        SubtitleSource(id, resolved, language, label, mime)
    }

/** Keep the same language and label that Media3 receives, without exposing a delivery URL. */
internal fun JsonObject.externalSubtitleTracks(ref: UhdMediaId.Ref, server: String): List<MediaTrackOption> =
    externalSubtitles(ref, server).map { subtitle ->
        MediaTrackOption(
            label = subtitle.label ?: subtitle.language ?: subtitle.mimeType.substringAfterLast('/').removePrefix("x-"),
            language = subtitle.language,
            rawLabel = subtitle.label.orEmpty(),
        )
    }

internal fun JsonObject.version(external: List<MediaTrackOption> = emptyList()): MediaVersionOption {
    val resolution = int("resolution") ?: int("height")
    val audio = rows("audio_tracks").map { it.detailTrack(audio = true) }
    val subtitles = rows("subtitle_tracks").map { it.detailTrack(audio = false) } + external
    return MediaVersionOption(
        sourceId = requiredText("asset_id"), label = text("display_name") ?: text("name"),
        resolution = resolution?.takeIf { it > 0 }?.let { if (it >= 2160) "4K" else "${it}p" },
        dynamicRange = text("video_range"),
        bitrate = bitrateBps()?.let { String.format(Locale.ROOT, "%.1f Mbps", it / 1_000_000.0) },
        width = int("width")?.takeIf { it > 0 }, height = int("height")?.takeIf { it > 0 },
        codec = text("encoding"), container = text("container"), frameRate = frameRate(text("frame_rate")),
        sizeBytes = long("file_size")?.takeIf { it > 0 }, durationMs = long("duration")?.takeIf { it > 0 }?.times(1000),
        bitDepth = int("bit_depth"),
        audioDetails = audio.map { it.label },
        subtitleDetails = subtitles.map { it.label },
        audioTracks = audio,
        subtitleTracks = subtitles,
        selection = versionSelection(),
    )
}

internal fun JsonObject.trackLabel(): String = listOfNotNull(text("title"), text("language"), text("codec_name"))
    .distinct().joinToString(" · ").ifBlank { "#${int("index") ?: 0}" }
internal fun JsonObject.detailTrack(audio: Boolean = false): MediaTrackOption = MediaTrackOption(
    label = trackLabel(),
    language = text("language"),
    default = flag("is_default"),
    rawLabel = text("title").orEmpty(),
    channels = int("channels")?.takeIf { audio && it > 0 },
)
internal fun frameRate(raw: String?): Float? {
    val parts = raw?.split('/') ?: return null
    val number = if (parts.size == 2) {
        val denominator = parts[1].toFloatOrNull()?.takeIf { it != 0f } ?: return null
        (parts[0].toFloatOrNull() ?: return null) / denominator
    } else raw.toFloatOrNull()
    return number?.takeIf { it.isFinite() && it > 0 }
}
