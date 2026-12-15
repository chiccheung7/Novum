package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.tv.material3.Icon
import com.novum.tv.ui.icon.NovumIcons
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
 * 未锁定时标记自动算法实际选中的线路；移动焦点不会锁定或切换线路。
 *
 * @param lines 按延迟升序排列的线路；null 表示加载中。
 * @param pinnedUrl 当前锁定线路；null/空表示未锁定。
 * @param currentUrl 自动算法实际选中的线路；手动锁定时优先显示锁定线路。
 * @param onSelectLine 选中线路回调。
 * @param loading 是否加载中。
 * @param failed 是否加载失败。
 * @param followLabel 可选的默认线路入口。选中时回调 null，保留播放线路自身的选择。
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
    currentUrl: String? = null,
    followLabel: String? = null,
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
                currentUrl = currentUrl,
                followLabel = followLabel,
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
    currentUrl: String? = null,
    followLabel: String? = null,
    onDismiss: () -> Unit = {},
) {
    val displayLines = lines?.mapIndexed { index, line ->
        if (line.displayName.isBlank()) {
            line.copy(displayName = stringResource(R.string.line_picker_unnamed, index + 1))
        } else line
    }
    val firstRowFocus = remember { FocusRequester() }
    val actionFocus = remember { FocusRequester() }
    val selectedUrl = lines?.let { available ->
        available.firstOrNull { it.baseUrl == pinnedUrl }?.baseUrl
            ?: available.firstOrNull { it.baseUrl == currentUrl }?.baseUrl
    }
    val initialFocusUrl = if (followLabel != null) selectedUrl else selectedUrl
        ?: lines?.firstOrNull { !it.cleartextNeedsConfirmation }?.baseUrl ?: lines?.firstOrNull()?.baseUrl
    val unavailable = failed || (!loading && lines.isNullOrEmpty())
    val lineFocuses = remember(lines) { lines.orEmpty().associate { it.baseUrl to FocusRequester() } }
    var focusedLineUrl by remember(lines) { mutableStateOf(initialFocusUrl) }
    var detailsLine by remember(lines) { mutableStateOf<LineOption?>(null) }
    var returnToLine by remember(lines) { mutableStateOf<String?>(null) }

    fun requester(url: String): FocusRequester? = if (url == initialFocusUrl) firstRowFocus else lineFocuses[url]

    if (!loading && !unavailable) {
        // 数据到位并挂上目标行后抓焦；窗口尚未接受焦点时沿用统一重试。
        NovumInitialFocus(firstRowFocus, key = initialFocusUrl)
    } else {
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
        if (!loading && !unavailable && displayLines.orEmpty().isNotEmpty() &&
            displayLines.orEmpty().all { it.latencyMs == Long.MAX_VALUE }
        ) {
            Text(
                text = stringResource(R.string.line_picker_latency_unavailable_hint),
                style = NovumType.Caption,
                color = NovumPalette.PaperMuted,
                modifier = Modifier.padding(horizontal = 32.dp),
                textAlign = TextAlign.Center,
            )
        }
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
                when {
                    loading -> Text(
                        text = stringResource(R.string.line_picker_loading),
                        style = NovumType.Body,
                        color = NovumPalette.PaperMuted,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 24.dp),
                    )
                    unavailable -> Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.line_picker_failed), style = NovumType.Body, color = NovumPalette.Paper)
                        if (followLabel == null) {
                            Text(stringResource(R.string.line_picker_failed_hint), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                        }
                    }
                }
                if (!loading && followLabel != null) {
                    LineRow(
                        title = followLabel,
                        detail = "",
                        selected = pinnedUrl == null,
                        focusRequester = firstRowFocus.takeIf { initialFocusUrl == null && !unavailable },
                        onFocused = { focusedLineUrl = null },
                        onClick = { onSelectLine(null) },
                    )
                }
                if (!loading && !unavailable) {
                    displayLines.orEmpty().forEach { line ->
                        LineRow(
                            title = line.displayName,
                            detail = line.detailText(),
                            selected = line.baseUrl == selectedUrl,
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
            unavailable -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                NovumButton(onClick = onRetry, modifier = Modifier.focusRequester(actionFocus)) {
                    Text(stringResource(R.string.state_retry))
                }
                NovumButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
            else -> displayLines?.firstOrNull { it.baseUrl == focusedLineUrl }?.let { line ->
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
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val content = NovumPalette.controlContent(focused, pressed, selected)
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
            .novumControlSurface(NovumShapes.Card, focused, pressed, selected)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = rowLabel
                this[SemanticsProperties.Selected] = selected
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NovumDimens.Gutter),
    ) {
        if (selected) Icon(NovumIcons.Check, null, Modifier.size(20.dp), tint = content)
        Text(
            text = title,
            style = NovumType.Body,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = content,
        )
        if (detail.isNotBlank()) Text(
            text = detail,
            style = NovumType.Caption,
            color = content,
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
