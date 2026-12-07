package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionSnapshot
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

data class UhdCollectionSetting(val id: String, val name: String)

/** null is the server's default order; an empty list deliberately hides every collection. */
data class UhdLibrarySettings(
    val collections: List<UhdCollectionSetting>,
    val visibleIds: List<String>?,
    internal val legacyMode: String,
    internal val owner: SessionSnapshot,
) {
    val displayedIds: List<String> get() = (visibleIds ?: collections.map { it.id })
        .filter { id -> collections.any { it.id == id } }.distinct()
}

internal fun parseUhdLibrarySettings(data: JsonObject, owner: SessionSnapshot): UhdLibrarySettings {
    val collections = (data["collections"] as? JsonArray ?: throw SerializationException("UHD collection candidates missing"))
        .map { raw ->
            val row = raw as? JsonObject ?: throw SerializationException("UHD collection missing")
            UhdCollectionSetting(row.libraryText("id"), row.libraryText("name"))
        }.distinctBy { it.id }
    val preferences = data["preferences"] as? JsonObject ?: throw SerializationException("UHD library preferences missing")
    return parseUhdLibraryPreferences(preferences, collections, owner)
}

internal fun parseUhdLibraryPreferences(preferences: JsonObject, collections: List<UhdCollectionSetting>, owner: SessionSnapshot): UhdLibrarySettings {
    val mode = preferences.libraryText("mode").takeIf { it == "normal" || it == "anime" }
        ?: throw SerializationException("UHD library compatibility mode invalid")
    val value = preferences["${mode}_collection_ids"] ?: throw SerializationException("UHD collection order missing")
    val ids = when (value) {
        JsonNull -> null
        is JsonArray -> value.map { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: throw SerializationException("UHD collection ID missing") }.distinct()
        else -> throw SerializationException("UHD collection order invalid")
    }
    return UhdLibrarySettings(collections, ids, mode, owner)
}

/** Carry the required legacy field unchanged; it is never offered as a separate library mode. */
internal fun UhdLibrarySettings.saveBody(ids: List<String>): JsonObject {
    require(ids.distinct().size == ids.size && ids.all { id -> collections.any { it.id == id } })
    return buildJsonObject {
        put("mode", legacyMode)
        put("collection_ids", JsonArray(ids.map(::JsonPrimitive)))
    }
}

private fun JsonObject.libraryText(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: throw SerializationException("UHD library $key missing")
