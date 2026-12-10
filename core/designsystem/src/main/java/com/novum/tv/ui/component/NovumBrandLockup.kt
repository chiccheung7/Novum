package com.novum.tv.ui.component

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.core.designsystem.R

/** The Novum projector mark and outlined wordmark, taken together from the shared brand master. */
@Composable
fun NovumBrandLockup(
    modifier: Modifier = Modifier,
    height: Dp = 28.dp,
) {
    Image(
        painter = painterResource(R.drawable.novum_brand_lockup),
        contentDescription = stringResource(R.string.app_name),
        modifier = modifier.height(height).aspectRatio(489f / 130f),
        contentScale = ContentScale.Fit,
    )
}
