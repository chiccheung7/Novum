package com.novum.tv.ui.component

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.core.designsystem.R

/** Use the horizontal master only at its intended size; narrow spaces keep the projector mark. */
@Composable
fun NovumBrandLockup(
    modifier: Modifier = Modifier,
    height: Dp = 28.dp,
) {
    BoxWithConstraints(modifier = modifier) {
        val artworkHeight = minOf(height, maxHeight)
        val lockupWidth = artworkHeight * LOCKUP_ASPECT
        if (maxWidth >= lockupWidth) {
            Image(
                painter = painterResource(R.drawable.novum_brand_lockup),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.size(lockupWidth, artworkHeight).testTag("novum-brand-lockup"),
                contentScale = ContentScale.Fit,
            )
        } else {
            NovumBrandMark(height = artworkHeight)
        }
    }
}

/** Exact projector paths from the shared master, cropped to their original 54 × 51 bounds. */
@Composable
fun NovumBrandMark(
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
) {
    BoxWithConstraints(modifier = modifier) {
        val artworkHeight = minOf(height, maxHeight, maxWidth / MARK_ASPECT)
        Image(
            painter = painterResource(R.drawable.novum_brand_mark),
            contentDescription = stringResource(R.string.app_name),
            modifier = Modifier.size(artworkHeight * MARK_ASPECT, artworkHeight).testTag("novum-brand-mark"),
            contentScale = ContentScale.Fit,
        )
    }
}

private const val LOCKUP_ASPECT = 489f / 130f
private const val MARK_ASPECT = 54f / 51f
