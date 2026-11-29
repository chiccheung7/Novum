package com.novum.tv.ui.screen.home

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** A focused action gets 1.5 times the usual interval; it never pauses rotation indefinitely. */
internal fun heroRotationInterval(normalIntervalMs: Long, actionsFocused: Boolean): Long =
    if (actionsFocused) normalIntervalMs + normalIntervalMs / 2 else normalIntervalMs

/** Waits for the selected backdrop to settle before counting its visible interval. */
internal suspend fun awaitHeroRotationInterval(
    settledBackdropUrl: Flow<String?>,
    currentBackdropUrl: String?,
    intervalMs: Long,
) {
    if (!currentBackdropUrl.isNullOrBlank()) {
        settledBackdropUrl.first { it == currentBackdropUrl }
    }
    delay(intervalMs)
}
