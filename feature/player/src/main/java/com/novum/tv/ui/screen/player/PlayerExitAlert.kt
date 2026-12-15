package com.novum.tv.ui.screen.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    title: String = "",
    episodeTitle: String? = null,
) {
    val artwork = artworkUrl?.trim()?.takeIf(String::isNotEmpty)
    val logo = logoUrl?.trim()?.takeIf(String::isNotEmpty)
    val mediaTitle = remember(title, episodeTitle) { exitMediaTitle(title, episodeTitle) }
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
            val compact = maxHeight < 380.dp
            val largeText = LocalDensity.current.fontScale > 1.3f
            val horizontalInset = if (maxWidth < 720.dp) 24.dp else NovumDimens.SafeHorizontal
            // 以原始图片地址决定布局，海报异步失败时不重建操作行或丢失已移动的焦点。
            val hasArtwork = artwork != null || logo != null
            val stacked = compact || largeText || maxWidth < (if (hasArtwork) 960.dp else 800.dp)
            val compactArtwork = compact || maxWidth < 720.dp
            val visibleImage = imageUrl.takeIf { maxWidth >= 560.dp }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .novumGlassPanel(
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .testTag("player-exit-panel")
                    .padding(horizontal = horizontalInset, vertical = if (compact) 12.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visibleImage != null) {
                        ExitArtwork(visibleImage, artwork, compact = compactArtwork) {
                            failedImages += visibleImage
                        }
                    }
                    ExitCopy(mediaTitle, compact || largeText, Modifier.weight(1f))
                    if (!stacked) {
                        ExitActions(
                            modifier = Modifier.widthIn(max = if (hasArtwork) 320.dp else 440.dp),
                            exitRequester = exitRequester,
                            cancelRequester = cancelRequester,
                            onExit = onExit,
                            onCancel = onCancel,
                        )
                    }
                }
                if (stacked) {
                    ExitActions(
                        modifier = Modifier.align(Alignment.End),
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

@Composable
private fun ExitArtwork(
    imageUrl: String,
    artwork: String?,
    compact: Boolean,
    onLoadFailed: () -> Unit,
) {
    key(imageUrl) {
        NovumImage(
            url = imageUrl,
            contentDescription = null,
            contentScale = if (imageUrl == artwork) ContentScale.Crop else ContentScale.Fit,
            modifier = (if (compact) Modifier.size(128.dp, 72.dp) else Modifier.size(196.dp, 110.dp))
                .clip(NovumShapes.Card)
                .testTag(if (imageUrl == artwork) "player-exit-artwork" else "player-exit-logo"),
            onLoadState = { if (!it) onLoadFailed() },
        )
    }
}

/** 剧级信息未到时，title 可能就是集名。季集号由播放器提供，这里不重新推算。 */
internal fun exitMediaTitle(title: String, episodeTitle: String?): String? {
    val name = title.trim()
    val episode = episodeTitle?.trim().orEmpty()
    if (name.isEmpty()) return episode.ifEmpty { null }
    if (episode.isEmpty() || name.equals(episode, ignoreCase = true)) return name
    val code = episode.substringBefore(" · ")
    if (!EPISODE_CODE.matches(code)) return name
    if (stripEpisodePrefix(name).equals(stripEpisodePrefix(episode), ignoreCase = true)) return episode
    return if (name.contains(code, ignoreCase = true)) name else "$name · $code"
}

private val EPISODE_CODE = Regex("S[0-9]+E[0-9]+", RegexOption.IGNORE_CASE)

@Composable
private fun ExitCopy(mediaTitle: String?, compact: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
        Text(
            text = stringResource(R.string.player_exit_title),
            style = if (compact) NovumType.Section else NovumType.DialogTitle,
            color = NovumPalette.Paper,
        )
        if (mediaTitle != null) {
            Text(
                text = mediaTitle,
                style = NovumType.BodyStrong,
                color = NovumPalette.Paper,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("player-exit-media-title"),
            )
        }
        Text(
            text = stringResource(R.string.player_exit_message),
            style = if (compact) NovumType.Synopsis else NovumType.Body,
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
