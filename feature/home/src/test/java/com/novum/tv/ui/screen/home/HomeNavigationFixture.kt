package com.novum.tv.ui.screen.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumNavigationDrawer
import com.novum.tv.ui.component.NovumNavigationRailWidth
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.novumTabContentFocus

/** Mount the production modal host around a HomeContent fixture. */
@Composable
internal fun HomeNavigationFixture(
    initialDrawerFocus: Boolean = false,
    nativeFeatures: Boolean = false,
    onNavigate: (NovumNavTab) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val navigation = remember {
        NovumTabNavigationState().apply {
            active = true
            modalDrawer = true
            retainHeaderFocus = initialDrawerFocus
        }
    }
    CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
        NovumNavigationDrawer(
            current = NovumNavTab.Home,
            enabled = true,
            navigation = navigation,
            onNavigate = onNavigate,
            showCalendar = nativeFeatures,
            showWatchParty = nativeFeatures,
        ) {
            Box(
                Modifier.fillMaxSize().padding(start = NovumNavigationRailWidth)
                    .novumTabContentFocus(),
            ) { content() }
        }
    }
    LaunchedEffect(navigation) {
        if (initialDrawerFocus) {
            withFrameNanos { }
            navigation.selectedTabFocus.requestFocus()
        }
    }
}

internal const val HOME_CONTENT_FOCUS_TARGET = "轮播测试内容卡"

/** A real card outside the Hero action group, still inside Home's input boundary. */
internal fun HomeFeed.withContentFocusTarget(): HomeFeed = copy(
    resume = HomeRow(
        HOME_ROW_RESUME,
        listOf(HomeEntry("content-focus-target", HOME_CONTENT_FOCUS_TARGET, type = "Movie")),
    ),
)
