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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

/**
 * 通用确认框：使用 Dialog 独立窗口，焦点自然限制在框内。
 * 默认焦点落在取消按钮，降低误触破坏性操作的风险。
 *
 * @param title 标题。
 * @param message 说明文案，讲清后果与替代方案。
 * @param confirmText 确认按钮文案。
 * @param cancelText 取消按钮文案。
 * @param onConfirm 确认回调。
 * @param onCancel 取消回调。
 * @param confirmFirst 播放页沿用左侧退出、右侧取消的遥控器顺序。
 * @param artwork 可选的顶部图片，空间不足时优先保留文字和操作。
 */
@Composable
fun NovumConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    cancelText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    scrimAlpha: Float = SCRIM_ALPHA,
    confirmFirst: Boolean = false,
    artwork: (@Composable () -> Unit)? = null,
) {
    val firstRequester = remember { FocusRequester() }
    val secondRequester = remember { FocusRequester() }
    val cancelRequester = if (confirmFirst) secondRequester else firstRequester
    val messageRequester = remember { FocusRequester() }
    val messageScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var messageFocused by remember { mutableStateOf(false) }
    val scrollableMessage = messageScroll.maxValue > 0
    val fontScale = LocalDensity.current.fontScale
    val actionWidth = 172.dp * fontScale.coerceIn(1f, 1.35f)

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(cancelRequester)
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = scrimAlpha))
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val compact = maxHeight < 360.dp
            val narrow = maxWidth < 440.dp
            Column(
                modifier = Modifier
                    .widthIn(max = DIALOG_WIDTH)
                    .fillMaxWidth()
                    .heightIn(max = DIALOG_MAX_HEIGHT)
                    .novumGlassPanel(RoundedCornerShape(20.dp))
                    .padding(horizontal = if (narrow) 30.dp else 36.dp, vertical = if (compact) 12.dp else 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 18.dp),
            ) {
                if (!compact && (fontScale <= 1.3f || (!narrow && this@BoxWithConstraints.maxHeight >= 480.dp))) {
                    artwork?.invoke()
                }
                Text(
                    text = title,
                    style = NovumType.DialogTitle,
                    color = NovumPalette.Paper,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = message,
                    style = NovumType.Body,
                    color = NovumPalette.PaperMuted,
                    textAlign = if ('\n' in message) TextAlign.Start else TextAlign.Center,
                    // Measure the title/actions first. Only the body may shrink or scroll,
                    // so long notes and large text never push the actions off screen.
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            if (messageScroll.maxValue > 0) {
                                val thumbHeight = (size.height * size.height / (size.height + messageScroll.maxValue))
                                    .coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height)
                                val barWidth = 3.dp.toPx()
                                val x = size.width - barWidth
                                val thumbY = (size.height - thumbHeight) * messageScroll.value / messageScroll.maxValue
                                drawRoundRect(
                                    NovumPalette.ScrollbarTrack, Offset(x, 0f), Size(barWidth, size.height),
                                    CornerRadius(barWidth / 2),
                                )
                                drawRoundRect(
                                    if (messageFocused) NovumPalette.Paper else NovumPalette.ScrollbarThumb,
                                    Offset(x, thumbY), Size(barWidth, thumbHeight),
                                    CornerRadius(barWidth / 2),
                                )
                            }
                        }
                        .focusRequester(messageRequester)
                        .onFocusChanged { messageFocused = it.isFocused }
                        .focusProperties { down = cancelRequester }
                        .onPreviewKeyEvent { event ->
                            val direction = when (event.key) {
                                Key.DirectionUp -> -1
                                Key.DirectionDown -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                            val canScroll = if (direction < 0) {
                                messageScroll.canScrollBackward
                            } else {
                                messageScroll.canScrollForward
                            }
                            if (!canScroll) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown) {
                                // Keep a little overlap between pages for remote reading.
                                scope.launch { messageScroll.scrollBy(direction * messageScroll.viewportSize * 0.8f) }
                            }
                            true
                        }
                        .focusable(enabled = scrollableMessage)
                        .verticalScroll(messageScroll)
                        .padding(horizontal = 12.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (compact) 0.dp else 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NovumButton(
                        onClick = if (confirmFirst) onConfirm else onCancel,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = actionWidth)
                            .heightIn(min = 52.dp)
                            .focusRequester(firstRequester)
                            .focusProperties {
                                end = secondRequester
                                up = if (scrollableMessage) messageRequester else FocusRequester.Default
                            },
                        centerContent = true,
                    ) {
                        Text(if (confirmFirst) confirmText else cancelText, style = NovumType.ButtonLg, textAlign = TextAlign.Center)
                    }
                    NovumButton(
                        onClick = if (confirmFirst) onCancel else onConfirm,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = actionWidth)
                            .heightIn(min = 52.dp)
                            .focusRequester(secondRequester)
                            .focusProperties {
                                start = firstRequester
                                up = if (scrollableMessage) messageRequester else FocusRequester.Default
                            },
                        centerContent = true,
                    ) {
                        Text(if (confirmFirst) cancelText else confirmText, style = NovumType.ButtonLg, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** 遮罩不透明度：压暗背景但保留画面轮廓，避免"跳转到另一个页面"的错觉。 */
private const val SCRIM_ALPHA = 0.78f

/** 对话框宽度（dp）。 */
private val DIALOG_WIDTH = 660.dp

/** Includes the fixed title/actions; the parent still clamps this on shorter windows. */
private val DIALOG_MAX_HEIGHT = 560.dp
