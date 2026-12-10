package com.novum.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import kotlin.math.min

/** 官方 TV 设计画布。1080p 以两倍像素、4K 以四倍像素展示同一套布局。 */
internal const val TV_BASE_WIDTH_DP = 960f
internal const val TV_BASE_HEIGHT_DP = 540f

/** 兼容既有的界面大小偏好；标准档 1f 始终对应 960×540dp。 */
internal const val MIN_UI_SCALE = 0.7f
internal const val MAX_UI_SCALE = 1.6f

/**
 * 按真实窗口尺寸归一化到 960×540dp，保留系统文字缩放。
 * 非 16:9 窗口按较小缩放比适配，多出的方向增加可用空间，不拉伸内容。
 * 用户界面大小在此基础上整体调整，不依赖设备厂商上报的逻辑画布大小。
 */
internal fun normalizeTvViewportDensity(
    windowWidthDp: Float,
    windowHeightDp: Float,
    systemDensity: Density,
    uiScale: Float = 1f,
): Density {
    if (!windowWidthDp.isFinite() || !windowHeightDp.isFinite() ||
        windowWidthDp <= 0f || windowHeightDp <= 0f ||
        !systemDensity.density.isFinite() || systemDensity.density <= 0f
    ) return systemDensity
    val scaleX = windowWidthDp / TV_BASE_WIDTH_DP
    val scaleY = windowHeightDp / TV_BASE_HEIGHT_DP
    val userScale = uiScale.takeIf { it.isFinite() }?.coerceIn(MIN_UI_SCALE, MAX_UI_SCALE) ?: 1f
    return Density(
        density = systemDensity.density * min(scaleX, scaleY) * userScale,
        fontScale = systemDensity.fontScale,
    )
}

/**
 * 视口归一化容器：把子树内的 [LocalDensity] 换成 [TV_BASE_WIDTH_DP] 基准密度。
 *
 * 挂在应用最外层（[NovumApp]），页面、浮层、对话框共享同一套坐标，
 * 各页面无需再自己判断分辨率。分辨率/显示模式切换会改变窗口尺寸或密度，
 * [LocalWindowInfo] 与 [LocalDensity] 的更新会自动触发重算。
 *
 * @param uiScale 用户「界面大小」档位（1 = 标准）。
 * @param content 应用内容。
 */
@Composable
internal fun TvViewport(
    uiScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    // 取真实窗口像素而不是 Configuration.screenWidthDp：
    // 后者在多窗口/内嵌场景不等于当前 Composable 的实际可用区域，
    // 且 lint 也会提示改用 WindowInfo（窗口尺寸变化会以状态形式通知重组）。
    val windowSize = LocalWindowInfo.current.containerSize
    val systemDensity = LocalDensity.current
    val normalized = remember(windowSize.width, windowSize.height, systemDensity.density, systemDensity.fontScale, uiScale) {
        val density = systemDensity.density
        normalizeTvViewportDensity(
            windowWidthDp = if (density > 0f) windowSize.width / density else 0f,
            windowHeightDp = if (density > 0f) windowSize.height / density else 0f,
            systemDensity = systemDensity,
            uiScale = uiScale,
        )
    }
    CompositionLocalProvider(LocalDensity provides normalized, content = content)
}
