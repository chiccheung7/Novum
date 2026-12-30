package com.novum.tv.ui.screen.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.novum.tv.ui.component.NovumFastNav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keep visible artwork while deferring new images until episode navigation rests. */
internal class DetailArtworkLoadState(
    private val scope: CoroutineScope,
    private val awaitNavigationIdle: suspend () -> Unit = { NovumFastNav.awaitIdle() },
) {
    var imageLoadEnabled by mutableStateOf(true)
        private set
    private var pending: Job? = null

    fun onNavigation() {
        imageLoadEnabled = false
        pending?.cancel()
        pending = scope.launch {
            delay(EPISODE_ARTWORK_IDLE_MS)
            awaitNavigationIdle()
            imageLoadEnabled = true
        }
    }

    fun cancel() {
        pending?.cancel()
    }
}

private const val EPISODE_ARTWORK_IDLE_MS = 450L
