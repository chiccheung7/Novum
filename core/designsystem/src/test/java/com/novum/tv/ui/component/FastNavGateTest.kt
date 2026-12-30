package com.novum.tv.ui.component

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [NovumFastNav] 速率检测：
 * 某些遥控器长按到达应用时 repeatCount 为 0，快扫判定依赖键流间隔。
 * 相邻导航键 ≤300ms 判快扫，窗口 450ms。
 *
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FastNavGateTest {
    @Before fun resetTimer() = NovumFastNav.resetForTests()

    @Test
    fun aNewPressImmediatelyAfterALongHoldExtendsTheWindow() {
        assertFalse(NovumFastNav.onNavKeyDown(100L))
        NovumFastNav.poke(2_000L)
        assertTrue(NovumFastNav.onNavKeyDown(2_200L))
        assertTrue(NovumFastNav.isActive(2_649L))
        assertFalse(NovumFastNav.isActive(2_650L))
    }

    @Test
    fun rateDetectionClassifiesKeyStreams() = runTest {
        // t=0：首键，间隔无穷大（首键前无记录），不判快扫
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 1_000L))
        assertFalse(NovumFastNav.isActive(nowMs = 1_050L))

        // t=1240：第二键间隔 240ms ≤ 300ms → 快扫，窗口至 1240+450
        assertTrue(NovumFastNav.onNavKeyDown(nowMs = 1_240L))
        assertTrue(NovumFastNav.isActive(nowMs = 1_600L))
        // 窗口已过期（1691 > 1690）
        assertFalse(NovumFastNav.isActive(nowMs = 1_691L))

        // 慢速单击（800ms/键）：连续三键都不判快扫
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 2_500L))
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 3_300L))
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 4_100L))
        assertFalse(NovumFastNav.isActive(nowMs = 4_200L))

        // 长按键流（100ms/键）：首键间隔大不判快扫，第二键起持续置闸；
        // poke 顺延不清退（maxOf 语义）
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 10_000L))
        assertTrue(NovumFastNav.onNavKeyDown(nowMs = 10_100L))
        NovumFastNav.poke(nowMs = 10_200L)
        assertTrue(NovumFastNav.onNavKeyDown(nowMs = 10_300L))
        assertTrue(NovumFastNav.isActive(nowMs = 10_700L))
        assertFalse(NovumFastNav.isActive(nowMs = 10_751L))

        // 窗口过期后的第一键不判快扫（无重复置闸），第二键恢复
        assertFalse(NovumFastNav.onNavKeyDown(nowMs = 30_000L))
        assertTrue(NovumFastNav.onNavKeyDown(nowMs = 30_080L))

        val clock = { 30_080L + currentTime }
        val requests = mutableListOf<String>()
        fun load(id: String) = launch {
            NovumFastNav.awaitIdle(clock)
            requests += id
        }
        val removed = load("removed")
        load("visible")
        advanceTimeBy(300)
        removed.cancel()
        NovumFastNav.poke(clock())
        advanceTimeBy(450)
        assertTrue(requests.isEmpty())
        runCurrent()
        assertEquals(listOf("visible"), requests)
        load("idle")
        runCurrent()
        assertEquals(listOf("visible", "idle"), requests)
    }

    @Test
    fun firstAndSlowNavigationKeysBrieflyDeferImagesWithoutActivatingFastNavigation() = runTest {
        val clock = { 1_000L + currentTime }
        repeat(2) {
            assertFalse(NovumFastNav.onNavKeyDown(clock()))
            assertFalse(NovumFastNav.isActive(clock()))
            var loaded = false
            launch { NovumFastNav.awaitIdle(clock); loaded = true }
            runCurrent()
            assertFalse(loaded)
            advanceTimeBy(149)
            runCurrent()
            assertFalse(loaded)
            advanceTimeBy(1)
            runCurrent()
            assertTrue(loaded)
            advanceTimeBy(650)
        }
    }

    @Test
    fun furtherInteractionExtendsPendingWorkAndRemovedRequestsStayCancelled() = runTest {
        val clock = { 1_000L + currentTime }
        val loaded = mutableListOf<String>()
        NovumFastNav.onUserInteraction(clock())
        val removed = launch { NovumFastNav.awaitIdle(clock); loaded += "removed" }
        launch { NovumFastNav.awaitIdle(clock); loaded += "visible" }
        runCurrent()
        advanceTimeBy(100)
        removed.cancel()
        NovumFastNav.onUserInteraction(clock())
        advanceTimeBy(149)
        runCurrent()
        assertTrue(loaded.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("visible"), loaded)
    }

    @Test
    fun interactionPreservesRateDetectionAndCanOutlastTheFastWindow() = runTest {
        assertFalse(NovumFastNav.onNavKeyDown(1_000L))
        NovumFastNav.onUserInteraction(1_300L)
        assertFalse(NovumFastNav.onNavKeyDown(1_401L))
        val clock = { 2_000L + currentTime }
        NovumFastNav.poke(clock())
        var loaded = false
        launch { NovumFastNav.awaitIdle(clock); loaded = true }
        advanceTimeBy(400)
        NovumFastNav.onUserInteraction(clock())
        advanceTimeBy(50)
        runCurrent()
        assertFalse(NovumFastNav.isActive(clock()))
        assertFalse(loaded)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(loaded)
    }

    @Test
    fun idleAndResetGatesDoNotDelayWork() = runTest {
        val clock = { 1_000L + currentTime }
        NovumFastNav.awaitIdle(clock)
        assertEquals(0L, currentTime)
        NovumFastNav.onNavKeyDown(clock())
        NovumFastNav.poke(clock())
        NovumFastNav.resetForTests()
        NovumFastNav.awaitIdle(clock)
        assertEquals(0L, currentTime)
        assertFalse(NovumFastNav.isActive(clock()))
        assertFalse(NovumFastNav.onNavKeyDown(clock()))
    }
}
