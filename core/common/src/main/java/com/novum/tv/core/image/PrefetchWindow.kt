package com.novum.tv.core.image

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 行与网格都优先预取移动方向上最近的六张。数据刷新没有移动视口时保留方向。 */
class PrefetchDirection {
    private var previous = IntRange.EMPTY
    private var step = 1

    fun indices(visible: IntRange): IntProgression {
        if (visible.isEmpty()) return IntRange.EMPTY
        if (!previous.isEmpty() && visible != previous) {
            step = if (visible.first < previous.first || visible.last < previous.last) -1 else 1
        }
        previous = visible
        return if (step > 0) (visible.last + 1)..(visible.last + 6)
        else (visible.first - 1) downTo (visible.first - 6).coerceAtLeast(0)
    }
}

// Share one budget across rows and grids. Per-row limits still allow every
// visible section to start speculative downloads and decodes simultaneously.
private val prefetchPermits = Semaphore(2)

private data class Request(val group: Any, val url: String)
private val pending = mutableMapOf<Request, CompletableDeferred<Boolean>>()

/** 等待相同加载器和尺寸的预取，不占额外名额。原窗口离开时，仍可见的窗口接手。 */
private suspend fun prefetchOnce(request: Request, prefetch: suspend (String) -> Unit) {
    while (true) {
        val ticket = CompletableDeferred<Boolean>()
        val owner = synchronized(pending) { pending.getOrPut(request) { ticket } }
        if (owner !== ticket) {
            if (owner.await()) return
            continue
        }
        var finished = false
        try {
            prefetchPermits.withPermit { prefetch(request.url) }
            finished = true
            return
        } finally {
            synchronized(pending) { pending.remove(request) }
            ticket.complete(finished)
        }
    }
}

/** 只在当前窗口内记录完成状态。可用相同的 [requestGroup] 合并跨行的并发请求。 */
suspend fun Flow<List<String>>.collectPrefetchWindow(
    requestGroup: Any? = null,
    prefetch: suspend (String) -> Unit,
) = coroutineScope {
    val jobs = mutableMapOf<String, Job>()
    collect { window ->
        val wanted = window.toSet()
        val removed = jobs.keys.filterNot(wanted::contains).mapNotNull(jobs::remove)
        removed.forEach { it.cancel() }
        removed.forEach { it.join() }
        wanted.forEach { url ->
            if (url !in jobs) jobs[url] = launch {
                if (requestGroup == null) prefetchPermits.withPermit { prefetch(url) }
                else prefetchOnce(Request(requestGroup, url), prefetch)
            }
        }
    }
}
