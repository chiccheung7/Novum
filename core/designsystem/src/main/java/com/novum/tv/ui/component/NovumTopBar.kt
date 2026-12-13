package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.isActive
import java.util.Date
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** The header and page content share one focus owner and one scroll position. */
@Composable
fun NovumBrowseHeader(
    current: NovumNavTab,
    onNavigateTab: (NovumNavTab) -> Unit,
    nativeFeaturesAvailable: Boolean,
    modifier: Modifier = Modifier,
) {
    val navigation = checkNotNull(LocalNovumTabNavigation.current)
    // Back can change the selected page without a horizontal key on the row.
    // Don't interrupt a held key that has already moved beyond that page.
    LaunchedEffect(current) {
        withFrameNanos { }
        if (navigation.retainHeaderFocus && (navigation.pendingTab == null || navigation.pendingTab == current)) {
            navigation.selectedTabFocus.requestFocus()
        }
    }
    NovumTopBar(
        current = current,
        onNavigateTab = onNavigateTab,
        showCalendar = nativeFeaturesAvailable,
        showWatchParty = nativeFeaturesAvailable,
        selectedTabFocus = navigation.selectedTabFocus,
        modifier = modifier.novumTabScrollOffset()
            .background(HeaderShade)
            .padding(horizontal = NovumDimens.SafeHorizontal)
            .padding(top = NovumDimens.SafeVertical / 2, bottom = 16.dp),
    )
}

private val HeaderShade = Brush.verticalGradient(
    0f to NovumPalette.Scrim,
    0.48f to NovumPalette.Ink.copy(alpha = 0.42f),
    1f to Color.Transparent,
)

/** Only the clock recomposes at a minute boundary. Pause while the app is in the background. */
@Composable
private fun HeaderClock() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    fun localTime() = android.text.format.DateFormat.getTimeFormat(context).format(Date())
    val time by produceState(initialValue = localTime(), context, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = localTime()
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }
    Text(time, style = NovumType.CardTitle, color = NovumPalette.Paper, maxLines = 1,
        modifier = Modifier.testTag("novum-header-clock"))
}

/** Shared TV tab row. Left/Right opens the focused page; Down/OK enters its content. */
@Composable
fun NovumTopBar(
    current: NovumNavTab,
    onNavigateTab: (NovumNavTab) -> Unit,
    modifier: Modifier = Modifier,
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
    // Stable requester nodes survive page transitions while the selected entry binding changes.
    val tabFocus = remember { NovumNavTab.entries.associateWith { FocusRequester() } }
    val tabEntryFocus = remember { NovumNavTab.entries.associateWith { FocusRequester() } }
    // A child page keeps its source tab when focus first returns to the row.
    // Remember focus choices synchronously so reversing before recomposition
    // can still return from a newly requested tab to that source destination.
    var latestRequestedTab by remember(currentTabIsPage) { mutableStateOf(current) }
    var repeatNavigation by remember { mutableStateOf(false) }
    var pendingNavigation by remember { mutableStateOf<Job?>(null) }
    val navigate by rememberUpdatedState(onNavigateTab)
    val currentPage by rememberUpdatedState(current)
    LaunchedEffect(current) {
        if (navigation?.pendingTab == current) navigation.pendingTab = null
        if (navigation?.pendingTab == null) latestRequestedTab = current
    }
    val enterCurrentContent = {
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
    val enterContent: () -> Unit = {
        if (repeatNavigation && latestRequestedTab != currentPage) {
            // Down/OK commits the focused tab even before the repeat debounce
            // expires; never hand focus to the old page under that tab.
            val target = latestRequestedTab
            pendingNavigation?.cancel()
            navigation?.pendingTab = target
            navigate(target)
            pendingNavigation = scope.launch {
                repeat(60) {
                    withFrameNanos { }
                    if (currentPage == target) {
                        if (navigation?.active == true) {
                            if (navigation.enterContent()) return@launch
                        } else {
                            enterCurrentContent()
                            return@launch
                        }
                    }
                }
            }
        } else enterCurrentContent()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { state ->
                if (!state.hasFocus) {
                    pendingNavigation?.cancel()
                    navigation?.pendingTab = null
                    repeatNavigation = false
                }
                if (navigation != null && navigation.headerFocused != state.hasFocus) {
                    navigation.headerFocused = state.hasFocus
                    if (state.hasFocus) scope.launch { navigation.revealHeader() }
                }
            }
            .onPreviewKeyEvent { event ->
                // A horizontal key in this row explicitly chooses a page. A
                // default focus assignment after content disappears does not.
                if (event.key == Key.Back && event.type == KeyEventType.KeyDown) {
                    pendingNavigation?.cancel()
                    navigation?.pendingTab = null
                }
                if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
                    if (event.type == KeyEventType.KeyDown) {
                        navigation?.retainHeaderFocus = true
                        repeatNavigation = event.nativeKeyEvent.repeatCount > 0
                        if (!repeatNavigation) {
                            pendingNavigation?.cancel()
                            navigation?.pendingTab = null
                        }
                    } else if (event.type == KeyEventType.KeyUp && repeatNavigation) {
                        pendingNavigation?.cancel()
                        // At the row boundary extra repeats cannot fire onFocus.
                        // Commit the final focused tab even if its job completed
                        // or was cancelled while the native key was still held.
                        navigate(latestRequestedTab)
                    }
                }
                false
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        NovumBrandLockup(height = 28.dp)
        Spacer(Modifier.width(14.dp))
        TabRow(
            modifier = Modifier.weight(1f),
            selectedTabIndex = tabs.indexOf(current).coerceAtLeast(0),
            containerColor = Color.Transparent,
            contentColor = NovumPalette.Paper,
            separator = { Spacer(Modifier.width(4.dp)) },
            indicator = { positions, hasFocus ->
                // Inside the tabs, a solid focus pill replaces the resting underline.
                if (hasFocus) positions.getOrNull(tabs.indexOf(latestRequestedTab))?.let { position ->
                    // The stock spring follows ordinary presses. During a held
                    // key the capsule follows actual focus in the same frame,
                    // instead of leaving a white trail across intermediate tabs.
                    key(if (repeatNavigation) latestRequestedTab else null) {
                        TabRowDefaults.PillIndicator(
                            currentTabPosition = position,
                            doesTabRowHaveFocus = hasFocus,
                            activeColor = NovumPalette.Paper,
                            inactiveColor = Color.Transparent,
                        )
                    }
                }
            },
        ) {
            tabs.forEachIndexed { index, target ->
                key(target) {
                    val label = when (target) {
                        NovumNavTab.Home -> stringResource(R.string.top_nav_home)
                        NovumNavTab.Libraries -> stringResource(R.string.library_title)
                        NovumNavTab.Favorites -> stringResource(R.string.top_nav_favorites)
                        NovumNavTab.Calendar -> stringResource(R.string.top_nav_calendar)
                        NovumNavTab.WatchParty -> stringResource(R.string.top_nav_watch_party)
                        NovumNavTab.Search -> stringResource(R.string.top_nav_search)
                        NovumNavTab.Settings -> stringResource(R.string.top_nav_settings)
                    }
                    Tab(
                        selected = current == target,
                        onFocus = {
                            val automaticReturn = navigation?.let {
                                it.active && it.contentHadFocus && !it.retainHeaderFocus
                            } == true
                            if (automaticReturn) {
                                // A removed focused card can send default focus to Home.
                                // Let the replacement content acquire focus without
                                // navigating away or blocking its initial focus request.
                                if (current != target) scope.launch {
                                    withFrameNanos { }
                                    if (navigation.headerFocused && !navigation.retainHeaderFocus) {
                                        tabFocus.getValue(current).requestFocus()
                                    }
                                }
                            } else {
                                if (current != target || navigation?.contentHadFocus == true) {
                                    navigation?.retainHeaderFocus = true
                                }
                                // As in JetStream: focus chooses a page; DPAD Center enters it.
                                // The host ignores its current destination. Calling it for every
                                // focus event also handles a direction reversal before recomposition.
                                val previousRequest = latestRequestedTab
                                latestRequestedTab = target
                                if (currentTabIsPage || current != target || previousRequest != target) {
                                    pendingNavigation?.cancel()
                                    if (repeatNavigation) {
                                        navigation?.pendingTab = target
                                        // TabRow's official debounce example separates
                                        // immediate focus from expensive content loads.
                                        pendingNavigation = scope.launch {
                                            delay(140L)
                                            navigate(target)
                                        }
                                    } else navigate(target)
                                }
                            }
                        },
                        onClick = {
                            if (repeatNavigation && current != target) {
                                enterContent()
                            } else if (current != target || !currentTabIsPage) {
                                pendingNavigation?.cancel()
                                navigation?.retainHeaderFocus = true
                                navigate(target)
                            } else enterContent()
                        },
                        modifier = Modifier
                            .heightIn(min = tabHeight)
                            .focusRequester(tabFocus.getValue(target))
                            .focusRequester(
                                if (current == target && selectedTabFocus != null) selectedTabFocus
                                else tabEntryFocus.getValue(target),
                            )
                            .focusProperties {
                                up = FocusRequester.Cancel
                                if (index == 0) left = FocusRequester.Cancel
                                if (index == tabs.lastIndex) right = FocusRequester.Cancel
                            }
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.DirectionDown -> {
                                        enterContent()
                                        true
                                    }
                                    else -> false
                                }
                            }
                            .semantics {
                                contentDescription = label
                            },
                        colors = TabDefaults.pillIndicatorTabColors(
                            contentColor = NovumPalette.PaperMuted,
                            inactiveContentColor = NovumPalette.PaperMuted,
                            selectedContentColor = NovumPalette.Paper,
                            focusedContentColor = NovumPalette.Ink,
                            focusedSelectedContentColor = NovumPalette.Ink,
                        ),
                    ) {
                        Box(
                            modifier = Modifier.height(tabHeight).padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = NovumType.Button,
                                maxLines = 1,
                                modifier = Modifier.drawBehind {
                                    if (target == current && navigation?.headerFocused != true) {
                                        val y = size.height + 3.dp.toPx()
                                        drawLine(NovumPalette.Accent, Offset(0f, y), Offset(size.width, y),
                                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        HeaderClock()
    }
}

/** Display order is also the source of page transition direction. */
enum class NovumNavTab {
    Home,
    Libraries,
    Search,
    Favorites,
    Calendar,
    WatchParty,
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
