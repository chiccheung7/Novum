package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Shared TV tab row. Left/Right opens the focused page; Down/OK enters its content. */
@Composable
fun NovumTopBar(
    current: NovumNavTab,
    onNavigateTab: (NovumNavTab) -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    showCalendar: Boolean = false,
    showWatchParty: Boolean = false,
    selectedTabFocus: FocusRequester? = null,
    contentFocus: FocusRequester? = null,
    currentTabIsPage: Boolean = true,
) {
    val focusManager = LocalFocusManager.current
    val navigation = LocalNovumTabNavigation.current
    val tabs = visibleNovumTabs(showCalendar, showWatchParty)
    val tabHeight = novumTabHeight()
    val scope = rememberCoroutineScope()
    // Every pill keeps the same two requester nodes when selection changes:
    // one for horizontal keys, and one for the shared selected-tab entry point.
    // Update the latter's requester in place rather than adding/removing modifiers.
    val tabFocus = remember { NovumNavTab.entries.associateWith { FocusRequester() } }
    val tabEntryFocus = remember { NovumNavTab.entries.associateWith { FocusRequester() } }
    val enterContent = {
        if (navigation?.active == true) {
            // During an animated page change, wait for the current page's target.
            navigation.enterContent()
        } else {
            val requested = contentFocus?.let {
                runCatching { it.requestFocus() }.getOrDefault(false)
            } == true
            if (!requested) focusManager.moveFocus(FocusDirection.Down)
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .onFocusChanged { state ->
                if (navigation != null && navigation.headerFocused != state.hasFocus) {
                    navigation.headerFocused = state.hasFocus
                    if (state.hasFocus) scope.launch { navigation.revealHeader() }
                }
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        tabs.forEach { target ->
            val bringIntoView = remember(target) { BringIntoViewRequester() }
            val label = when (target) {
                NovumNavTab.Home -> stringResource(R.string.top_nav_home)
                NovumNavTab.Libraries -> stringResource(R.string.library_title)
                NovumNavTab.Favorites -> stringResource(R.string.top_nav_favorites)
                NovumNavTab.Calendar -> stringResource(R.string.top_nav_calendar)
                NovumNavTab.WatchParty -> stringResource(R.string.top_nav_watch_party)
                NovumNavTab.Search -> stringResource(R.string.top_nav_search)
                NovumNavTab.Settings -> stringResource(R.string.top_nav_settings)
            }
            val icon = when (target) {
                NovumNavTab.Home -> NovumIcons.Home
                NovumNavTab.Libraries -> NovumIcons.Library
                NovumNavTab.Favorites -> NovumIcons.Favorite
                NovumNavTab.Calendar -> NovumIcons.Calendar
                NovumNavTab.WatchParty -> NovumIcons.WatchParty
                NovumNavTab.Search -> NovumIcons.Search
                NovumNavTab.Settings -> NovumIcons.Settings
            }
            Button(
                onClick = {
                    if (current != target || !currentTabIsPage) {
                        // Keep the row focused until the selected page is ready;
                        // Down (or OK on the current tab) hands focus to its content.
                        navigation?.retainHeaderFocus = true
                        onNavigateTab(target)
                    } else {
                        enterContent()
                    }
                },
                modifier = Modifier
                    .heightIn(min = tabHeight)
                    .bringIntoViewRequester(bringIntoView)
                    .focusRequester(tabFocus.getValue(target))
                    .focusRequester(
                        if (current == target && selectedTabFocus != null) selectedTabFocus
                        else tabEntryFocus.getValue(target),
                    )
                    .focusProperties { up = FocusRequester.Cancel }
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            scope.launch { bringIntoView.bringIntoView() }
                            // A selected pill may receive the window's initial focus;
                            // that must not suppress the page's own first-focus target.
                            // Key navigation below switches pages only after focus
                            // has reached the stable target node.
                            if (current != target || navigation?.contentHadFocus == true) {
                                navigation?.retainHeaderFocus = true
                            }
                        }
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                val step = if (event.key == Key.DirectionRight) 1 else -1
                                tabs.getOrNull(tabs.indexOf(target) + step)?.let { next ->
                                    navigation?.retainHeaderFocus = true
                                    if (tabFocus.getValue(next).requestFocus()) onNavigateTab(next)
                                }
                                // Do not let an edge key leave the row or also move focus.
                                true
                            }
                            Key.DirectionDown -> {
                                enterContent()
                                true
                            }
                            else -> false
                        }
                    }
                    .semantics {
                        contentDescription = label
                        selected = current == target
                    },
                shape = ButtonDefaults.shape(NovumShapes.Pill),
                scale = ButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                colors = ButtonDefaults.colors(
                    containerColor = if (current == target) NovumPalette.SurfaceHigh else Color.Transparent,
                    contentColor = NovumPalette.Paper,
                    focusedContainerColor = NovumPalette.Paper,
                    focusedContentColor = NovumPalette.Ink,
                    pressedContainerColor = NovumPalette.PaperPressed,
                    pressedContentColor = NovumPalette.Ink,
                ),
                contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 0.dp, bottom = 0.dp),
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, style = NovumType.Button, maxLines = 1)
            }
        }
    }
}

/** Display order is also the source of page transition direction. */
enum class NovumNavTab {
    Home,
    Libraries,
    Favorites,
    Calendar,
    WatchParty,
    Search,
    Settings,
}

fun visibleNovumTabs(showCalendar: Boolean, showWatchParty: Boolean): List<NovumNavTab> =
    NovumNavTab.entries.filter { tab ->
        (tab != NovumNavTab.Calendar || showCalendar) &&
            (tab != NovumNavTab.WatchParty || showWatchParty)
    }

/**
 * 浏览页面的统一骨架：全出血底色、安全区内容盒与返回路径。
 * 底部安全区由宿主或滚动容器二选一持有；顶部安全区由本骨架持有。
 *
 * @param contentHorizontalPadding 正文水平边距。
 * @param bottomPadding 页面级底部安全边距；滚动容器自带底部内边距时传 0.dp。
 * @param content 正文内容。
 */
@Composable
fun NovumContentScaffold(
    modifier: Modifier = Modifier,
    contentHorizontalPadding: Dp = NovumDimens.SafeHorizontal,
    bottomPadding: Dp = NovumDimens.SafeVertical,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize().background(NovumPalette.Ink)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(modifier = Modifier.height(
                if (LocalNovumTabNavigation.current?.active == true) {
                    novumVisibleTabContentInset()
                } else NovumDimens.SafeVertical,
            ))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = contentHorizontalPadding),
            ) {
                CompositionLocalProvider(LocalNovumCollapsingTabInset provides true) {
                    content()
                }
            }
            if (bottomPadding > 0.dp) {
                Spacer(modifier = Modifier.height(bottomPadding))
            }
        }
    }
}
