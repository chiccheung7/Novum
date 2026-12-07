package com.novum.tv.data.repository.uhd

import com.novum.tv.data.remote.uhd.UhdMediaId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

data class WatchPartyMedia(val itemType: String, val itemId: String, val assetId: String) {
    val encodedItemId: String get() = UhdMediaId.encode(itemType, itemId)
}

data class WatchPartyMember(val userId: String, val name: String, val online: Boolean, val status: String)

data class WatchPartyRoom(
    val id: String,
    val invite: String,
    val hostId: String,
    val media: WatchPartyMedia,
    val members: List<WatchPartyMember>,
    val phase: String,
    val positionMs: Long,
    val serverMs: Long,
    val rate: Float,
    val intent: Boolean,
    val epoch: Long,
    val term: Long,
    val revision: Long,
    val locked: Boolean,
    val maxMembers: Int,
) {
    fun positionAt(serverNowMs: Long): Long = (positionMs +
        if (phase == "playing") ((serverNowMs - serverMs).coerceAtLeast(0L).coerceAtMost(60_000L) * rate).toLong() else 0L)
        .coerceIn(0L, 604_800_000L)
}

data class WatchPartyState(
    val room: WatchPartyRoom? = null,
    val busy: Boolean = false,
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
    val isHost: Boolean = false,
    val serverOffsetMs: Long = 0L,
    /** Stable local error keys, never a server response body or a credential-bearing URL. */
    val error: String? = null,
)

internal fun parseWatchPartyRoom(row: JsonObject): WatchPartyRoom {
    fun text(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun number(key: String) = (row[key] as? JsonPrimitive)?.longOrNull ?: 0L
    val media = row["media"] as? JsonObject ?: error("Missing party media")
    fun mediaText(key: String) = (media[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val type = mediaText("item_type").also { require(it == "movie" || it == "episode") }
    val rawId = mediaText("item_id").also { require(it.isNotBlank() && it.length <= 2048) }
    val asset = mediaText("asset_id").also { require(it.isNotBlank() && it.length <= 2048) }
    return WatchPartyRoom(
        id = text("id").also { require(it.matches(Regex("[A-Za-z0-9-]{16,128}"))) },
        invite = text("invite").also { require(it.matches(Regex("[0-9]{8}"))) },
        hostId = text("host_id"), media = WatchPartyMedia(type, rawId, asset),
        members = (row["members"] as? JsonArray).orEmpty().take(10).mapNotNull { element ->
            val member = element as? JsonObject ?: return@mapNotNull null
            fun memberText(key: String) = (member[key] as? JsonPrimitive)?.contentOrNull.orEmpty().take(200)
            WatchPartyMember(memberText("user_id"), memberText("name"),
                (member["online"] as? JsonPrimitive)?.booleanOrNull == true, memberText("status"))
        },
        phase = text("phase").also { require(it in setOf("preparing", "loading", "aligning", "waiting", "playing", "paused", "buffering", "ended")) },
        positionMs = number("position_ms").coerceIn(0L, 604_800_000L), serverMs = number("server_ms"),
        rate = ((row["rate"] as? JsonPrimitive)?.doubleOrNull ?: 1.0).also { require(it.isFinite() && it in .25..3.0) }.toFloat(),
        intent = (row["intent"] as? JsonPrimitive)?.booleanOrNull == true,
        epoch = number("epoch"), term = number("term"), revision = number("revision"),
        locked = (row["locked"] as? JsonPrimitive)?.booleanOrNull == true,
        maxMembers = number("max_members").toInt().coerceIn(1, 10),
    )
}
