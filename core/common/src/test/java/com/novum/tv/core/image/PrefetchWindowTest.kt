package com.novum.tv.core.image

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
