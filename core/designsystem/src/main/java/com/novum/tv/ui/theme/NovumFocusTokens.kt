package com.novum.tv.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** TV focus scale, outline and clearance. */
object NovumFocusTokens {

    /** 内容卡片聚焦缩放。 */
    const val CardScale = 1.05f

    /** 按钮聚焦缩放。 */
    const val ButtonScale = 1.06f
    const val CompactButtonScale = 1.05f
    const val WideButtonScale = 1.025f
    val OutlineWidth = 2.dp
    val OutlineInset = 3.dp
    val GlowElevation = 12.dp

    /**
     * 聚焦项的绘制层级。
     *
     * Lazy 行/网格按索引顺序绘制子项，不抬层时聚焦卡放大的边缘会被后一张卡盖住
     * 。zIndex 只在绘制期排序，不参与测量，不会引发抖动。
     */
    const val FocusZIndex = 1f

    /**
     * 按卡片最大边自动计算出血。
     *
     * @param cardMaxDimension 卡片的最大边（横卡取宽，竖卡取高）。
     * @param scale 聚焦缩放系数。
     */
    fun bleed(cardMaxDimension: Dp, scale: Float = CardScale): Dp =
        cardMaxDimension * ((scale - 1f) / 2f) + (OutlineInset + OutlineWidth / 2) * scale
}
