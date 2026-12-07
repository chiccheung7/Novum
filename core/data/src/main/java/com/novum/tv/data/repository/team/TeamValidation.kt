package com.novum.tv.data.repository.team

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class TeamMemberDraft(
    val username: String = "", val password: String = "", val expiresAt: String = "", val trafficGiB: String = "",
    val renewDay: String = "", val deliveryLimit: String = "", val allowDownload: Boolean? = null,
) { override fun toString() = "TeamMemberDraft(redacted)" }

object TeamValidation {
    private val GIB = BigDecimal("1073741824")
    fun bytesToGiB(bytes: Long): String = BigDecimal.valueOf(bytes).divide(GIB).stripTrailingZeros().toPlainString()
    fun gibToBytes(value: String, minimum: Long = 1_073_741_824L, maximum: Long = 4_398_046_511_104L): Long {
        val bytes = runCatching { value.trim().toBigDecimal().multiply(GIB).setScale(0, RoundingMode.UNNECESSARY).longValueExact() }
            .getOrElse { throw IllegalArgumentException("请输入可精确换算为整数字节的 GiB 数值。") }
        require(bytes in minimum..maximum) { "流量数值超出允许范围。" }
        return bytes
    }
    fun password(value: String): String {
        require(value.toByteArray(Charsets.UTF_8).size in 8..64) { "密码按 UTF-8 编码必须为 8–64 字节。" }
        return value
    }
    fun expiresAt(value: String): String {
        val normalized = value.trim()
        require(normalized.matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})")) &&
            runCatching { OffsetDateTime.parse(normalized) }.isSuccess) { "到期时间须为带时区的 RFC3339，例如 2027-01-31T23:59:59+08:00。" }
        return normalized
    }
    fun integer(value: String, minimum: Int, maximum: Int, label: String): Int =
        value.trim().toIntOrNull()?.takeIf { it in minimum..maximum } ?: throw IllegalArgumentException("$label 须为 $minimum–$maximum。")

    fun create(draft: TeamMemberDraft): JsonObject = buildJsonObject {
        val username = draft.username.trim()
        require(username.codePointCount(0, username.length) in 3..16) { "用户名须为 3–16 个字符。" }
        put("username", username); put("password", password(draft.password)); put("expires_at", expiresAt(draft.expiresAt))
        put("traffic_limit_bytes", gibToBytes(draft.trafficGiB))
        if (draft.renewDay.isNotBlank()) put("renew_day", integer(draft.renewDay, 1, 31, "重置日"))
        if (draft.deliveryLimit.isNotBlank()) put("active_video_delivery_limit", integer(draft.deliveryLimit, 0, 64, "同时播放数"))
        draft.allowDownload?.let { put("allow_download", it) }
    }

    fun memberDraft(member: JsonObject) = TeamMemberDraft(
        username = member.teamText("username"), expiresAt = member.teamText("expires_at"),
        trafficGiB = bytesToGiB(member.teamLong("traffic_limit_bytes")),
        renewDay = member.teamLong("renew_day").toString(), deliveryLimit = member.teamLong("active_video_delivery_limit").toString(),
        allowDownload = member.teamBoolean("allow_download"),
    )

    fun memberPatch(original: JsonObject, draft: TeamMemberDraft): JsonObject = buildJsonObject {
        val expires = expiresAt(draft.expiresAt)
        if (OffsetDateTime.parse(expires).toInstant() != OffsetDateTime.parse(original.teamText("expires_at")).toInstant()) put("expires_at", expires)
        val traffic = gibToBytes(draft.trafficGiB, 0, Long.MAX_VALUE)
        if (traffic != original.teamLong("traffic_limit_bytes")) {
            require(traffic in 1_073_741_824L..4_398_046_511_104L) { "修改后的流量额度须为 1–4096 GiB。" }
            put("traffic_limit_bytes", traffic)
        }
        val day = integer(draft.renewDay, 1, 31, "重置日")
        if (day.toLong() != original.teamLong("renew_day")) put("renew_day", day)
        val limit = integer(draft.deliveryLimit, 0, 64, "同时播放数")
        if (limit.toLong() != original.teamLong("active_video_delivery_limit")) put("active_video_delivery_limit", limit)
        draft.allowDownload?.takeIf { it != original.teamBoolean("allow_download") }?.let { put("allow_download", it) }
    }

    fun settingsPatch(original: JsonObject, delivery: String, allowDownload: Boolean): JsonObject = buildJsonObject {
        val limit = integer(delivery, 0, 64, "同时播放数")
        if (limit.toLong() != original.teamLong("active_video_delivery_limit")) put("active_video_delivery_limit", limit)
        if (allowDownload != original.teamBoolean("allow_download")) put("allow_download", allowDownload)
    }
}

fun JsonObject.teamText(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.teamLong(key: String): Long = (get(key) as? JsonPrimitive)?.longOrNull ?: 0L
fun JsonObject.teamBoolean(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
