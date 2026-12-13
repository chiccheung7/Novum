package com.novum.tv.core.log

/**
 * 日志脱敏。
 *
 * 为什么需要：Emby 的鉴权既可能放在 `X-Emby-Token` 请求头，也可能塞在 URL 的
 * `api_key` 查询参数里。一旦异常信息或调试日志把整条 URL 打出来，token 就等于
 * 明文写进了 logcat（电视端 logcat 可被同一设备上的其他应用/调试会话读取）。
 *
 * 策略：**在日志门面统一脱敏**，而不是要求每个调用点自己记得处理——
 * 统一处理可避免调用方遗漏规则。
 */
object LogRedaction {

    /** 脱敏后的占位符。 */
    const val MASK = "***"

    /**
     * 需要脱敏的「键 = 值」模式。
     *
     * 覆盖：URL 查询参数（api_key/token/password）、Emby 鉴权头、通用 Authorization，
     * 以及 JSON 体（`"AccessToken":"..."`——登录响应的 token 就是这种形式，调试时
     * 常被整段打出来）。大小写不敏感，值匹配到 `&`、空白或逗号为止；
     * 同时支持带引号的值（`api_key="..."`）。
     */
    private val patterns: List<Regex> = listOf(
        // JSON：键被引号包住、分隔符是冒号，与查询串的 `key=value` 完全不同形态
        Regex(
            """(?i)("(?:api[_-]?key|access[_-]?token|token|password|passwd|pwd|pw)"\s*:\s*)("(?:\\.|[^"\\])*"|[^,}\s]+)""",
        ),
        Regex("""(?i)((?:api[_-]?key|access[_-]?token|token|password|passwd|pwd)\s*=\s*)("[^"]*"|'[^']*'|[^&\s"']+)"""),
        // 鉴权头：`Bearer <token>` 要连 scheme 一起算前缀，否则只遮住 "Bearer"
        Regex("""(?i)((?:x-emby-token|authorization|proxy-authorization)\s*[:=]\s*(?:bearer\s+)?)("[^"]*"|'[^']*'|[^\s,"']+)"""),
        // Mask the entire URL userinfo section, including both username and password.
        Regex("""(?i)(://)([^/@\s]+)(@)"""),
        // UHDNOW 弹幕端点：token 在 URL 路径里（/api/v1/danmu/{token}/api/v2/…），
        // 异常信息一旦打出整条 URL，token 就随 logcat 泄漏
        Regex("""(?i)(/api/v1/danmu/)([^/?#\s"'<>]+)"""),
    )

    /**
     * 对一条日志文本脱敏。
     *
     * @param message 原始日志。
     * @return 敏感值被替换为 [MASK] 的文本；无敏感内容时原样返回。
     */
    fun redact(message: String): String {
        if (message.isEmpty()) return message
        var result = message
        patterns.forEach { pattern ->
            result = pattern.replace(result) { match ->
                val groups = match.groupValues
                // URL userinfo must be masked as a whole while keeping the scheme and host.
                if (groups.size == 4 && groups[3] == "@") {
                    groups[1] + MASK + groups[3]
                } else {
                    groups[1] + MASK
                }
            }
        }
        return result
    }
}
