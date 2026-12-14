package com.novum.tv.ui.screen.player

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.component.NovumImage

/** 播放页保留左侧退出、右侧默认取消的遥控器操作。 */
@Composable
internal fun PlayerExitAlert(
    artworkUrl: String?,
    logoUrl: String?,
    onExit: () -> Unit,
    onCancel: () -> Unit,
) {
    val artwork = artworkUrl?.trim()?.takeIf(String::isNotEmpty)
    val logo = logoUrl?.trim()?.takeIf(String::isNotEmpty)
    var failedImages by remember(artwork, logo) { mutableStateOf(emptySet<String>()) }
    val imageUrl = listOfNotNull(artwork, logo).firstOrNull { it !in failedImages }
    NovumConfirmDialog(
        title = stringResource(R.string.player_exit_title),
        message = stringResource(R.string.player_exit_message),
        confirmText = stringResource(R.string.player_exit_confirm),
        cancelText = stringResource(R.string.action_cancel),
        onConfirm = onExit,
        onCancel = onCancel,
        modifier = Modifier.testTag("player-exit-alert").onPreviewKeyEvent { event ->
            if (event.key != Key.Back) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyUp) onCancel()
            true
        },
        scrimAlpha = 0.45f,
        confirmFirst = true,
    ) {
        if (imageUrl != null) {
            key(imageUrl) {
                NovumImage(
                    url = imageUrl,
                    contentDescription = null,
                    contentScale = if (imageUrl == artwork) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier.size(196.dp, 110.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .testTag(if (imageUrl == artwork) "player-exit-artwork" else "player-exit-logo"),
                    onLoadState = { if (!it) failedImages = failedImages + imageUrl },
                )
            }
        }
    }
}
