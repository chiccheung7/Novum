package com.novum.tv.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.novum.tv.core.result.runCatchingSuspend
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Shared full-screen artwork. A paused load retains the completed image and its running fade. */
@Composable
fun NovumBackdropImage(
    url: String?,
    modifier: Modifier = Modifier,
    imageLoadEnabled: Boolean = true,
    fadeMillis: Int = 300,
    onFailure: ((String) -> Unit)? = null,
    onSettled: ((String?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val size = backdropRequestSize(LocalWindowInfo.current.containerSize, LocalDensity.current)
    val failure by rememberUpdatedState(onFailure)
    val settled by rememberUpdatedState(onSettled)
    val requested by rememberUpdatedState(url to size)
    var current by remember { mutableStateOf<Painter?>(null) }
    var previous by remember { mutableStateOf<Painter?>(null) }
    var displayed by remember { mutableStateOf<Pair<String?, IntSize>?>(null) }
    var blended by remember { mutableStateOf<Pair<String?, IntSize>?>(null) }
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(context, size, url, imageLoadEnabled) {
        if (!imageLoadEnabled || displayed == (url to size)) return@LaunchedEffect
        settled?.invoke(null)
        val image = url?.let {
            val request = ImageRequest.Builder(context).data(it).size(size.width, size.height).build()
            val result = runCatchingSuspend { SingletonImageLoader.get(context).execute(request) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (result !is SuccessResult && failure != null) {
                failure?.invoke(it)
                return@LaunchedEffect
            }
            (result as? SuccessResult)?.image?.asPainter(context)
        }
        previous = current
        current = image
        blended = null
        displayed = url to size
    }
    // Loading and blending have separate lifetimes, so hiding a page only cancels pending decoding.
    LaunchedEffect(displayed) {
        val frame = displayed ?: return@LaunchedEffect
        if (current != null || previous != null) {
            opacity.snapTo(0f)
            opacity.animateTo(1f, tween(fadeMillis))
        }
        previous = null
        blended = frame
    }
    LaunchedEffect(requested, blended) {
        if (blended == requested) settled?.invoke(requested.first)
    }
    previous?.let { painter ->
        Image(painter, null, Modifier.fillMaxSize().graphicsLayer {
            alpha = if (current == null) 1f - opacity.value else 1f
        }, contentScale = ContentScale.Crop)
    }
    current?.let { painter ->
        Image(painter, null, modifier.fillMaxSize().graphicsLayer { alpha = opacity.value },
            contentScale = ContentScale.Crop)
    }
}
