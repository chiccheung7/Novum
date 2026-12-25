package com.novum.tv.ui.component

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

/** 固定标题与关闭按钮，正文独立滚动；遥控上下翻页、Back 关闭。 */
@Composable
fun NovumScrollableInfoDialog(title: String, text: String, onDismiss: () -> Unit) {
    val closeFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    NovumDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val direction = when {
                event.key == Key.DirectionDown && scroll.canScrollForward -> 1
                event.key == Key.DirectionUp && scroll.canScrollBackward -> -1
                else -> return@onPreviewKeyEvent false
            }
            scope.launch { scroll.animateScrollBy(scroll.viewportSize * 0.8f * direction) }
            true
        },
    ) {
        NovumInitialFocus(closeFocus)
        Column(
            modifier = Modifier.novumDialogPanel(720.dp)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            NovumDialogTitle(title)
            Text(
                text = text,
                style = NovumType.Body,
                color = NovumPalette.Paper,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 348.dp)
                    .fillMaxWidth()
                    .drawWithContent {
                        drawContent()
                        if (scroll.maxValue > 0) {
                            val height = size.height
                            val thumb = (height * height / (height + scroll.maxValue))
                                .coerceIn(24.dp.toPx().coerceAtMost(height), height)
                            val width = 3.dp.toPx()
                            val x = size.width - width
                            val y = (height - thumb) * scroll.value / scroll.maxValue
                            drawRoundRect(NovumPalette.ScrollbarTrack, Offset(x, 0f), Size(width, height), CornerRadius(width / 2))
                            drawRoundRect(NovumPalette.ScrollbarThumb, Offset(x, y), Size(width, thumb), CornerRadius(width / 2))
                        }
                    }
                    .verticalScroll(scroll)
                    .padding(end = 12.dp),
            )
            NovumButton(onClick = onDismiss, modifier = Modifier.focusRequester(closeFocus).align(Alignment.End)) {
                Text(stringResource(R.string.info_dialog_close))
            }
        }
    }
}
