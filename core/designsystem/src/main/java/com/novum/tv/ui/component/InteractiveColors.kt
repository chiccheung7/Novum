package com.novum.tv.ui.component

import androidx.compose.ui.graphics.Color
import com.novum.tv.ui.theme.NovumPalette

/**
 * 交互组件的三态文字配色，供芯片、选项行和抽屉 tab 共用。
 *
 * 聚焦使用 [NovumPalette.Ink]（白底黑字），选中未聚焦使用 [NovumPalette.Paper]，未选中使用 [NovumPalette.PaperMuted]。
 */
internal fun interactiveTextColor(focused: Boolean, selected: Boolean): Color = when {
    focused -> NovumPalette.Ink
    selected -> NovumPalette.Paper
    else -> NovumPalette.PaperMuted
}
