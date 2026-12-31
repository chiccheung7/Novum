package com.novum.tv.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Connect the page's vertical scroller, including focus-driven scrolling, to its tabs. */
@Composable
fun NovumTabScrollBinding(state: ScrollState) {
    BindTabScroll(state, { state.value.toFloat() }, { state.scrollTo(0) })
}

@Composable
fun NovumTabScrollBinding(state: LazyListState) {
    BindTabScroll(
        state,
        { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else Float.MAX_VALUE },
        { state.scrollToItem(0) },
    )
}

@Composable
fun NovumTabScrollBinding(state: LazyGridState) {
    BindTabScroll(
        state,
        { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else Float.MAX_VALUE },
        { state.scrollToItem(0) },
    )
}

@Composable
private fun BindTabScroll(key: ScrollableState, offset: () -> Float, scrollToTop: suspend () -> Unit) {
    val navigation = LocalNovumTabNavigation.current
    val owner = LocalLifecycleOwner.current
    // scrollToItem forces a synchronous measurement even at the top. A running
    // scroll must still be stopped, including during its first frame at zero.
    val reveal: suspend () -> Unit = {
        if (key.isScrollInProgress || offset() != 0f) scrollToTop()
    }
    DisposableEffect(navigation, owner, key) {
        navigation?.registerScrollSource(key, TabScrollSource(owner, offset, reveal))
        onDispose { navigation?.unregisterScrollSource(key) }
    }
    // A restored grid may arrive after the navigation transition (async data).
    // Entering it from the tabs must start at the top just like an immediate page.
    LaunchedEffect(navigation, owner, key) {
        if (navigation?.headerFocused == true && navigation.isCurrentPage(owner)) reveal()
    }
}
