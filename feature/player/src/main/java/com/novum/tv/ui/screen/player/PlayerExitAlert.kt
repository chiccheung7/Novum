package com.novum.tv.ui.screen.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** Full-screen Alert template: artwork, centered message, then a centered action pair. */
@Composable
internal fun PlayerExitAlert(
    artworkUrl: String?,
    logoUrl: String?,
    onExit: () -> Unit,
    onCancel: () -> Unit,
) {
    val cancel = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    val artwork = artworkUrl?.trim()?.takeIf(String::isNotEmpty)
    val logo = logoUrl?.trim()?.takeIf(String::isNotEmpty)
    var failedImages by remember(artwork, logo) { mutableStateOf(emptySet<String>()) }
    val imageUrl = listOfNotNull(artwork, logo).firstOrNull { it !in failedImages }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(cancel)
        BoxWithConstraints(
            Modifier.fillMaxSize().background(NovumPalette.Ink)
                .onPreviewKeyEvent {
                    if (it.key != Key.Back) false else {
                        if (it.type == KeyEventType.KeyUp) onCancel()
                        true
                    }
                }
                .testTag("player-exit-alert").padding(horizontal = 48.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val fontScale = LocalDensity.current.fontScale
            val compact = maxHeight < 420.dp || fontScale > 1.3f
            val artworkFits = !(maxHeight < 420.dp && fontScale > 1.3f)
            val actionWidth = 96.dp * fontScale.coerceAtLeast(1f)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (imageUrl != null && artworkFits) {
                    key(imageUrl) {
                        NovumImage(
                            url = imageUrl,
                            contentDescription = null,
                            contentScale = if (imageUrl == artwork) ContentScale.Crop else ContentScale.Fit,
                            modifier = Modifier.size(196.dp, if (compact) 64.dp else 110.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .testTag(if (imageUrl == artwork) "player-exit-artwork" else "player-exit-logo"),
                            onLoadState = { if (!it) failedImages = failedImages + imageUrl },
                        )
                    }
                    Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
                }
                Text(
                    text = stringResource(R.string.player_exit_title),
                    style = if (compact) NovumType.Section else NovumType.Title,
                    color = NovumPalette.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.player_exit_message),
                    style = if (compact) NovumType.Caption else NovumType.Body,
                    color = NovumPalette.PaperMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(if (compact) 24.dp else 32.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NovumButton(
                        onClick = onExit,
                        modifier = Modifier.width(actionWidth)
                            .focusRequester(confirm).focusProperties { right = cancel },
                        centerContent = true,
                    ) {
                        Text(stringResource(R.string.player_exit_confirm), style = NovumType.ButtonLg)
                    }
                    NovumButton(
                        onClick = onCancel,
                        modifier = Modifier.width(actionWidth)
                            .focusRequester(cancel).focusProperties { left = confirm },
                        centerContent = true,
                    ) {
                        Text(stringResource(R.string.action_cancel), style = NovumType.ButtonLg)
                    }
                }
            }
        }
    }
}
