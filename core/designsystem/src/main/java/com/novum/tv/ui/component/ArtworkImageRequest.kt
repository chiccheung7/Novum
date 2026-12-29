package com.novum.tv.ui.component

import android.content.Context
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale

/** Keep prefetch and display decoding compatible, including nonstandard artwork aspect ratios. */
fun artworkImageRequest(
    context: Context,
    url: String,
    size: IntSize?,
    contentScale: ContentScale = ContentScale.Crop,
    precision: Precision = Precision.INEXACT,
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .apply { if (size != null) size(size.width, size.height) }
    .scale(if (contentScale == ContentScale.Fit || contentScale == ContentScale.Inside) Scale.FIT else Scale.FILL)
    .precision(precision)
    .build()
