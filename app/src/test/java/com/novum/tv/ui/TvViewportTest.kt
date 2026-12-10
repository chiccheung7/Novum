package com.novum.tv.ui

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视口归一化：窗口等比例映射到官方 960×540dp 设计基准。
 *
 * 断言口径：归一化后画布 dp 尺寸 = 物理像素 / 新 density。
 */
class TvViewportTest {

    /** 1080p @ 320dpi：窗口逻辑画布刚好为 960×540，设计尺寸不变。 */
    @Test
    fun fullHdMapsToTheDesignBaseline() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 960f,
            windowHeightDp = 540f,
            systemDensity = Density(2f),
        )

        assertEquals(2f, normalized.density, 0.001f)
        assertEquals(960f, 1920f / normalized.density, 0.001f)
        assertEquals(540f, 1080f / normalized.density, 0.001f)
    }

    /** 1080p @ 480dpi：系统密度更高，但同一设备像素仍对应相同设计画布。 */
    @Test
    fun highDensityTvIsScaledDown() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 640f,
            windowHeightDp = 360f,
            systemDensity = Density(3f),
        )

        assertEquals(960f, 1920f / normalized.density, 0.001f)
        assertEquals(540f, 1080f / normalized.density, 0.001f)
    }

    /** 画布恰好是设计基准（960×540dp）：系统密度保持不变。 */
    @Test
    fun designCanvasIsUntouched() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 960f,
            windowHeightDp = 540f,
            systemDensity = Density(1.5f),
        )

        assertEquals(1.5f, normalized.density, 0.001f)
    }

    /**
     * 4K @ 320dpi：同样归一化到 960×540 设计画布。
     *
     * 分辨率只提高像素精度，不改变控件的相对尺寸。
     */
    @Test
    fun fourKMapsToTheSameDesignBaseline() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 1920f,
            windowHeightDp = 1080f,
            systemDensity = Density(2f),
        )

        assertEquals(4f, normalized.density, 0.001f)
        assertEquals(960f, 3840f / normalized.density, 0.001f)
        assertEquals(540f, 2160f / normalized.density, 0.001f)
    }

    /** 逻辑画布远大于目标时仍按比例映射，不扩大 960×540 的组件尺寸。 */
    @Test
    fun fourKWithLowReportedDensityMapsToTheDesignBaseline() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 3840f,
            windowHeightDp = 2160f,
            systemDensity = Density(1f),
        )

        assertEquals(960f, 3840f / normalized.density, 0.001f)
        assertEquals(540f, 2160f / normalized.density, 0.001f)
    }

    /** 21:9 超宽屏：高度决定缩放，宽度多出来的部分只多显示内容。 */
    @Test
    fun ultrawideIsDrivenByHeight() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 1920f,
            windowHeightDp = 540f,
            systemDensity = Density(2f),
        )

        assertEquals(540f, 1080f / normalized.density, 0.001f)
        assertTrue("超宽屏不应被压窄", 3840f / normalized.density > 960f)
    }

    /** 4:3 窄屏：宽度决定缩放，高度多出来的部分留给内容。 */
    @Test
    fun narrowScreenIsDrivenByWidth() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 1024f,
            windowHeightDp = 768f,
            systemDensity = Density(1f),
        )

        assertEquals(960f, 1024f / normalized.density, 0.001f)
    }

    /** 系统字体缩放独立于画布归一化与应用整体界面大小。 */
    @Test
    fun systemFontScaleIsPreserved() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 960f,
            windowHeightDp = 540f,
            systemDensity = Density(2f, fontScale = 1.35f),
        )

        assertEquals(1.35f, normalized.fontScale, 0.001f)
    }

    /** 「界面大小」档位：>1 表示界面更大（密度更大、画布更小）。 */
    @Test
    fun userScaleEnlargesUi() {
        val normalized = normalizeTvViewportDensity(
            windowWidthDp = 960f,
            windowHeightDp = 540f,
            systemDensity = Density(1f),
            uiScale = 1.15f,
        )

        assertEquals(1.15f, normalized.density, 0.001f)
    }

    /** 「界面大小」越界（手改设置/脏数据）钳到合法区间，不产出荒唐密度。 */
    @Test
    fun userScaleIsClamped() {
        assertEquals(
            MAX_UI_SCALE,
            normalizeTvViewportDensity(960f, 540f, Density(1f), uiScale = 3f).density,
            0.001f,
        )
        assertEquals(
            MIN_UI_SCALE,
            normalizeTvViewportDensity(960f, 540f, Density(1f), uiScale = 0.1f).density,
            0.001f,
        )
    }

    /** 窗口尺寸尚未测量（0）时原样返回，避免除零算出荒唐密度。 */
    @Test
    fun unmeasuredWindowFallsBackToSystemDensity() {
        val system = Density(3f, fontScale = 1.2f)
        assertEquals(system, normalizeTvViewportDensity(0f, 0f, system))
    }

    @Test
    fun invalidMeasurementsNeverProduceAnInvalidDensity() {
        val system = Density(2f, fontScale = 1.2f)
        for (invalid in listOf(-1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(system, normalizeTvViewportDensity(invalid, 540f, system))
            assertEquals(system, normalizeTvViewportDensity(960f, invalid, system))
        }
        assertEquals(2f, normalizeTvViewportDensity(960f, 540f, system, Float.NaN).density, 0.001f)
    }
}
