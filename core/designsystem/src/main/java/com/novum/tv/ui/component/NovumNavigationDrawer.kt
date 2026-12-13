package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** Closed rail budget stays constant while the official modal sheet overlays the page. */
val NovumNavigationRailWidth = 80.dp

@Composable
fun NovumNavigationDrawer(
    current: NovumNavTab,
    enabled: Boolean,
    navigation: NovumTabNavigationState,
    onNavigate: (NovumNavTab) -> Unit,
    showCalendar: Boolean,
    showWatchParty: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val currentDestination by rememberUpdatedState(current)
    var pendingDestination by remember { mutableStateOf<NovumNavTab?>(null) }
    var returnToSavedContent by remember { mutableStateOf(false) }
    var handoffAttempt by remember { mutableIntStateOf(0) }
    var failedDestination by remember { mutableStateOf<NovumNavTab?>(null) }
    var handingOffFocus by remember { mutableStateOf(false) }
    val items = visibleNovumTabs(showCalendar, showWatchParty)
    val itemFocus = remember { NovumNavTab.entries.associateWith { FocusRequester() } }
    fun finishClose() {
        pendingDestination = null
        returnToSavedContent = false
        handoffAttempt = 0
        failedDestination = null
        navigation.retainHeaderFocus = false
        navigation.drawerOpen = false
        navigation.headerFocused = false
        drawer.setValue(DrawerValue.Closed)
    }
    fun close() {
        if (pendingDestination != null && currentDestination != pendingDestination) return
        returnToSavedContent = pendingDestination == null
        failedDestination = null
        handoffAttempt++
    }
    fun select(target: NovumNavTab) {
        if (target == currentDestination) close()
        else {
            // The outgoing destination remains composed during the transition.
            // Keep initial-focus effects suspended until the new page can accept focus.
            navigation.retainHeaderFocus = true
            returnToSavedContent = false
            handoffAttempt = 0
            failedDestination = null
            pendingDestination = target
            onNavigate(target)
        }
    }
    SideEffect {
        navigation.restoreContent = { close() }
        navigation.requestDrawerOpen = {
            if (!enabled || !navigation.active || !navigation.headerAvailable) {
                false
            } else {
                runCatching { navigation.contentFocus.saveFocusedChild() }
                val wasRetaining = navigation.retainHeaderFocus
                navigation.retainHeaderFocus = true
                drawer.setValue(DrawerValue.Open)
                navigation.drawerOpen = true
                val focused = runCatching { navigation.selectedTabFocus.requestFocus() }.getOrDefault(false)
                if (!focused) {
                    navigation.retainHeaderFocus = wasRetaining
                    navigation.drawerOpen = false
                    drawer.setValue(DrawerValue.Closed)
                }
                focused
            }
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            drawer.setValue(DrawerValue.Closed)
            navigation.drawerOpen = false
            navigation.headerFocused = false
            navigation.retainHeaderFocus = false
            pendingDestination = null
            returnToSavedContent = false
            handoffAttempt = 0
            failedDestination = null
        }
    }
    LaunchedEffect(
        enabled, current, pendingDestination, navigation.contentTargetRevision,
        returnToSavedContent, handoffAttempt, failedDestination,
    ) {
        if (!enabled) return@LaunchedEffect
        val enteringDestination = pendingDestination != null && current == pendingDestination
        val returningToContent = handoffAttempt > 0 && returnToSavedContent
        val enteringCurrentPage = handoffAttempt > 0 && !returnToSavedContent && pendingDestination == null
        if (!enteringDestination && !returningToContent && !enteringCurrentPage) return@LaunchedEffect
        if (enteringDestination && failedDestination == pendingDestination && handoffAttempt == 0) {
            return@LaunchedEffect
        }
        // A new page may register its focus requester after loading. Leave the
        // overlay untouched until a requester for the current page is available.
        if (!returningToContent && !navigation.hasCurrentContentTarget()) return@LaunchedEffect

        // The modal layer blocks focus in its content. Close it for one frame,
        // then try the saved child or the destination's first focus target.
        handingOffFocus = true
        try {
            navigation.restoringContentFocus = returningToContent
            drawer.setValue(DrawerValue.Closed)
            navigation.drawerOpen = false
            withFrameNanos { }
            var handedOff = false
            for (attempt in 0 until FOCUS_HANDOFF_RETRIES) {
                if (attempt > 0) withFrameNanos { }
                handedOff = if (returningToContent) {
                    // Keep the scroll spec suppressed for every restore attempt.
                    // A late focus-restorer success must not inherit the fallback
                    // path's normal bring-into-view behavior.
                    navigation.restoringContentFocus = true
                    val restored = runCatching { navigation.contentFocus.restoreFocusedChild() }.getOrDefault(false)
                    if (restored) true else {
                        // A removed item or first entry needs the page's default
                        // target, including its normal bring-into-view behavior.
                        navigation.restoringContentFocus = false
                        navigation.enterContent()
                    }
                } else {
                    navigation.enterContent()
                }
                if (handedOff) break
            }
            if (handedOff) {
                if (navigation.restoringContentFocus) repeat(2) { withFrameNanos { } }
                finishClose()
            } else {
                // Failed requests must not leave focus lost behind a closed modal.
                // Reopen it and restore the selected drawer item for another try.
                drawer.setValue(DrawerValue.Open)
                navigation.retainHeaderFocus = true
                withFrameNanos { }
                runCatching { navigation.selectedTabFocus.requestFocus() }
                navigation.drawerOpen = true
                failedDestination = pendingDestination.takeIf { enteringDestination }
                returnToSavedContent = false
                handoffAttempt = 0
            }
        } finally {
            navigation.restoringContentFocus = false
            handingOffFocus = false
        }
    }
    ModalNavigationDrawer(
        modifier = modifier.fillMaxSize(),
        drawerState = drawer,
        scrimBrush = SolidColor(NovumPalette.Scrim),
        drawerContent = { value ->
            if (enabled) {
                val open = value == DrawerValue.Open
                SideEffect { navigation.drawerOpen = open }
                Column(
                    modifier = Modifier.fillMaxHeight()
                        .width(if (open) 256.dp else NovumNavigationRailWidth)
                        .background(if (open) NovumPalette.PanelOverlay else NovumPalette.Ink)
                        .testTag("modal-navigation-rail")
                        .padding(horizontal = 12.dp, vertical = 16.dp)
                        .onFocusChanged {
                            if (!open) navigation.drawerOpen = false
                            navigation.headerFocused = it.hasFocus
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                (event.key == Key.Back || event.key == Key.DirectionRight)) {
                                if (event.nativeKeyEvent.repeatCount == 0) close()
                                true
                            } else false
                        }
                        .focusProperties { onExit = {
                            if (open && navigation.drawerOpen && navigation.retainHeaderFocus &&
                                !handingOffFocus) cancelFocusChange()
                        } }
                        .focusGroup(),
                ) {
                    Box(
                        Modifier.height(52.dp).fillMaxWidth(),
                        contentAlignment = if (open) Alignment.CenterStart else Alignment.Center,
                    ) {
                        if (open) NovumBrandLockup(height = 28.dp, modifier = Modifier.padding(start = 14.dp))
                        else NovumBrandMark(height = 32.dp)
                    }
                    DrawerDestination(
                        target = NovumNavTab.Search, current = current, navigation = navigation,
                        focus = itemFocus.getValue(NovumNavTab.Search), onSelect = ::select,
                    )
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    ) {
                        items.filter { it != NovumNavTab.Search && it != NovumNavTab.Settings }
                            .forEach { target ->
                                DrawerDestination(
                                    target = target, current = current, navigation = navigation,
                                    focus = itemFocus.getValue(target), onSelect = ::select,
                                )
                            }
                    }
                    DrawerDestination(
                        target = NovumNavTab.Settings, current = current, navigation = navigation,
                        focus = itemFocus.getValue(NovumNavTab.Settings), onSelect = ::select,
                    )
                }
            }
        },
        content = content,
    )
}

@Composable
private fun NavigationDrawerScope.DrawerDestination(
    target: NovumNavTab,
    current: NovumNavTab,
    navigation: NovumTabNavigationState,
    focus: FocusRequester,
    onSelect: (NovumNavTab) -> Unit,
) {
    val label = drawerLabel(target)
    NavigationDrawerItem(
        selected = current == target,
        onClick = { onSelect(target) },
        leadingContent = { Icon(drawerIcon(target), null) },
        modifier = Modifier.focusRequester(focus)
            .then(if (target == current) Modifier.focusRequester(navigation.selectedTabFocus) else Modifier)
            .semantics { contentDescription = label },
        colors = drawerItemColors(),
    ) { Text(label, style = NovumType.ButtonLg, maxLines = 1) }
}

@Composable
private fun drawerItemColors() = NavigationDrawerItemDefaults.colors(
    containerColor = Color.Transparent,
    contentColor = NovumPalette.Paper,
    inactiveContentColor = NovumPalette.PaperMuted,
    selectedContainerColor = NovumPalette.RowSelected,
    selectedContentColor = NovumPalette.Paper,
    focusedContainerColor = NovumPalette.Paper,
    focusedContentColor = NovumPalette.Ink,
    focusedSelectedContainerColor = NovumPalette.Paper,
    focusedSelectedContentColor = NovumPalette.Ink,
)

@Composable
private fun drawerLabel(tab: NovumNavTab): String = stringResource(when (tab) {
    NovumNavTab.Home -> R.string.top_nav_home
    NovumNavTab.Libraries -> R.string.library_title
    NovumNavTab.Favorites -> R.string.top_nav_favorites
    NovumNavTab.Calendar -> R.string.top_nav_calendar
    NovumNavTab.WatchParty -> R.string.top_nav_watch_party
    NovumNavTab.Search -> R.string.top_nav_search
    NovumNavTab.Settings -> R.string.top_nav_settings
})

private fun drawerIcon(tab: NovumNavTab) = when (tab) {
    NovumNavTab.Home -> NovumIcons.Home
    NovumNavTab.Libraries -> NovumIcons.Library
    NovumNavTab.Favorites -> NovumIcons.Favorite
    NovumNavTab.Calendar -> NovumIcons.Calendar
    NovumNavTab.WatchParty -> NovumIcons.WatchParty
    NovumNavTab.Search -> NovumIcons.Search
    NovumNavTab.Settings -> NovumIcons.Settings
}

private const val FOCUS_HANDOFF_RETRIES = 3
