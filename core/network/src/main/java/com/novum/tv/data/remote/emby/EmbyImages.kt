package com.novum.tv.data.remote.emby

import com.novum.tv.core.network.ServerAddress
import okhttp3.HttpUrl

/**
 * Emby 图片地址构造。
 *
 * 图片路径为 Items/{id}/Images/{type}；maxWidth 指定请求宽度；tag 用作图片版本号以支持缓存失效。
 * 图片请求固定使用 DEFAULT_MAX_WIDTH，服务端未执行缩放时仍可正常返回原图。
 */
object EmbyImages {

    /** 主图/横图统一请求宽度：卡片显示宽 402px 的超采样余量。 */
    private const val DEFAULT_MAX_WIDTH = 540

    /**
     * 主图（海报 / 缩略图）。
     *
     * @param server 服务器地址，不含尾部斜杠。
     * @param itemId 条目 id。
     * @param tag `ImageTags["Primary"]`，可为空。
     * @param maxWidth 服务端缩放宽度（恒 [DEFAULT_MAX_WIDTH]，服务端失效时回原图）。
     */
    fun primary(
        server: String,
        itemId: String,
        tag: String?,
        maxWidth: Int = DEFAULT_MAX_WIDTH,
    ): String = build(server, itemId, "Primary", tag, maxWidth)

    /**
     * 横版缩略图（Thumb），用于 16:9 卡片行。
     * 并非所有影片都有 Thumb；调用方应检查 ImageTags，缺失时回落到 [primary]。
     *
     * @param server 服务器地址，不含尾部斜杠。
     * @param itemId 条目 id。
     * @param tag 图片版本号，可为空。
     * @param maxWidth 请求宽度。
     */
    fun thumb(
        server: String,
        itemId: String,
        tag: String?,
        maxWidth: Int = DEFAULT_MAX_WIDTH,
    ): String = build(server, itemId, "Thumb", tag, maxWidth)

    /**
     * 背景图，用于详情页大图与 Hero。
     *
     * @param server 服务器地址。
     * @param itemId 条目 id。
     * @param tag 图片版本号，可为空。
     * @param width 目标宽度，默认 1920。
     */
    fun backdrop(
        server: String,
        itemId: String,
        tag: String?,
        width: Int = 1920,
    ): String = build(server, itemId, "Backdrop", tag, width)

    /**
     * 透明底标题图（ClearLogo）。
     *
     * 不是每部影片都有：优先使用自身 `ImageTags["Logo"]`，继承图片则使用
     * `ParentLogoItemId` 与 `ParentLogoImageTag` 指定的祖先。没有可用图片时回落文本标题。
     *
     * @param server 服务器地址。
     * @param itemId 拥有 Logo 的条目或祖先 id。
     * @param tag 自身或祖先的图片版本号；兼容无版本号的请求时可为空。
     * @param maxHeight 目标高度，默认 240，供大屏显示使用。
     */
    fun logo(
        server: String,
        itemId: String,
        tag: String?,
        maxHeight: Int = 240,
    ): String {
        return imageUrlBuilder(server, itemId, "Logo")
            .setQueryParameter("maxHeight", maxHeight.toString())
            .apply { if (!tag.isNullOrBlank()) setQueryParameter("tag", tag) }
            .build().toString()
    }

    private fun build(server: String, itemId: String, type: String, tag: String?, maxWidth: Int): String =
        imageUrlBuilder(server, itemId, type)
            .setQueryParameter("maxWidth", maxWidth.toString())
            .apply { if (!tag.isNullOrBlank()) setQueryParameter("tag", tag) }
            .build().toString()

    private fun imageUrlBuilder(server: String, itemId: String, type: String): HttpUrl.Builder =
        requireNotNull(ServerAddress.resourceUrlBuilder(server, "Items", itemId, "Images", type))
}
