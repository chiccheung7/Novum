package com.novum.tv.ui.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumType

/** Shared by the navigation and the page beneath it. */
@Stable
class NovumTabNavigationState {
    val selectedTabFocus = FocusRequester()
    var active by mutableStateOf(false)
    /** Layout can reserve the root header while its focus nodes wait for a return transition. */
    var headerAvailable by mutableStateOf(true)
    var retainHeaderFocus by mutableStateOf(false)
    var contentHadFocus = false
    /** A held horizontal key updates focus immediately and opens only its settled destination. */
    var pendingTab by mutableStateOf<NovumNavTab?>(null)
    var scrollOwner by mutableStateOf<Any?>(null)
    var headerFocused by mutableStateOf(false)
    private val scrollSources = mutableStateMapOf<Any, TabScrollSource>()

    // Read the scroll states directly: focus bring-into-view and scrollToItem do
    // not necessarily dispatch nested-scroll events on TV.
    val scrollOffsetPx: Float
        get() = if (headerFocused) 0f else currentScrollSource()?.offsetPx?.invoke() ?: 0f

    internal fun registerScrollSource(key: Any, source: TabScrollSource) {
        scrollSources[key] = source
    }

    internal fun unregisterScrollSource(key: Any) {
        scrollSources.remove(key)
    }

    private fun currentScrollSource(): TabScrollSource? = scrollSources.values
        .lastOrNull { scrollOwner == null || it.owner == scrollOwner }

    suspend fun revealHeader() {
        currentScrollSource()?.scrollToTop?.invoke()
    }

    private val contentTargets = linkedMapOf<Any, Pair<Any?, FocusRequester>>()
    private val enteredTargets = mutableSetOf<Any>()

    fun isCurrentPage(owner: Any?): Boolean = scrollOwner == null || owner == scrollOwner

    fun hasCurrentContentTarget(): Boolean = contentTargets.values.any { isCurrentPage(it.first) }

    fun registerContentTarget(owner: Any, requester: FocusRequester, pageOwner: Any? = null) {
        contentTargets[owner] = pageOwner to requester
    }

    fun unregisterContentTarget(owner: Any) {
        contentTargets.remove(owner)
        enteredTargets.remove(owner)
    }

    fun enterContent(): Boolean {
        return contentTargets.entries.toList().asReversed()
            .filter { isCurrentPage(it.value.first) }
            .any { (owner, target) ->
                val requester = target.second
                runCatching { requester.requestFocus() }.getOrDefault(false).also { success ->
                    if (success) {
                        retainHeaderFocus = false
                        contentHadFocus = true
                        enteredTargets += owner
                    }
                }
            }
    }

    fun hasEntered(owner: Any): Boolean = owner in enteredTargets

    fun markEntered(owner: Any) {
        enteredTargets += owner
    }
}

internal class TabScrollSource(
    val owner: Any,
    val offsetPx: () -> Float,
    val scrollToTop: suspend () -> Unit,
)

/** Null in standalone screen previews; the app supplies a single stable tab bar. */
val LocalNovumTabNavigation = staticCompositionLocalOf<NovumTabNavigationState?> { null }

internal val LocalNovumCollapsingTabInset = staticCompositionLocalOf { false }

/** Primary navigation is taller than page filters, with room for larger text. */
@Composable
fun novumTabHeight(): Dp = maxOf(
    NovumDimens.TopBarHeight,
    with(LocalDensity.current) { NovumType.ButtonLg.lineHeight.toDp() } + 10.dp,
)

@Composable
fun novumTabContentInset(): Dp = NovumDimens.SafeVertical / 2 + novumTabHeight() + 16.dp

/** Reclaim the tab row's space as it scrolls out of the page. */
@Composable
fun novumVisibleTabContentInset(): Dp {
    val fullInset = novumTabContentInset()
    val navigation = LocalNovumTabNavigation.current ?: return fullInset
    val density = LocalDensity.current
    // 顶栏完全移出后，继续滚动不必再使页面容器重组。
    return remember(navigation, density, fullInset) {
        derivedStateOf {
            with(density) { (fullInset.toPx() - navigation.scrollOffsetPx).coerceAtLeast(0f).toDp() }
        }
    }.value
}

/** Keep the scroller's range stable while the surrounding top inset shrinks. */
@Composable
fun novumTabScrollBottomInset(): Dp =
    if (LocalNovumCollapsingTabInset.current && LocalNovumTabNavigation.current?.active == true) {
        novumTabContentInset() - novumVisibleTabContentInset()
    } else 0.dp

/** Move the shared row with its page while keeping its focus nodes mounted. */
@Composable
fun Modifier.novumTabScrollOffset(): Modifier {
    val navigation = LocalNovumTabNavigation.current ?: return this
    val limit = with(LocalDensity.current) { novumTabContentInset().toPx() }
    return graphicsLayer { translationY = -navigation.scrollOffsetPx.coerceIn(0f, limit) }
}
