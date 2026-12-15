package com.novum.tv.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import android.util.Log
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.request.ImageRequest
import com.novum.tv.core.log.LogRedaction

/**
 * 统一的网络图片组件。
 *
 * 网络加载成功后淡入 500ms；内存与磁盘缓存命中直接显示，避免滚动返回时闪烁。
 *
 * 动画值在 `graphicsLayer` 的绘制回调里读，避免淡入过程每帧重组卡片
 * （与焦点动效同一个坑，见 `FocusEffect`）。
 *
 * 加载中与加载失败时本组件不可见（alpha 停在 0）——由调用方分层：底层恒画
 * [PosterArtwork] 占位（见 NovumCard / 分集缩略图），占位与失败回退由同一
 * 分层机制承载，本组件无需 error 分支。
 *
 * @param url 图片地址；为空时不渲染任何内容，由外层负责占位。
 * @param contentDescription 无障碍描述。
 * @param contentScale 缩放方式。
 * @param alignment 裁切对齐（Crop 时有效）。默认居中；构图主体在上部的
 *   海报源传 [Alignment.TopCenter]——显示图顶部才符合直观逻辑
 *   使构图主体位于视口上方。
 * @param requestSize 显式解码尺寸（像素）。默认 null = 按布局约束解码；
 *   与 `ImageRequest.size()` **预取**配对时必须传——Coil 的缓存 key 含解码
 *   尺寸，两边必须保持一致。
 * @param onLoadState 加载结果回调：true = 成功显示，false = 失败。供调用方
 *   在图片盖上来之后收起自己的占位内容（如 [NovumAvatar] 的首字）。
 * @param onSettled 图片淡入结束或加载失败时调用，供需要完整可见时长的轮播使用。
 */
@Composable
fun NovumImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    requestSize: IntSize? = null,
    onLoadState: ((Boolean) -> Unit)? = null,
    onSettled: ((Boolean) -> Unit)? = null,
) {
    if (url.isNullOrBlank()) return
    var loaded by remember(url, requestSize) { mutableStateOf(false) }
    var fromCache by remember(url, requestSize) { mutableStateOf(false) }
    val alpha = remember(url, requestSize) { Animatable(0f) }
    LaunchedEffect(url, requestSize, loaded) {
        if (loaded) {
            if (fromCache) {
                alpha.snapTo(1f)
            } else {
                alpha.animateTo(1f, animationSpec = tween(durationMillis = IMAGE_FADE_MS))
            }
            onSettled?.invoke(true)
        }
    }
    val context = LocalContext.current
    Box(modifier = modifier) {
        AsyncImage(
            model = remember(url, requestSize) {
                if (requestSize != null) {
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(requestSize.width, requestSize.height)
                        .build()
                } else {
                    url
                }
            },
            contentDescription = contentDescription,
            contentScale = contentScale,
            alignment = alignment,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { this.alpha = alpha.value },
            onSuccess = { value ->
                fromCache = value.result.dataSource != DataSource.NETWORK
                loaded = true
                onLoadState?.invoke(true)
            },
            onError = { value ->
                Log.e("NovumImage", LogRedaction.redact("load error: $url -> ${value.result.throwable}"))
                onLoadState?.invoke(false)
                onSettled?.invoke(false)
            },
        )
    }
}

/** 网络图片淡入时长。 */
private const val IMAGE_FADE_MS = 500

/**
 * 全屏背景图的统一解码尺寸。
 *
 * Coil 的缓存 key 含解码尺寸：首页 Hero 预取、首页背景、详情页背景必须共用
 * 同一函数，才能命中同一份内存/磁盘缓存。否则详情页按布局全尺寸解码，
 * 与首页预取尺寸不同 → 每次进详情都要重新解码大图，翻页重组时反复加载。
 *
 * 尺寸取窗口宽度的 2/3、高度的 2/3 × 5/4（适配背景扩展比例）。
 */
fun backdropRequestSize(windowSize: IntSize, density: Density): IntSize = with(density) {
    IntSize(
        width = (windowSize.width * 2 / 3).coerceAtLeast(1),
        height = (windowSize.height * 2 / 3 * 5 / 4).coerceAtLeast(1),
    )
}
