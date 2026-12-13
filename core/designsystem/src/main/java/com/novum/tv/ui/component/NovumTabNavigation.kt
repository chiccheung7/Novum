package com.novum.tv.ui.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    val contentFocus = FocusRequester()
    /** The app uses modal rail navigation; legacy standalone previews may still supply tabs. */
    var modalDrawer by mutableStateOf(false)
    var drawerOpen by mutableStateOf(false)
    var restoreContent: (() -> Unit)? = null
    var requestDrawerOpen: (() -> Boolean)? = null
    fun openDrawer(): Boolean = requestDrawerOpen?.invoke() ?: false
    fun closeDrawer() { restoreContent?.invoke() }

    var active by mutableStateOf(false)
    /** Layout can reserve the root header while its focus nodes wait for a return transition. */
    var headerAvailable by mutableStateOf(true)
    var retainHeaderFocus by mutableStateOf(false)
    var contentHadFocus = false
    /** A held horizontal key updates focus immediately and opens only its settled destination. */
    var pendingTab by mutableStateOf<NovumNavTab?>(null)
    var scrollOwner by mutableStateOf<Any?>(null)
    var headerFocused by mutableStateOf(false)
    /** Restoring a visible item must preserve the scrollers beneath the modal. */
    internal var restoringContentFocus = false
    private val scrollSources = mutableStateMapOf<Any, TabScrollSource>()
    private val subpages = mutableStateMapOf<Any, Any?>()

    /** Internal pages can hide the shared row without changing their root route. */
    fun hasSubpage(pageOwner: Any?): Boolean = subpages.values.any { it == pageOwner }

    internal fun registerSubpage(key: Any, pageOwner: Any?) { subpages[key] = pageOwner }
    internal fun unregisterSubpage(key: Any) { subpages.remove(key) }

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
    /** A loading destination can register its first target after the drawer's OK press. */
    internal var contentTargetRevision by mutableStateOf(0)
        private set

    fun isCurrentPage(owner: Any?): Boolean = scrollOwner == null || owner == scrollOwner

    fun hasCurrentContentTarget(): Boolean = contentTargets.values.any { isCurrentPage(it.first) }

    fun registerContentTarget(owner: Any, requester: FocusRequester, pageOwner: Any? = null) {
        contentTargets[owner] = pageOwner to requester
        contentTargetRevision++
    }

    fun unregisterContentTarget(owner: Any) {
        contentTargets.remove(owner)
        enteredTargets.remove(owner)
        contentTargetRevision++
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
                        lastEnteredOwner = owner
                    }
                }
            }
    }

    private var lastEnteredOwner: Any? = null

    fun hasEntered(owner: Any): Boolean = owner in enteredTargets

    fun markEntered(owner: Any) {
        enteredTargets += owner
        lastEnteredOwner = owner
    }
}

internal class TabScrollSource(
    val owner: Any,
    val offsetPx: () -> Float,
    val scrollToTop: suspend () -> Unit,
)

/** Null in standalone screen previews; the app supplies a single stable tab bar. */
val LocalNovumTabNavigation = staticCompositionLocalOf<NovumTabNavigationState?> { null }

/** Hide root navigation for this internal page; disposal restores its root's row. */
@Composable
fun NovumSubpageNavigation() {
    val navigation = LocalNovumTabNavigation.current
    val pageOwner = LocalLifecycleOwner.current
    val key = remember { Any() }
    DisposableEffect(navigation, pageOwner) {
        navigation?.registerSubpage(key, pageOwner)
        navigation?.retainHeaderFocus = false
        onDispose { navigation?.unregisterSubpage(key) }
    }
}

internal val LocalNovumCollapsingTabInset = staticCompositionLocalOf { false }

/** Primary navigation is taller than page filters, with room for larger text. */
@Composable
fun novumTabHeight(): Dp = maxOf(
    NovumDimens.TopBarHeight,
    with(LocalDensity.current) { NovumType.ButtonLg.lineHeight.toDp() } + 10.dp,
)

@Composable
fun novumTabContentInset(): Dp = if (LocalNovumTabNavigation.current?.modalDrawer == true) 0.dp
    else NovumDimens.SafeVertical + novumTabHeight() + 20.dp

/** Reclaim the tab row's space as it scrolls out of the page. */
@Composable
fun novumVisibleTabContentInset(): Dp {
    val fullInset = novumTabContentInset()
    val offset = LocalNovumTabNavigation.current?.scrollOffsetPx ?: 0f
    return with(LocalDensity.current) { (fullInset.toPx() - offset).coerceAtLeast(0f).toDp() }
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
    if (navigation.modalDrawer) return this
    val limit = with(LocalDensity.current) { novumTabContentInset().toPx() }
    return graphicsLayer { translationY = -navigation.scrollOffsetPx.coerceIn(0f, limit) }
}
