package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class UhdLibrarySettingsTest {
    private val owner = SessionSnapshot(server = "https://access.example", token = "fixture")

    @Test fun nullMeansDefaultCollectionOrderAndEmptyArrayMeansHideAll() {
        val collections = listOf(UhdCollectionSetting("a", "A"), UhdCollectionSetting("b", "B"))
        val defaults = parseUhdLibraryPreferences(Json.parseToJsonElement("""{"mode":"anime","anime_collection_ids":null}""").jsonObject,
            collections, owner)
        assertEquals(listOf("a", "b"), defaults.displayedIds)
        assertEquals("anime", defaults.saveBody(defaults.displayedIds)["mode"].toString().trim('"'))

        val hidden = parseUhdLibraryPreferences(Json.parseToJsonElement("""{"mode":"normal","normal_collection_ids":[]}""").jsonObject,
            collections, owner)
        assertTrue(hidden.displayedIds.isEmpty())
        assertEquals("[]", hidden.saveBody(emptyList())["collection_ids"].toString())
    }

    @Test fun collectionSaveValidatesCandidatesAndRetainsRequiredCompatibilityMode() {
        val collections = listOf(UhdCollectionSetting("a", "A"), UhdCollectionSetting("b", "B"))
        val source = parseUhdLibraryPreferences(Json.parseToJsonElement("""{"mode":"normal","normal_collection_ids":["b","a"]}""").jsonObject,
            collections, owner)
        val body = source.saveBody(listOf("a", "b"))
        assertEquals("normal", body["mode"]!!.toString().trim('"'))
        assertEquals("[\"a\",\"b\"]", body["collection_ids"].toString())
        assertThrows(IllegalArgumentException::class.java) { source.saveBody(listOf("unknown")) }
        assertThrows(IllegalArgumentException::class.java) { source.saveBody(listOf("a", "a")) }
    }

    @Test fun libraryPayloadRequiresBothTheFullCandidateSetAndCurrentPreferences() {
        assertThrows(Exception::class.java) {
            parseUhdLibrarySettings(Json.parseToJsonElement("""{"collections":[]}""").jsonObject, owner)
        }
    }
}
