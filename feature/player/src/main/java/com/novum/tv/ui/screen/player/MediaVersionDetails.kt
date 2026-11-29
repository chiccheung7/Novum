package com.novum.tv.ui.screen.player

import androidx.compose.runtime.Composable
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.ui.component.versionDetailsText

@Composable
internal fun MediaVersionOption.detailsText(): String = versionDetailsText(
    label, resolution, dynamicRange, bitrate, width, height, codec, container, frameRate,
    sizeBytes, durationMs, bitDepth, audioDetails, subtitleDetails,
)
