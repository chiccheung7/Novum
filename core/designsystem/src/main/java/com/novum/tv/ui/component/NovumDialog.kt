package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** 普通模态框共用一个安全区。居中容器直接放置限宽面板，避免全宽子容器把内容推到左侧。 */
@Composable
internal fun NovumDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissOnClickOutside: Boolean = true,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = dismissOnClickOutside),
    ) {
        Box(
            modifier = modifier.fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = 0.55f))
                .padding(horizontal = 24.dp, vertical = NovumDimens.SafeVertical),
            contentAlignment = Alignment.Center,
        ) {
            // 弹窗有独立窗口和焦点树。不要让页面的顶栏焦点或生命周期拦截选中行，
            // 也不要把弹窗的选项注册为顶栏向下进入页面的目标。
            CompositionLocalProvider(LocalNovumTabNavigation provides null) { content() }
        }
    }
}

/** width 会受父级安全区约束，窄屏下自动缩小。 */
internal fun Modifier.novumDialogPanel(width: Dp): Modifier =
    width(width).testTag("novum-dialog-panel").novumGlassPanel()

@Composable
internal fun NovumDialogTitle(title: String, modifier: Modifier = Modifier, prominent: Boolean = false) {
    Text(
        text = title,
        modifier = modifier.fillMaxWidth(),
        style = if (prominent) NovumType.DialogTitle else NovumType.Section,
        color = NovumPalette.Paper,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
