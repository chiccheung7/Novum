package com.novum.tv.image

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Keep only the current look-ahead window; completed Jobs retain Unit, never image results. */
internal suspend fun Flow<List<String>>.collectPrefetchWindow(prefetch: suspend (String) -> Unit) = coroutineScope {
    val jobs = mutableMapOf<String, Job>()
    collect { window ->
        val wanted = window.toSet()
        val removed = jobs.keys.filterNot(wanted::contains).mapNotNull(jobs::remove)
        removed.forEach { it.cancel() }
        removed.forEach { it.join() }
        wanted.forEach { url ->
            if (url !in jobs) jobs[url] = launch { prefetch(url) }
        }
    }
}
