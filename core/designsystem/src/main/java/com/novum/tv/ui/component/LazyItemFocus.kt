package com.novum.tv.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester

/** Repeated key events may target an item before scrolling has composed it. */
class LazyItemFocus {
    private val mounted = mutableMapOf<Any, FocusRequester>()

    @Composable
    fun rememberRequester(key: Any, supplied: FocusRequester? = null): FocusRequester {
        val requester = supplied ?: remember(key) { FocusRequester() }
        DisposableEffect(this, key, requester) {
            mounted[key] = requester
            onDispose {
                if (mounted[key] === requester) mounted.remove(key)
            }
        }
        return requester
    }

    fun requestFocus(key: Any): Boolean {
        val target = mounted[key] ?: return false
        return runCatching { target.requestFocus() }.getOrDefault(false)
    }
}
