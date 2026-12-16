package com.novum.tv.core.image

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// Share one budget across rows and grids. Per-row limits still allow every
// visible section to start speculative downloads and decodes simultaneously.
private val prefetchPermits = Semaphore(2)

/** Keep the current look-ahead window, with at most two prefetches across all collectors. */
suspend fun Flow<List<String>>.collectPrefetchWindow(prefetch: suspend (String) -> Unit) = coroutineScope {
    val jobs = mutableMapOf<String, Job>()
    collect { window ->
        val wanted = window.toSet()
        val removed = jobs.keys.filterNot(wanted::contains).mapNotNull(jobs::remove)
        removed.forEach { it.cancel() }
        removed.forEach { it.join() }
        wanted.forEach { url ->
            if (url !in jobs) jobs[url] = launch {
                prefetchPermits.withPermit { prefetch(url) }
            }
        }
    }
}
