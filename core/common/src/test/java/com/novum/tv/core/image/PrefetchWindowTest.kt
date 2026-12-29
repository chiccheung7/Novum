package com.novum.tv.core.image

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PrefetchWindowTest {
    @Test
    fun prefetchTracksTheLeadingEdgeAndKeepsItsDirectionOnPageChanges() {
        val direction = PrefetchDirection()
        assertTrue(direction.indices(IntRange.EMPTY).isEmpty())
        assertEquals((18..23).toList(), direction.indices(0..17).toList())
        assertEquals((36..41).toList(), direction.indices(18..35).toList())
        repeat(2) { assertEquals((11 downTo 6).toList(), direction.indices(12..29).toList()) }
        assertEquals(listOf(1, 0), direction.indices(2..19).toList())
        assertTrue(direction.indices(0..17).isEmpty())
        assertEquals((24..29).toList(), direction.indices(6..23).toList())
    }

    @Test
    fun movingWindowCancelsObsoleteRequestsAndRetainsTheOverlap() = runTest {
        val windows = MutableStateFlow(listOf("a", "b"))
        val active = mutableSetOf<String>()
        val started = mutableListOf<String>()
        val collector = backgroundScope.launch {
            windows.collectPrefetchWindow { url ->
                started += url
                active += url
                try { awaitCancellation() } finally { active -= url }
            }
        }
        runCurrent()
        assertEquals(setOf("a", "b"), active)
        windows.value = listOf("b", "c")
        runCurrent()
        assertEquals(setOf("b", "c"), active)
        assertEquals(listOf("a", "b", "c"), started)
        collector.cancelAndJoin()
        assertTrue(active.isEmpty())
    }

    @Test
    fun reorderingOrAppendingTheSameWindowDoesNotRestartCompletedWork() = runTest {
        val windows = MutableStateFlow(listOf("a", "b"))
        val started = mutableListOf<String>()
        val collector = backgroundScope.launch { windows.collectPrefetchWindow { started += it } }
        runCurrent()
        windows.value = listOf("b", "a", "a")
        runCurrent()
        assertEquals(listOf("a", "b"), started)
        windows.value = listOf("b", "a", "c")
        runCurrent()
        assertEquals(listOf("a", "b", "c"), started)
        collector.cancelAndJoin()
    }

    @Test
    fun duplicateRowsShareWorkButDifferentSizesAndLaterVisitsRemainIndependent() = runTest {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        val loader = Any()
        val window = MutableStateFlow(listOf("shared"))
        val collectors = listOf(100, 100, 200).map { size ->
            backgroundScope.launch {
                window.collectPrefetchWindow(loader to size) {
                    started += size
                    release.await()
                }
            }
        }
        runCurrent()
        assertEquals(listOf(100, 200), started)
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(100, 200), started)
        collectors.forEach { it.cancelAndJoin() }
        kotlinx.coroutines.flow.flowOf(listOf("shared")).collectPrefetchWindow(loader to 100) { started += 100 }
        assertEquals(listOf(100, 200, 100), started)
    }

    @Test
    fun cancellingTheOriginalWindowLetsTheRemainingRowFetchTheSameImage() = runTest {
        val group = Any()
        val started = mutableListOf<Int>()
        val collectors = List(3) { row ->
            backgroundScope.launch {
                MutableStateFlow(listOf("shared")).collectPrefetchWindow(group) {
                    started += row
                    awaitCancellation()
                }
            }
        }
        runCurrent()
        assertEquals(listOf(0), started)
        collectors.last().cancelAndJoin()
        collectors.first().cancelAndJoin()
        runCurrent()
        assertEquals(listOf(0, 1), started)
        collectors[1].cancelAndJoin()
    }

    @Test
    fun longTraversalCancelsQueuedImagesWithoutExceedingTheSharedBudget() = runTest {
        val windows = MutableStateFlow(emptyList<String>())
        val active = mutableSetOf<String>()
        var maximum = 0
        val collector = backgroundScope.launch {
            windows.collectPrefetchWindow { url ->
                active += url
                maximum = maxOf(maximum, active.size)
                try { awaitCancellation() } finally { active -= url }
            }
        }
        repeat(1_000) { start ->
            windows.value = (start until start + 6).map(Int::toString)
            runCurrent()
            assertEquals(setOf(start.toString(), (start + 1).toString()), active)
        }
        assertEquals(2, maximum)
        windows.value = emptyList()
        runCurrent()
        assertTrue(active.isEmpty())
        collector.cancelAndJoin()
    }

    @Test
    fun concurrentRowsAndGridsShareTheSameTwoPrefetchPermits() = runTest {
        val active = mutableSetOf<String>()
        var maximum = 0
        val collectors = (0 until 3).map { row ->
            backgroundScope.launch {
                MutableStateFlow((0 until 6).map { "$row-$it" }).collectPrefetchWindow { url ->
                    active += url
                    maximum = maxOf(maximum, active.size)
                    try { awaitCancellation() } finally { active -= url }
                }
            }
        }
        runCurrent()
        assertEquals(2, active.size)
        assertTrue(active.all { it.startsWith("0-") })
        collectors.first().cancelAndJoin()
        runCurrent()
        assertEquals(2, active.size)
        assertTrue(active.all { it.startsWith("1-") })
        collectors.drop(1).forEach { it.cancelAndJoin() }
        assertTrue(active.isEmpty())
        assertEquals(2, maximum)
    }
}
