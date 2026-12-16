package com.novum.tv.image

import android.os.SystemClock
import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.novum.tv.ui.component.NovumFastNav
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Keep image fetching and the hand-off to decoding outside a rapid navigation window. */
internal class FastNavNetworkFetcherFactory(
    private val delegate: Fetcher.Factory<Uri>,
    private val awaitIdle: suspend () -> Unit = ::awaitFastNavigation,
    concurrency: Int = 4,
) : Fetcher.Factory<Uri> {
    private val permits = Semaphore(concurrency)

    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        val fetcher = delegate.create(data, options, imageLoader) ?: return null
        return Fetcher {
            awaitIdle()
            permits.withPermit {
                // Another key repeat can start while this request is queued for a permit.
                awaitIdle()
                val result = fetcher.fetch()
                try {
                    // Navigation can begin while the request is downloading. A response
                    // arriving now must not start bitmap decoding in the middle of a key burst.
                    // Disk-cache results use this same hand-off. Memory hits never reach here.
                    awaitIdle()
                    result
                } catch (error: Throwable) {
                    // Coil owns the source only after we return it. Release a response that
                    // was cancelled while waiting, without hiding the original cancellation.
                    if (result is SourceFetchResult) runCatching { result.source.close() }
                    throw error
                }
            }
        }
    }
}

private suspend fun awaitFastNavigation() {
    while (true) {
        val remaining = NovumFastNav.activeUntilMs - SystemClock.uptimeMillis()
        if (remaining <= 0) return
        delay(remaining)
    }
}
