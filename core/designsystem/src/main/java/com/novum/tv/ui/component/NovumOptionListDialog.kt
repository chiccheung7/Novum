package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import com.novum.tv.core.designsystem.R
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

/**
 * 通用单选列表浮层（详情页版本选择 / 播放页选集换版本共用）：
 * 标题 + 若干 [NovumOptionRow] 行，初始焦点落当前生效项。
 *
 * 使用独立 `Dialog` 窗口，使焦点限制在浮层内。
 *
 * **长按呼出的收尾吞键**：遥控器长按 OK 呼出本层时，
 * 手指/按键**松开**那一下的 KeyUp 会落进刚挂上的首个聚焦行，被当成一次点击
 * 直接选中播放。传 [awaitKeyRelease] = true
 * 时本层先吞掉同一次按键的收尾（KeyUp 到达前不武装焦点、其间所有 OK 事件
 * 一律消费），armed 之后才把焦点交给当前项。
 *
 * @param title 浮层标题。
 * @param options 行文案（已由调用方拼好，含规格/集号等）。
 * @param selectedIndex 当前生效项下标（高亮 + 初始焦点）；null = 不高亮、焦点落首行。
 * @param awaitKeyRelease 长按呼出时传 true（见上方收尾吞键说明）。
 * @param onSelect 选中回调（携带下标）。
 * @param onDismiss 关闭回调。
 * @param width 列表宽度；短选项使用默认紧凑宽度，长规格列表可按语境显式加宽。
 * @param optionDetails 当前聚焦项可按右键或详情按钮展开；查看参数不触发选中回调。
 */
@Composable
fun NovumOptionListDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
    awaitKeyRelease: Boolean = false,
    width: Dp = OPTION_DIALOG_WIDTH,
    /** 可选详情按当前聚焦项展开；纯单选菜单不传，继续保持原布局。 */
    optionDetails: List<String?> = emptyList(),
    /** 可选的行尾说明，例如每季还剩多少集未看。 */
    optionValues: List<String?> = emptyList(),
) {
    val rowFocuses = remember(options.size) { List(options.size) { FocusRequester() } }
    val scope = rememberCoroutineScope()
    val focusIndex = selectedIndex?.takeIf { it in options.indices } ?: 0
    var focusedIndex by remember(options) { mutableIntStateOf(focusIndex) }
    var requestedFocusIndex by remember(options, selectedIndex) { mutableIntStateOf(focusIndex) }
    var detailsIndex by remember(options) { mutableStateOf<Int?>(null) }
    // 长按呼出：先不武装焦点，等「松手」那一下过去
    var armed by remember { mutableStateOf(!awaitKeyRelease) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        if (armed && options.isNotEmpty() && detailsIndex == null) {
            // 异步选项到达、选中项改变或长按松开后，目标挂载完成才抓焦。
            NovumInitialFocus(rowFocuses[requestedFocusIndex], key = requestedFocusIndex to options[requestedFocusIndex])
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = OPTION_DIALOG_SCRIM_ALPHA))
                // 收尾吞键：未武装时消费一切 OK 事件，见到 KeyUp（松手）才武装焦点
                .onPreviewKeyEvent { event ->
                    if (!armed && event.isOkKey()) {
                        if (event.type == KeyEventType.KeyUp) armed = true
                        true
                    } else if (armed && event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight &&
                        !optionDetails.getOrNull(focusedIndex).isNullOrBlank()
                    ) {
                        detailsIndex = focusedIndex
                        true
                    } else {
                        false
                    }
                }
                .padding(horizontal = 24.dp, vertical = NovumDimens.SafeVertical),
            contentAlignment = Alignment.Center,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .width(width)
                        // Keep the whole panel inside the dialog safe area. Without an
                        // explicit bound, a long season list can extend below the
                        // window even though its inner list is scrollable.
                        .heightIn(max = maxHeight)
                        .novumGlassPanel()
                        .padding(vertical = 12.dp),
                ) {
                Text(
                    text = title,
                    style = NovumType.Section,
                    color = NovumPalette.Paper,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(
                        horizontal = NovumDimens.OverlayPaddingHorizontal,
                        vertical = NovumDimens.OverlayPaddingVertical,
                    ),
                )
                // selectedIndex 为 null / 越界（持久化值不在选项里）时不高亮任何行，
                // 但初始焦点仍要落到首行——否则没有任何行持有索取器，遥控器按 OK 无处可去
                val scrollState = rememberScrollState()
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        // Reserve the title and details action before sizing the scrolling list.
                        // At the largest UI scale the window is only 450dp tall.
                        .weight(1f, fill = false)
                        .heightIn(max = OPTION_LIST_MAX_HEIGHT)
                        .drawWithContent {
                            drawContent()
                            if (scrollState.maxValue > 0) {
                                val trackHeight = size.height
                                val thumbHeight = (trackHeight * trackHeight / (trackHeight + scrollState.maxValue))
                                    .coerceAtLeast(24.dp.toPx()).coerceAtMost(trackHeight)
                                val barWidth = 3.dp.toPx()
                                val x = size.width - 5.dp.toPx()
                                val thumbY = (trackHeight - thumbHeight) * scrollState.value / scrollState.maxValue
                                drawRoundRect(
                                    NovumPalette.ScrollbarTrack, Offset(x, 0f), Size(barWidth, trackHeight),
                                    CornerRadius(barWidth / 2),
                                )
                                drawRoundRect(
                                    NovumPalette.ScrollbarThumb, Offset(x, thumbY), Size(barWidth, thumbHeight),
                                    CornerRadius(barWidth / 2),
                                )
                            }
                        }
                        .verticalScroll(scrollState)
                        .padding(vertical = 8.dp),
                ) {
                    options.forEachIndexed { index, option ->
                        val bringIntoView = remember { BringIntoViewRequester() }
                        NovumOptionRow(
                            text = option,
                            selected = index == selectedIndex,
                            value = optionValues.getOrNull(index),
                            textMaxLines = 2,
                            onClick = { onSelect(index) },
                            focusRequester = rowFocuses[index],
                            onFocused = { focused ->
                                if (focused) {
                                    focusedIndex = index
                                    // 详情操作显示后列表高度会改变，等下一帧再完整露出聚焦行。
                                    scope.launch {
                                        withFrameNanos { }
                                        if (focusedIndex == index) bringIntoView.bringIntoView()
                                    }
                                }
                            },
                            modifier = Modifier
                                .bringIntoViewRequester(bringIntoView)
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                        )
                    }
                }
                    if (!optionDetails.getOrNull(focusedIndex).isNullOrBlank()) {
                        NovumButton(
                            onClick = { detailsIndex = focusedIndex },
                            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(stringResource(R.string.version_details_action))
                        }
                    }
                }
            }
        }
    }
    detailsIndex?.let { index ->
        NovumScrollableInfoDialog(
            title = stringResource(R.string.version_details_title),
            text = optionDetails.getOrNull(index).orEmpty(),
            onDismiss = {
                requestedFocusIndex = index
                detailsIndex = null
            },
        )
    }
}

/** OK 键（遥控器确认）键码集合。 */
private fun KeyEvent.isOkKey(): Boolean =
    key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** 浮层遮罩（与用户菜单/确认框同一档）。 */
private const val OPTION_DIALOG_SCRIM_ALPHA = 0.55f

/** 单选项列表宽度；常规电视画布下不再占满信息区。 */
private val OPTION_DIALOG_WIDTH = 560.dp

/** 默认字号下约六行；更多选项在固定标题下滚动，选中行自动进入视口。 */
private val OPTION_LIST_MAX_HEIGHT = 348.dp
