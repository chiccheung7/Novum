package com.novum.tv.data.repository.team

import com.novum.tv.data.remote.uhd.team.TeamCredential
import com.novum.tv.data.remote.uhd.team.TeamHttpException
import com.novum.tv.data.remote.uhd.team.UhdTeamClient
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class TeamMemberQuery(val keyword: String = "", val expired: Boolean? = null,
    val sortBy: String = "id", val ascending: Boolean = false) {
    fun parameters(cursor: String? = null): Map<String, String?> {
        require(keyword.trim().length <= 128) { "搜索词最多为 128 个字符。" }
        require(sortBy in setOf("id", "expires_at", "traffic_used_bytes"))
        return mapOf("q" to keyword.trim().takeIf { it.isNotEmpty() }, "expired" to expired?.toString(),
            "sort_by" to sortBy, "sort_order" to if (ascending) "asc" else "desc", "limit" to "20", "cursor" to cursor)
    }
}

/** Team authorization and its failures have no dependency on the playback session. */
@Singleton
class UhdTeamRepository @Inject constructor(private val client: UhdTeamClient, private val credentials: TeamCredentialStore) {
    val authorization = credentials.status
    private val intent = AtomicLong()
    private val authorizationCommit = Mutex()

    suspend fun connect(baseUrl: String, enteredKey: String): JsonObject {
        val attempt = intent.incrementAndGet()
        val base = UhdTeamClient.canonicalBase(baseUrl)
        val saved = credentials.credential(requireConnected = false)
        val key = if (enteredKey.isNotEmpty()) enteredKey else saved?.takeIf { it.baseUrl == base }?.apiKey
            ?: throw IllegalArgumentException("请输入此管理地址的平台 API Key；不能使用播放登录凭证。")
        val credential = TeamCredential(base, key)
        val overview = validateOverview(client.overview(credential))
        authorizationCommit.withLock {
            check(intent.get() == attempt) { "团队授权操作已更新，请重试。" }
            credentials.saveVerified(base, key)
        }
        return overview
    }

    suspend fun disconnect(clear: Boolean = false) {
        intent.incrementAndGet()
        authorizationCommit.withLock { if (clear) credentials.clear() else credentials.disconnect() }
    }
    suspend fun overview(): JsonObject = authorized { validateOverview(client.overview(it)) }
    suspend fun members(query: TeamMemberQuery, cursor: String? = null): JsonObject = authorized { client.members(it, query.parameters(cursor)) }
    suspend fun member(id: String): JsonObject = authorized { client.member(it, memberId(id)) }
    suspend fun create(draft: TeamMemberDraft): JsonObject {
        val body = TeamValidation.create(draft)
        return authorized { client.createMember(it, body) }
    }
    suspend fun update(original: JsonObject, draft: TeamMemberDraft): JsonObject {
        val patch = TeamValidation.memberPatch(original, draft)
        if (patch.isEmpty()) return original
        return authorized { client.updateMember(it, memberId(original.teamText("id")), patch) }
    }
    suspend fun setPassword(member: JsonObject, password: String) {
        val body = buildJsonObject { put("password", TeamValidation.password(password)) }
        authorized { client.setPassword(it, memberId(member.teamText("id")), body) }
    }
    suspend fun setTraffic(member: JsonObject, gib: String): JsonObject {
        val bytes = TeamValidation.gibToBytes(gib, 0, 4_294_967_296_000L)
        if (bytes == member.teamLong("traffic_used_bytes")) return member
        val usage = authorized {
            client.setTraffic(it, memberId(member.teamText("id")), buildJsonObject { put("traffic_used_bytes", bytes) })
        }
        val used = (usage["traffic_used_bytes"] as? JsonPrimitive)?.longOrNull
            ?: throw SerializationException("Team traffic usage missing")
        return JsonObject(member + ("traffic_used_bytes" to JsonPrimitive(used)))
    }
    suspend fun delete(member: JsonObject) { authorized { client.deleteMember(it, memberId(member.teamText("id"))) } }
    suspend fun updateSettings(original: JsonObject, delivery: String, allowDownload: Boolean): JsonObject {
        val patch = TeamValidation.settingsPatch(original, delivery, allowDownload)
        if (patch.isEmpty()) return original
        return authorized { client.updateSettings(it, patch) }
    }
    suspend fun covers(): List<JsonObject> = authorized { credential -> client.covers(credential).map { it as? JsonObject ?: throw SerializationException("Team cover missing") } }
    suspend fun previewCover(path: String): ByteArray = authorized { client.coverImage(it, path) }
    suspend fun resetCover(id: String) { authorized { client.resetCover(it, id) } }

    private suspend fun <T> authorized(block: suspend (TeamCredential) -> T): T {
        val credential = credentials.credential() ?: throw TeamHttpException(401)
        try {
            if (!credentials.isCurrent(credential)) throw TeamHttpException(401)
            val result = block(credential)
            if (!credentials.isCurrent(credential)) throw TeamHttpException(401)
            return result
        } catch (error: TeamHttpException) {
            if (error.status == 401) credentials.disconnect(credential.revision)
            throw error
        }
    }

    private fun memberId(id: String): String { require(id.length == 26) { "无效的团队成员 ID。" }; return id }
    private fun validateOverview(team: JsonObject): JsonObject {
        require(team.teamText("expires_at").isNotBlank()) { "团队概览缺少到期时间。" }
        TeamValidation.expiresAt(team.teamText("expires_at"))
        val settings = team["settings"] as? JsonObject ?: throw SerializationException("Team settings missing")
        val numeric = listOf("member_count", "member_limit", "traffic_limit_bytes", "traffic_used_bytes", "renew_day")
        if (numeric.any { (team[it] as? JsonPrimitive)?.longOrNull == null } ||
            (settings["active_video_delivery_limit"] as? JsonPrimitive)?.longOrNull == null ||
            (settings["allow_download"] as? JsonPrimitive)?.booleanOrNull == null) throw SerializationException("Team overview incomplete")
        return team
    }
}
