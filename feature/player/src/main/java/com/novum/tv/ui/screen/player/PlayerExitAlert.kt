package com.novum.tv.ui.screen.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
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
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Playback exit confirmation in a bottom-anchored overlay. Exit stays left and cancel right. */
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
    val exitRequester = remember { FocusRequester() }
    val cancelRequester = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(cancelRequester)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = 0.45f))
                .testTag("player-exit-alert")
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.Back) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyUp) onCancel()
                    true
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            val showArtwork = imageUrl != null && maxWidth >= 720.dp && maxHeight >= 380.dp
            val horizontalInset = if (maxWidth < 720.dp) 24.dp else NovumDimens.SafeHorizontal
            val stacked = maxWidth < 720.dp || maxHeight < 380.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .novumGlassPanel(
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .testTag("player-exit-panel")
                    .padding(horizontal = horizontalInset, vertical = if (stacked) 24.dp else 28.dp),
                verticalArrangement = Arrangement.spacedBy(if (stacked) 20.dp else 0.dp),
            ) {
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (showArtwork) {
                            val source = requireNotNull(imageUrl)
                            ExitArtwork(source, artwork, logo) { failedImages += source }
                        }
                        ExitCopy()
                    }
                    ExitActions(
                        modifier = Modifier.align(Alignment.End),
                        exitRequester = exitRequester,
                        cancelRequester = cancelRequester,
                        onExit = onExit,
                        onCancel = onCancel,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showArtwork) {
                            val source = requireNotNull(imageUrl)
                            ExitArtwork(source, artwork, logo) { failedImages += source }
                        }
                        ExitCopy(modifier = Modifier.weight(1f))
                        ExitActions(
                            exitRequester = exitRequester,
                            cancelRequester = cancelRequester,
                            onExit = onExit,
                            onCancel = onCancel,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExitArtwork(
    imageUrl: String,
    artwork: String?,
    logo: String?,
    onLoadFailed: () -> Unit,
) {
    key(imageUrl) {
        NovumImage(
            url = imageUrl,
            contentDescription = null,
            contentScale = if (imageUrl == artwork) ContentScale.Crop else ContentScale.Fit,
            modifier = Modifier.size(196.dp, 110.dp)
                .clip(NovumShapes.Card)
                .testTag(if (imageUrl == artwork) "player-exit-artwork" else "player-exit-logo"),
            onLoadState = { if (!it) onLoadFailed() },
        )
    }
}

@Composable
private fun ExitCopy(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.player_exit_title),
            style = NovumType.DialogTitle,
            color = NovumPalette.Paper,
        )
        Text(
            text = stringResource(R.string.player_exit_message),
            style = NovumType.Body,
            color = NovumPalette.PaperMuted,
        )
    }
}

@Composable
private fun ExitActions(
    modifier: Modifier = Modifier,
    exitRequester: FocusRequester,
    cancelRequester: FocusRequester,
    onExit: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = modifier.widthIn(max = 440.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NovumButton(
            onClick = onExit,
            modifier = Modifier
                .heightIn(min = 52.dp)
                .weight(1f)
                .focusRequester(exitRequester)
                .focusProperties { end = cancelRequester },
            centerContent = true,
            primary = true,
        ) {
            Text(
                text = stringResource(R.string.player_exit_confirm),
                style = NovumType.ButtonLg,
                textAlign = TextAlign.Center,
            )
        }
        NovumButton(
            onClick = onCancel,
            modifier = Modifier
                .heightIn(min = 52.dp)
                .weight(1f)
                .focusRequester(cancelRequester)
                .focusProperties { start = exitRequester },
            centerContent = true,
        ) {
            Text(
                text = stringResource(R.string.action_cancel),
                style = NovumType.ButtonLg,
                textAlign = TextAlign.Center,
            )
        }
    }
}
