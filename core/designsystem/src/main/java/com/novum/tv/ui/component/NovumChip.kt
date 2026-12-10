package com.novum.tv.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/**
 * 单选芯片：供筛选/排序条与播放器设置抽屉 tab 共用。
 *
 * 未选中 = 玻璃黑底 + 灰字；选中未聚焦 = **淡白底 + Paper 字**（不再画底部短线：
 * 短线和底色叠在一起反而显脏，底色本身已经足够区分）；聚焦时白底黑字。
 * 由官方 TV FilterChip 提供聚焦、点击和选中语义；Pill 形状与配色由主题参数提供。
 * 不缩放，焦点反馈由底色表达。
 *
 * 最小高度 [CHIP_MIN_HEIGHT]（40dp）：保持焦点目标清楚，同时适配 960×540 画布。
 *
 * @param label 芯片文案。
 * @param selected 是否选中。
 * @param onClick 点击回调。
 * @param focusRequester 焦点索取器。
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun NovumChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val outline = Border(BorderStroke(1.dp, NovumPalette.ControlOutline), shape = NovumShapes.Pill)
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier
            .heightIn(min = CHIP_MIN_HEIGHT)
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                },
            ),
        shape = FilterChipDefaults.shape(shape = NovumShapes.Pill),
        colors = FilterChipDefaults.colors(
            containerColor = NovumPalette.Glass,
            contentColor = NovumPalette.PaperMuted,
            selectedContainerColor = NovumPalette.RowSelected,
            selectedContentColor = NovumPalette.Paper,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.Ink,
            focusedSelectedContainerColor = NovumPalette.Paper,
            focusedSelectedContentColor = NovumPalette.Ink,
            pressedContainerColor = NovumPalette.Paper,
            pressedContentColor = NovumPalette.Ink,
            pressedSelectedContainerColor = NovumPalette.Paper,
            pressedSelectedContentColor = NovumPalette.Ink,
        ),
        scale = FilterChipDefaults.scale(focusedScale = 1f),
        border = FilterChipDefaults.border(
            border = outline,
            selectedBorder = outline,
            focusedBorder = Border.None,
            focusedSelectedBorder = Border.None,
        ),
    ) {
        Text(
            text = label,
            style = NovumType.Body,
            maxLines = 1,
        )
    }
}

/** 芯片最小高度：低于此值在 10ft 距离上焦点目标过小。 */
private val CHIP_MIN_HEIGHT = 40.dp
