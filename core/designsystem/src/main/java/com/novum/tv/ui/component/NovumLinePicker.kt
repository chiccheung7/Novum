package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * 线路选择界面：从服务端读取线路与延迟，选择后锁定媒体流域名；API 鉴权域不变。
 * 未锁定时选择「自动」，由测速选择延迟最低的可用线路。
 *
 * @param lines 按延迟升序排列的线路；null 表示加载中。
 * @param pinnedUrl 当前锁定线路；null/空表示未锁定。
 * @param onSelectLine 选中线路回调。
 * @param loading 是否加载中。
 * @param failed 是否加载失败。
 * @param onDismiss 关闭回调。
 */
@Composable
fun NovumLinePickerDialog(
    lines: List<LineOption>?,
    pinnedUrl: String?,
    onSelectLine: (LineOption?) -> Unit,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = LINE_PICKER_SCRIM_ALPHA))
                .padding(horizontal = 24.dp, vertical = NovumDimens.SafeVertical),
            contentAlignment = Alignment.Center,
        ) {
            NovumLinePickerPanel(
                lines = lines,
                pinnedUrl = pinnedUrl,
                onSelectLine = onSelectLine,
                loading = loading,
                failed = failed,
                onRetry = onRetry,
                onDismiss = onDismiss,
            )
        }
    }
}

/** 线路选择面板（弹窗内容层，单测直接驱动）；lines 为 null 表示加载中。 */
@Composable
fun NovumLinePickerPanel(
    lines: List<LineOption>?,
    pinnedUrl: String?,
    onSelectLine: (LineOption?) -> Unit,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val firstRowFocus = remember { FocusRequester() }
    val actionFocus = remember { FocusRequester() }
    val currentUrl = lines?.let { available ->
        pinnedUrl?.takeIf { pinned -> available.any { it.baseUrl == pinned } }
    }
    val automatic = pinnedUrl.isNullOrBlank()
    val lineFocuses = remember(lines) { lines.orEmpty().associate { it.baseUrl to FocusRequester() } }
    var focusedLineUrl by remember(lines) { mutableStateOf(currentUrl ?: lines?.firstOrNull()?.baseUrl) }
    var detailsLine by remember(lines) { mutableStateOf<LineOption?>(null) }
    var returnToLine by remember(lines) { mutableStateOf<String?>(null) }

    fun requester(url: String): FocusRequester? = if (url == currentUrl) firstRowFocus else lineFocuses[url]

    if (!loading && !failed) {
        // 数据到位并挂上目标行后抓焦；窗口尚未接受焦点时沿用统一重试。
        NovumInitialFocus(firstRowFocus, key = currentUrl)
    } else if (loading || failed) {
        // Loading/failed states used to contain only Text, leaving a TV dialog
        // without an initial focus target or a reachable recovery action.
        NovumInitialFocus(actionFocus, key = if (loading) "loading" else "failed")
    }
    returnToLine?.takeIf { detailsLine == null }?.let { url ->
        requester(url)?.let { NovumInitialFocus(it, key = url) }
    }
    Column(
        modifier = Modifier
            .widthIn(max = LINE_PICKER_PANEL_WIDTH)
            .fillMaxWidth()
            .novumGlassPanel()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text(
            text = stringResource(R.string.line_picker_title),
            style = NovumType.Section,
            color = NovumPalette.Paper,
            modifier = Modifier.padding(horizontal = 32.dp),
        )
        // Only the middle content scrolls; title and recovery/details actions keep
        // their padding even on the 800x450dp canvas used by the largest UI scale.
        NovumFocusScrollScope(focusMargin = 8.dp, deadZone = 0.dp) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = LINE_PICKER_LIST_MAX_HEIGHT)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // A stale pin can be cleared even when discovery is unavailable.
                LineRow(
                    title = stringResource(R.string.line_picker_automatic),
                    detail = "",
                    selected = automatic,
                    focusRequester = firstRowFocus.takeIf { !loading && !failed && currentUrl == null },
                    onClick = { onSelectLine(null) },
                )
                when {
                    loading -> Text(
                        text = stringResource(R.string.line_picker_loading),
                        style = NovumType.Body,
                        color = NovumPalette.PaperMuted,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 24.dp),
                    )
                    failed -> Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.line_picker_failed), style = NovumType.Body, color = NovumPalette.Paper)
                        Text(stringResource(R.string.line_picker_failed_hint), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                    }
                    else -> lines.orEmpty().forEach { line ->
                        LineRow(
                            title = line.displayName,
                            detail = line.detailText(),
                            selected = line.baseUrl == currentUrl,
                            focusRequester = requester(line.baseUrl),
                            onFocused = { focusedLineUrl = line.baseUrl },
                            onClick = { onSelectLine(line) },
                        )
                    }
                }
            }
        }
        when {
            loading -> NovumButton(onClick = onDismiss, modifier = Modifier.focusRequester(actionFocus)) {
                Text(stringResource(R.string.action_cancel))
            }
            failed -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                NovumButton(onClick = onRetry, modifier = Modifier.focusRequester(actionFocus)) {
                    Text(stringResource(R.string.state_retry))
                }
                NovumButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
            else -> lines?.firstOrNull { it.baseUrl == focusedLineUrl }?.let { line ->
                NovumButton(onClick = { returnToLine = null; detailsLine = line }) {
                    Text(stringResource(R.string.line_picker_details))
                }
            }
        }
    }
    detailsLine?.let { line ->
        NovumScrollableInfoDialog(
            title = stringResource(R.string.line_picker_details),
            text = "${line.displayName}\n\n${line.baseUrl}\n\n${line.detailText()}",
            onDismiss = { returnToLine = line.baseUrl; detailsLine = null },
        )
    }
}

@Composable
private fun LineOption.detailText(): String = when {
    cleartextNeedsConfirmation -> stringResource(R.string.line_picker_http_confirmation_needed)
    latencyMs == Long.MAX_VALUE -> stringResource(R.string.line_picker_unmeasured)
    else -> stringResource(R.string.line_api_latency, latencyMs)
}

/** 线路行沿用公共列表的选中底色、形状标记和白底焦点；名称为尾部状态让出空间。 */
@Composable
private fun LineRow(
    title: String,
    detail: String,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(focused) {
        if (focused) {
            // Initial focus can arrive before the scroll viewport's first placement.
            // Wait for its coordinates before asking it to reveal an offscreen line.
            withFrameNanos { }
            bringIntoView.bringIntoView()
        }
    }
    val rowLabel = if (selected) "$title（${stringResource(R.string.line_picker_current)}）" else title
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                },
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocused()
                }
            }
            .clip(NovumShapes.Card)
            .background(when {
                focused -> NovumPalette.Paper
                selected -> NovumPalette.RowSelected
                else -> Color.Transparent
            })
            .drawBehind {
                if (selected && !focused) {
                    val barWidth = 4.dp.toPx()
                    val inset = 12.dp.toPx()
                    drawRoundRect(
                        NovumPalette.Paper,
                        Offset(0f, inset),
                        Size(barWidth, size.height - inset * 2),
                        CornerRadius(barWidth / 2f),
                    )
                }
            }
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = rowLabel
                this[SemanticsProperties.Selected] = selected
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
    ) {
        Text(
            text = title,
            style = NovumType.Body,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = when {
                focused -> NovumPalette.Ink
                selected -> NovumPalette.Paper
                else -> NovumPalette.PaperMuted
            },
        )
        Text(
            text = detail,
            style = NovumType.Caption,
            color = if (focused) NovumPalette.Ink else NovumPalette.Accent,
            modifier = Modifier.widthIn(max = 184.dp),
            maxLines = 2,
            textAlign = TextAlign.End,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 线路选项（UI 层投影，domain 层 ServerLine 的展示子集）。 */
data class LineOption(
    val baseUrl: String,
    val displayName: String,
    val shortName: String,
    val latencyMs: Long,
    val cleartextNeedsConfirmation: Boolean = false,
)

/** 遮罩透明度（与 Profile 级弹层一致）。 */
private const val LINE_PICKER_SCRIM_ALPHA = 0.65f

/** 线路选择弹窗宽度。 */
private val LINE_PICKER_PANEL_WIDTH = 560.dp

/** Discovered lines can scroll without displacing the title or actions. */
private val LINE_PICKER_LIST_MAX_HEIGHT = 348.dp
