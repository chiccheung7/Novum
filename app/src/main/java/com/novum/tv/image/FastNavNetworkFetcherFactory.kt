package com.novum.tv.image

import android.os.SystemClock
import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.request.Options
import com.novum.tv.ui.component.NovumFastNav
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Gate cache misses after Coil has checked memory, without duplicating its cache-key rules. */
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
                fetcher.fetch()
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
