package com.novum.tv.data.repository.team

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.team.TeamHttpException
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.SessionSecretCipher
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class UhdTeamRepositoryTest {
    @Test fun verifiesOwnerBeforeEncryptingOrSavingAndKeepsPlaybackCredentialsSeparate() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        val requests = CopyOnWriteArrayList<Request>()
        val repository = UhdTeamRepository(client(requests) { request ->
            assertTrue(storage.data.value.asMap().isEmpty())
            assertEquals("management-only-fixture", request.header("Authorization"))
            200 to TEAM
        }, store)
        val playback = SessionHolder().apply { update(Session("https://playback.example", "playback-fixture", "user", "name", "server", "device")) }
        repository.connect("https://management.example", "management-only-fixture")
        val stored = storage.data.value.asMap().values.joinToString()
        assertFalse(stored.contains("management-only-fixture"))
        assertFalse(stored.contains("playback-fixture"))
        assertEquals("management-only-fixture", store.credential()?.apiKey)
        assertEquals("playback-fixture", playback.capture().token)
        assertTrue(store.status.first().connected)
    }

    @Test fun failedReplacementDoesNotOverwriteExistingAuthorization() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        store.saveVerified("https://old-management.example", "old-fixture")
        val repository = UhdTeamRepository(client(CopyOnWriteArrayList()) { 403 to "{}" }, store)
        val error = runCatching { repository.connect("https://new-management.example", "new-fixture") }.exceptionOrNull()
        assertEquals(403, (error as TeamHttpException).status)
        assertEquals("old-fixture", store.credential()?.apiKey)
        assertEquals("https://old-management.example", store.status.first().baseUrl)
    }

    @Test fun emptyOrInvalidOverviewCannotBeSavedAsVerifiedOwner() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        val repository = UhdTeamRepository(client(CopyOnWriteArrayList()) { 200 to "{}" }, store)
        assertTrue(runCatching { repository.connect("https://management.example", "fixture") }.isFailure)
        assertFalse(store.status.first().hasCredential)
    }

    @Test fun unchangedTeamSettingsSendNothingAndDownloadOnlyPatchDoesNotOverrideConcurrency() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        store.saveVerified("https://management.example", "fixture")
        val requests = CopyOnWriteArrayList<Request>()
        val repository = UhdTeamRepository(client(requests) { 200 to "{\"active_video_delivery_limit\":2,\"allow_download\":false}" }, store)
        val original = Json.parseToJsonElement("{\"active_video_delivery_limit\":2,\"allow_download\":true}").jsonObject
        assertEquals(original, repository.updateSettings(original, "2", true))
        assertTrue(requests.isEmpty())
        repository.updateSettings(original, "2", false)
        val request = requests.single()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v2/team/settings", request.url.encodedPath)
        val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals(setOf("allow_download"), body.keys)
        assertEquals("false", body["allow_download"]!!.jsonPrimitive.content)
    }

    @Test fun unauthorizedDisconnectsOnlyManagementAndDisconnectRetainsEncryptedKeyUntilClear() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        store.saveVerified("https://management.example", "management-fixture")
        val playback = SessionHolder().apply { update(Session("https://playback.example", "playing-fixture", "id", "", "", "device")) }
        val repository = UhdTeamRepository(client(CopyOnWriteArrayList()) { 401 to "{}" }, store)
        assertEquals(401, (runCatching { repository.overview() }.exceptionOrNull() as TeamHttpException).status)
        assertNull(store.credential())
        assertEquals("management-fixture", store.credential(requireConnected = false)?.apiKey)
        assertEquals("playing-fixture", playback.capture().token)
        assertFalse(store.status.first().connected)
        repository.disconnect(clear = true)
        assertFalse(store.status.first().hasCredential)
        assertEquals("", store.status.first().baseUrl)
    }

    @Test fun savedKeyCannotBeForwardedToChangedManagementAddress() = runBlocking {
        val storage = MemoryPreferences()
        val store = TeamCredentialStore(storage, FixtureCipher())
        store.saveVerified("https://old.example", "saved-fixture")
        val requests = CopyOnWriteArrayList<Request>()
        val repository = UhdTeamRepository(client(requests) { 200 to TEAM }, store)
        assertTrue(runCatching { repository.connect("https://new.example", "") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(requests.isEmpty())
    }

    @Test fun credentialsAreRedactedAndMemberPatchContainsOnlyActualChanges() {
        val original = Json.parseToJsonElement(MEMBER).jsonObject
        val draft = TeamValidation.memberDraft(original)
        assertTrue(TeamValidation.memberPatch(original, draft).isEmpty())
        val patch = TeamValidation.memberPatch(original, draft.copy(trafficGiB = "1.5"))
        assertEquals(setOf("traffic_limit_bytes"), patch.keys)
        assertEquals("1610612736", patch["traffic_limit_bytes"]!!.jsonPrimitive.content)
        assertFalse(draft.copy(password = "secret-fixture").toString().contains("secret-fixture"))
        // A valid old zero quota must not prevent editing an unrelated supported field.
        val zeroQuota = JsonObject(original + ("traffic_limit_bytes" to kotlinx.serialization.json.JsonPrimitive(0)))
        val changed = TeamValidation.memberPatch(zeroQuota, TeamValidation.memberDraft(zeroQuota).copy(renewDay = "2"))
        assertEquals(setOf("renew_day"), changed.keys)
    }

    @Test fun trafficCorrectionUsesThePutResponseWithoutFetchingTheMemberAgain() = runBlocking {
        val store = TeamCredentialStore(MemoryPreferences(), FixtureCipher())
        store.saveVerified("https://management.example", "fixture")
        val requests = CopyOnWriteArrayList<Request>()
        val repository = UhdTeamRepository(client(requests) { 200 to """{"traffic_used_bytes":1073741825}""" }, store)
        val original = Json.parseToJsonElement(MEMBER).jsonObject

        val updated = repository.setTraffic(original, "1")

        assertEquals("PUT", requests.single().method)
        assertTrue(requests.single().url.encodedPath.endsWith("/traffic-usage"))
        assertEquals(1_073_741_825L, updated.teamLong("traffic_used_bytes"))
        assertEquals(original.teamText("username"), updated.teamText("username"))
    }

    @Test fun quantitiesUseExactIntegerBytesAndPasswordsUseUtf8ByteLength() {
        assertEquals(1_610_612_736L, TeamValidation.gibToBytes("1.5"))
        assertEquals("1.5", TeamValidation.bytesToGiB(1_610_612_736))
        assertTrue(runCatching { TeamValidation.gibToBytes("4097") }.isFailure)
        assertTrue(runCatching { TeamValidation.gibToBytes("1.00000000001") }.isFailure)
        assertEquals("汉汉汉", TeamValidation.password("汉汉汉"))
        assertTrue(runCatching { TeamValidation.password("汉汉") }.isFailure)
        assertTrue(runCatching { TeamValidation.password("汉".repeat(22)) }.isFailure)
        assertEquals(64, TeamValidation.password("a".repeat(64)).length)
        assertTrue(runCatching { TeamValidation.password("a".repeat(65)) }.isFailure)
        assertTrue(runCatching { TeamValidation.expiresAt("2027-01-01T12:00:00") }.isFailure)
        assertEquals("2027-01-01T12:00:00+08:00", TeamValidation.expiresAt("2027-01-01T12:00:00+08:00"))
    }

    private fun client(requests: MutableList<Request>, exchange: (Request) -> Pair<Int, String>): UhdTeamClient = UhdTeamClient(Json,
        OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val (status, data) = exchange(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body("{\"ok\":${status in 200..299},\"data\":$data}".toResponseBody("application/json".toMediaType())).build()
        }.build())

    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        private val mutex = Mutex()
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = mutex.withLock {
            transform(data.value).also { data.value = it }
        }
    }
    private class FixtureCipher : SessionSecretCipher {
        override fun encrypt(plaintext: String): String = "enc:" + plaintext.toByteArray().joinToString("") { ((it.toInt() xor 90) and 255).toString(16).padStart(2, '0') }
        override fun decrypt(ciphertext: String): String? = if (!isEncrypted(ciphertext)) null else
            ciphertext.removePrefix("enc:").chunked(2).map { (it.toInt(16) xor 90).toByte() }.toByteArray().toString(Charsets.UTF_8)
        override fun isEncrypted(value: String) = value.startsWith("enc:")
    }
    private companion object {
        const val TEAM = """{"expires_at":"2027-12-31T23:59:59+08:00","member_count":1,"member_limit":5,"traffic_limit_bytes":107374182400,"traffic_used_bytes":0,"renew_day":1,"settings":{"active_video_delivery_limit":2,"allow_download":true}}"""
        const val MEMBER = """{"id":"01JABCDEF0123456789ABCDEFG","username":"member","expires_at":"2027-12-31T23:59:59+08:00","traffic_limit_bytes":1073741824,"traffic_used_bytes":0,"renew_day":1,"active_video_delivery_limit":2,"allow_download":true,"session_count":1}"""
    }
}
