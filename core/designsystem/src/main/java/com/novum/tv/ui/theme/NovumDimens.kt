package com.novum.tv.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 960×540dp TV 画布的共享尺寸。背景全出血，内容统一落在 58dp 安全线上。 */
object NovumDimens {
    val SafeHorizontal = 58.dp
    val SafeVertical = 24.dp
    // Global navigation sits above the 40dp filters used within a page.
    val TopBarHeight = 48.dp
    val Gutter = 10.dp
    val RowGap = 32.dp
    val TitleToRow = 12.dp
    val TextBlockGap = 12.dp
    val OverlayPaddingHorizontal = 20.dp
    val OverlayPaddingVertical = 12.dp
    val SectionGap = 30.dp
    val CardWidth = 228.dp
    val PosterCardWidth = 135.dp
    val CardImageToTextGap = 8.dp
    const val FocusScale = NovumFocusTokens.ButtonScale
    val CardGap = 16.dp
    val FocusBleed = 12.dp

    /** 图下文字预算：卡名一行 + 元信息一行，或两行简介。 */
    fun CardTextBlockMaxHeight(subtitleLines: Int): Dp = when (subtitleLines) {
        1 -> 46.dp
        else -> 66.dp
    }

    const val FocusAnimationMs = 150
    val ButtonHeight = 44.dp
    val ButtonWidth = 160.dp
    val ActionButtonWidth = 120.dp
}
