package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 显示模式决策测试。
 *
 * 既检查分辨率请求，也检查影片帧率的整数倍刷新率，以及关闭匹配后的恢复边界。
 */
class DisplayModeSwitcherTest {

    private fun mode(id: Int, width: Int, height: Int, refreshRate: Float) =
        ModeCandidate(modeId = id, width = width, height = height, refreshRate = refreshRate)

    /** 4K 面板典型模式表：1080p 多帧率 + 2160p 多帧率。 */
    private val tvModes = listOf(
        mode(1, 1920, 1080, 60f),
        mode(2, 1920, 1080, 50f),
        mode(3, 3840, 2160, 60f),
        mode(4, 3840, 2160, 50f),
    )

    @Test
    fun `尺寸和帧率都匹配时保留当前模式`() {
        // 1080p 输出 + 1080p 片源：零成本，不动窗口
        assertNull(matchDisplayMode(mode(1, 1920, 1080, 60f), 1920, 1080, 60f, tvModes))
        // 4K 输出 + 720p 片源：输出绰绰有余，也不动
        assertNull(matchDisplayMode(mode(3, 3840, 2160, 60f), 1280, 720, 60f, tvModes))
    }

    @Test
    fun `四K片源切换到能容纳的最小模式`() {
        val target = matchDisplayMode(mode(1, 1920, 1080, 60f), 3840, 2160, 60f, tvModes)
        assertEquals(3, target?.modeId)
    }

    @Test
    fun `同面积候选取刷新率最近者`() {
        // 25fps 片源在 2160p 双帧率候选里应落 50Hz 而不是 60Hz
        val target = matchDisplayMode(mode(1, 1920, 1080, 60f), 3840, 2160, 25f, tvModes)
        assertEquals(4, target?.modeId)
    }

    @Test
    fun `片源帧率未知时锚定当前刷新率`() {
        val target = matchDisplayMode(mode(1, 1920, 1080, 50f), 3840, 2160, sourceFps = null, candidates = tvModes)
        assertEquals(4, target?.modeId)
    }

    @Test
    fun `没有能容纳片源的模式时不切换`() {
        val tinyPanel = listOf(mode(1, 1920, 1080, 60f))
        assertNull(matchDisplayMode(mode(1, 1920, 1080, 60f), 3840, 2160, 60f, tinyPanel))
    }

    /** 实机 TCL Android 11 只公开这四个 1080p 模式。 */
    private val tclModes = listOf(
        mode(1, 1920, 1080, 50f), mode(2, 1920, 1080, 60.000004f),
        mode(3, 1920, 1080, 100f), mode(4, 1920, 1080, 120.00001f),
    )

    @Test
    fun `同分辨率23点976和24帧从60匹配到120Hz`() {
        listOf(23.976f, 24f, 23.99f).forEach { fps ->
            assertEquals(4, matchDisplayMode(tclModes[1], 1920, 1080, fps, tclModes)?.modeId)
        }
    }

    @Test
    fun `25帧选50Hz而30帧保留60Hz`() {
        assertEquals(1, matchDisplayMode(tclModes[1], 1920, 1080, 25f, tclModes)?.modeId)
        assertNull(matchDisplayMode(tclModes[1], 1920, 1080, 30f, tclModes))
        assertNull(matchDisplayMode(tclModes[3], 1920, 1080, 24f, tclModes))
        assertNull(matchDisplayMode(tclModes[2], 1920, 1080, 25f, tclModes))
    }

    @Test
    fun `精确119点88优于近似120Hz`() {
        val modes = tclModes + mode(5, 1920, 1080, 119.88f)
        assertEquals(5, matchDisplayMode(tclModes[3], 1920, 1080, 23.976f, modes)?.modeId)
    }

    @Test
    fun `单一60Hz模式不能伪造成24Hz`() {
        assertNull(matchDisplayMode(tclModes[1], 1920, 1080, 23.976f, listOf(tclModes[1])))
        assertEquals("1920×1080 @ 59.94 Hz", modeText(1920, 1080, 59.94f))
    }

    @Test
    fun `关闭匹配或帧率无效时不请求刷新率变化`() {
        assertNull(matchDisplayMode(tclModes[1], 1920, 1080, 24f, tclModes, frameRateMatching = false))
        listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f, 300f).forEach { fps ->
            assertNull(matchDisplayMode(tclModes[1], 1920, 1080, fps, tclModes))
        }
    }

    @Test
    fun `没有均匀重复节奏时保留刷新率`() {
        val modes = listOf(tclModes[0], tclModes[1])
        assertNull(matchDisplayMode(tclModes[1], 1920, 1080, 24f, modes))
    }

    @Test
    fun `刷新率匹配不把当前4K降低到1080p`() {
        val current = mode(10, 3840, 2160, 60f)
        val modes = tclModes + current + mode(11, 3840, 2160, 120f)
        assertEquals(11, matchDisplayMode(current, 1920, 1080, 24f, modes)?.modeId)
    }

    @Test
    fun `设备不公开4K仍可在1080p匹配源帧率`() {
        assertEquals(4, matchDisplayMode(tclModes[1], 3840, 2160, 23.976f, tclModes)?.modeId)
    }

    @Test
    fun `关闭帧率匹配仍会请求足够的输出尺寸`() {
        assertEquals(3, matchDisplayMode(tvModes[0], 3840, 2160, 25f, tvModes, frameRateMatching = false)?.modeId)
    }

    @Test
    fun `4K输出关闭帧率匹配时保留尺寸并恢复原60Hz`() {
        val current = mode(5, 3840, 2160, 120f)
        val modes = tvModes + current
        assertEquals(3, matchDisplayMode(current, 3840, 2160, 24f, modes,
            frameRateMatching = false, fallbackRefreshRate = 60f)?.modeId)
    }

    @Test
    fun `系统仍报告60Hz时50Hz请求不能显示为匹配成功`() {
        val status = displayMatchStatus(true, 25f, tclModes[0], tclModes[1])
        assertEquals(DisplayMatchState.RequestPending, status.state)
        assertEquals(50f, status.requestedMode?.refreshRate)
        assertEquals(60.000004f, status.reportedMode.refreshRate)
    }

    @Test
    fun `公开反馈到达目标只标注系统已报告目标`() {
        val status = displayMatchStatus(true, 23.976f, tclModes[3], tclModes[3])
        assertEquals(DisplayMatchState.ReportedAtTarget, status.state)
        assertEquals(23.976f, status.sourceFrameRate)
    }

    @Test
    fun `关闭未知片源与不支持帧率的状态独立`() {
        assertEquals(DisplayMatchState.Disabled, displayMatchStatus(false, 25f, tclModes[0], tclModes[1]).state)
        assertEquals(DisplayMatchState.SourceUnknown, displayMatchStatus(true, Float.NaN, null, tclModes[1]).state)
        assertEquals(DisplayMatchState.NoCompatibleMode, displayMatchStatus(true, 24f, null, tclModes[1]).state)
    }

    @Test
    fun `只有最新一代会话才允许还原`() {
        assertTrue(isLatestSession(sessionGeneration = 2, latestGeneration = 2))
        assertFalse(
            "旧页离场晚于新页起播：代际落后必须放弃还原，不能打回新页刚切好的模式",
            isLatestSession(sessionGeneration = 1, latestGeneration = 2),
        )
    }

    @Test
    fun `窗口挂着默认偏好时不回落`() {
        // 偏好 == 原始默认（从未切换过）：无泄漏可言
        assertFalse(
            shouldRestorePreference(
                currentPreference = 0,
                originalPreference = 0,
                defaultMode = mode(0, 1920, 1080, 60f),
                sourceWidth = 1920,
                sourceHeight = 1080,
            ),
        )
    }

    @Test
    fun `回落默认后不够容纳片源时保留泄漏偏好`() {
        // 上一集 4K 残留偏好 + 本集仍是 4K 片源：默认 1080p 装不下，必须保留
        assertFalse(
            shouldRestorePreference(
                currentPreference = 3,
                originalPreference = 0,
                defaultMode = mode(0, 1920, 1080, 60f),
                sourceWidth = 3840,
                sourceHeight = 2160,
            ),
        )
    }

    @Test
    fun `残留偏好泄漏到低分片源时回落`() {
        // 上一集 4K 残留偏好 + 本集 1080p 片源：默认 1080p 仍够 → 回落还原
        assertTrue(
            shouldRestorePreference(
                currentPreference = 3,
                originalPreference = 0,
                defaultMode = mode(0, 1920, 1080, 60f),
                sourceWidth = 1920,
                sourceHeight = 1080,
            ),
        )
    }
}
