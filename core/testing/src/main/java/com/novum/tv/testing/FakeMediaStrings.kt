package com.novum.tv.testing

import com.novum.tv.data.text.MediaStrings

/**
 * [MediaStrings] 的测试替身：返回固定文案，
 * 仓储测试断言（如「导演」职位兜底）不需要 Robolectric 就能跑。
 */
object FakeMediaStrings : MediaStrings {
    override fun recentBroadcastsTitle(): String = "近期热播"
    override fun hotRecommendationsTitle(): String = "热播推荐"
    override fun typeMovie(): String = "电影"
    override fun typeSeries(): String = "剧集"
    override fun typeEpisode(): String = "分集"
    override fun typeBoxSet(): String = "合集"
    override fun versionLabel(number: Int): String = "版本 $number"
    override fun audioTrackLabel(number: Int): String = "音轨 $number"
    override fun subtitleTrackLabel(number: Int): String = "字幕 $number"
    override fun roleActor(): String = "演员"
    override fun roleDirector(): String = "导演"
    override fun roleWriter(): String = "编剧"
    override fun roleProducer(): String = "制片"
    override fun roleComposer(): String = "作曲"
    override fun roleGuestStar(): String = "客串"
    override fun seasonLabel(number: Int): String = "第 $number 季"
    override fun episodeLabel(number: Int): String = "第 $number 集"
    override fun runtimeLabel(minutes: Int): String = when {
        minutes < 60 -> "$minutes 分钟"
        minutes % 60 == 0 -> "${minutes / 60} 小时"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分钟"
    }

    override fun danmuRateLimited(): String = "弹幕请求较多，请稍后重试"

    override fun danmuHttpError(code: Int): String = when (code) {
        401 -> "弹幕凭证无效或已过期，请检查当前账户的凭证"
        403 -> "弹幕访问受限，请检查订阅、剩余流量和当前接入域名"
        404 -> "弹幕路由未开放或请求的资源不存在"
        502 -> "弹幕上游连接或响应异常，请稍后重试"
        503 -> "弹幕服务未配置或暂时不可用，请稍后重试"
        504 -> "弹幕上游请求超时，请稍后重试"
        else -> "服务器返回异常（$code）"
    }

    override fun danmuRateLimited(seconds: Long): String = "弹幕请求较多，请等待 $seconds 秒后重试"

    override fun uhdInvalidServer(): String = "请输入有效的 UHDNow 接入地址"
    override fun uhdInvalidLoginCode(): String = "请输入 8 位登录码，保留开头的 0"
    override fun uhdLoginError(status: Int, useCode: Boolean): String = when (status) {
        401 -> if (useCode) "登录码无效、过期或已使用，请生成新码" else "账号或媒体客户端密码不正确"
        403 -> "邮箱未验证或订阅不可用，请处理后重新生成登录码"
        409 -> "登录会话数已达上限，请处理设备后重新生成登录码"
        429 -> "登录请求较多，请稍后重试"
        else -> "UHDNow 服务暂不可用，请重试"
    }
}
