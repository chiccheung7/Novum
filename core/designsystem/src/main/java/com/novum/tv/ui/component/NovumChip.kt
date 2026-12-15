package com.novum.tv.ui.component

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
 * 选中用深银灰底，聚焦用白底黑字，按下用浅灰。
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
            contentColor = NovumPalette.ControlLabel,
            selectedContainerColor = NovumPalette.RowSelected,
            selectedContentColor = NovumPalette.Accent,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.ControlInk,
            focusedSelectedContainerColor = NovumPalette.Accent,
            focusedSelectedContentColor = NovumPalette.SelectedInk,
            pressedContainerColor = NovumPalette.PaperPressed,
            pressedContentColor = NovumPalette.ControlInk,
            pressedSelectedContainerColor = NovumPalette.PaperPressed,
            pressedSelectedContentColor = NovumPalette.ControlInk,
        ),
        scale = FilterChipDefaults.scale(focusedScale = 1f),
        border = FilterChipDefaults.border(
            border = Border.None,
            selectedBorder = Border.None,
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
