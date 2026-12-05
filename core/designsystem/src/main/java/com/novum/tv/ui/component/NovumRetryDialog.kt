package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

/** Shared TV error menu; its window owns focus and Back never reaches the page behind it. */
@Composable
fun NovumRetryDialog(
    title: String,
    message: String,
    onRetry: () -> Unit,
    onReturn: () -> Unit,
    retryEnabled: Boolean = true,
) {
    val retryRequester = remember { FocusRequester() }
    val returnRequester = remember { FocusRequester() }
    val messageRequester = remember { FocusRequester() }
    val messageScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val returnLive by rememberUpdatedState(onReturn)
    var returned by remember { mutableStateOf(false) }
    // Both key routing and Dialog dismissal can receive the same Back sequence.
    // The first return owns navigation, including held-key and platform callbacks.
    val returnOnce: () -> Unit = {
        if (!returned) {
            returned = true
            returnLive()
        }
    }
    val initialRequester = if (retryEnabled) retryRequester else returnRequester
    val scrollableMessage = messageScroll.maxValue > 0
    val panelWidth = 360.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

    Dialog(
        onDismissRequest = returnOnce,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(initialRequester, key = retryEnabled)
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = 0.78f))
                .padding(horizontal = 24.dp, vertical = 24.dp)
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.Back) false
                    else {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) returnOnce()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = panelWidth).fillMaxWidth()
                    .heightIn(max = maxHeight).novumGlassPanel()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = title,
                    style = NovumType.BodyStrong,
                    color = NovumPalette.Paper,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = message,
                    style = NovumType.Caption,
                    color = NovumPalette.PaperMuted,
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth()
                        .focusRequester(messageRequester)
                        .focusProperties {
                            left = messageRequester
                            right = messageRequester
                            up = messageRequester
                            down = initialRequester
                        }
                        .onPreviewKeyEvent { event ->
                            val direction = when (event.key) {
                                Key.DirectionUp -> -1
                                Key.DirectionDown -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                            val canScroll = if (direction < 0) messageScroll.canScrollBackward else messageScroll.canScrollForward
                            if (!canScroll) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown) {
                                scope.launch { messageScroll.scrollBy(direction * messageScroll.viewportSize * 0.8f) }
                            }
                            true
                        }
                        .focusable(enabled = scrollableMessage)
                        .verticalScroll(messageScroll),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    NovumButton(
                        onClick = { if (retryEnabled) onRetry() },
                        enabled = retryEnabled,
                        modifier = Modifier.weight(1f).focusRequester(retryRequester).focusProperties {
                            left = retryRequester
                            right = returnRequester
                            up = if (scrollableMessage) messageRequester else retryRequester
                            down = retryRequester
                        },
                        centerContent = true,
                    ) { Text(stringResource(R.string.retry_dialog_retry), style = NovumType.Button) }
                    NovumButton(
                        onClick = returnOnce,
                        modifier = Modifier.weight(1f).focusRequester(returnRequester).focusProperties {
                            left = if (retryEnabled) retryRequester else returnRequester
                            right = returnRequester
                            up = if (scrollableMessage) messageRequester else returnRequester
                            down = returnRequester
                        },
                        centerContent = true,
                    ) { Text(stringResource(R.string.retry_dialog_return), style = NovumType.Button) }
                }
            }
        }
    }
}
