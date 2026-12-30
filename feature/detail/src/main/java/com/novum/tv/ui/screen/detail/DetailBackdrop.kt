package com.novum.tv.ui.screen.detail

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.ui.component.backdropRequestSize
import com.novum.tv.ui.theme.NovumPalette
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 标题、选集和演职员共用一张固定背景，滚动时只改变遮罩深度。 */
@Composable
internal fun DetailBackdrop(
    data: MediaDetail,
    episode: Episode?,
    listState: LazyListState,
    fullWidthText: Boolean,
    imageLoadEnabled: Boolean = true,
) {
    Box(Modifier.fillMaxSize()) {
        key(data.id) { DetailArtwork(data, episode, imageLoadEnabled) }
        Box(
            Modifier.fillMaxSize()
                .background(if (fullWidthText) COMPACT_MASK else TEXT_MASK)
                .background(BOTTOM_MASK)
                .drawBehind {
                    // 卡文延伸至屏幕右缘。首屏向上滚动约三分之一后，整张图退至卡片背后。
                    val progress = if (listState.firstVisibleItemIndex > 0) 1f else
                        (listState.firstVisibleItemScrollOffset / (size.height * .32f)).coerceIn(0f, 1f)
                    if (progress > 0f) drawRect(NovumPalette.InkElevated, alpha = .68f * progress)
                },
        )
    }
}

/** 新图就绪后才覆盖旧画面。快速左右切集会取消在途请求，不会把迟到的分集图盖回去。 */
@Composable
private fun DetailArtwork(data: MediaDetail, episode: Episode?, imageLoadEnabled: Boolean) {
    val context = LocalContext.current
    val size = backdropRequestSize(LocalWindowInfo.current.containerSize, LocalDensity.current)
    var failed by remember { mutableStateOf(emptySet<String>()) }
    val url = detailBackdropUrl(data, episode, failed)
    var current by remember { mutableStateOf<Painter?>(null) }
    var previous by remember { mutableStateOf<Painter?>(null) }
    var displayedRequest by remember { mutableStateOf<Pair<String?, IntSize>?>(null) }
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(context, size, url, imageLoadEnabled) {
        // Cancellation leaves the last displayed artwork intact while focus moves.
        if (!imageLoadEnabled) return@LaunchedEffect
        val requestKey = url to size
        if (displayedRequest == requestKey) return@LaunchedEffect
        val next = url?.let {
            val request = ImageRequest.Builder(context).data(it).size(size.width, size.height).build()
            val result = runCatchingSuspend { SingletonImageLoader.get(context).execute(request) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (result !is SuccessResult) {
                failed = failed + it
                return@LaunchedEffect
            }
            result.image.asPainter(context)
        }
        if (current == null && next == null) return@LaunchedEffect
        previous = current
        current = next
        displayedRequest = requestKey
    }
    // A navigation pause cancels decoding while an already displayed fade can finish.
    LaunchedEffect(current) {
        if (current == null && previous == null) return@LaunchedEffect
        opacity.snapTo(0f)
        opacity.animateTo(1f, tween(220))
        previous = null
    }
    previous?.let { art ->
        Image(art, null, Modifier.fillMaxSize().graphicsLayer {
            alpha = if (current == null) 1f - opacity.value else 1f
        }, contentScale = ContentScale.Crop)
    }
    current?.let { art ->
        Image(art, null, Modifier.fillMaxSize().testTag("detail-backdrop")
            .graphicsLayer { alpha = opacity.value }, contentScale = ContentScale.Crop)
    }
}

/** 分集截图优先，缺图时按剧集横图、作品背景、海报的顺序回退。 */
internal fun detailBackdropUrl(
    data: MediaDetail,
    episode: Episode?,
    failedUrls: Set<String> = emptySet(),
): String? = listOf(episode?.imageUrl, episode?.seriesWideUrl, data.backdropUrl, data.posterUrl)
    .firstOrNull { !it.isNullOrBlank() && it !in failedUrls }

/** 请求中、无图、所有候选图失败时仍能看到与主视觉一致的明暗方向。 */
internal val DETAIL_BACKGROUND = Brush.horizontalGradient(
    0f to NovumPalette.InkElevated,
    .4f to NovumPalette.Surface,
    1f to NovumPalette.SurfaceHigh,
)

private val TEXT_MASK = Brush.horizontalGradient(
    0f to NovumPalette.InkElevated.copy(alpha = .88f),
    .38f to NovumPalette.InkElevated.copy(alpha = .74f),
    .56f to NovumPalette.InkElevated.copy(alpha = .34f),
    .8f to NovumPalette.InkElevated.copy(alpha = .10f),
    1f to NovumPalette.InkElevated.copy(alpha = .04f),
)

private val COMPACT_MASK = Brush.horizontalGradient(
    listOf(NovumPalette.InkElevated.copy(alpha = .84f), NovumPalette.InkElevated.copy(alpha = .68f)),
)

private val BOTTOM_MASK = Brush.verticalGradient(
    0f to NovumPalette.InkElevated.copy(alpha = .18f),
    .38f to NovumPalette.InkElevated.copy(alpha = .04f),
    .66f to NovumPalette.InkElevated.copy(alpha = .38f),
    1f to NovumPalette.InkElevated.copy(alpha = .90f),
)
