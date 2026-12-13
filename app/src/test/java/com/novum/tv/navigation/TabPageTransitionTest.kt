package com.novum.tv.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Text
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise the production transitions and typed navigation with one persistent TV tab row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class TabPageTransitionTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun focusSlidesPagesInBothDirectionsWithoutMovingTheTabRow() {
        val positions = mutableMapOf<NovumNavTab, Offset>()
        var barPosition = Offset.Zero
        composeRule.setContent {
            val controller = rememberNavController()
            val entry by controller.currentBackStackEntryAsState()
            val current = when (entry?.destination?.route) {
                LibrariesRoute::class.qualifiedName -> NovumNavTab.Libraries
                FavoritesRoute::class.qualifiedName -> NovumNavTab.Favorites
                CalendarRoute::class.qualifiedName -> NovumNavTab.Calendar
                WatchPartyRoute::class.qualifiedName -> NovumNavTab.WatchParty
                SearchRoute::class.qualifiedName -> NovumNavTab.Search
                SettingsRoute::class.qualifiedName -> NovumNavTab.Settings
                else -> NovumNavTab.Home
            }
            val navigation = remember { NovumTabNavigationState().apply { retainHeaderFocus = true } }
            SideEffect { navigation.active = true; navigation.scrollOwner = entry }
            LaunchedEffect(current) {
                withFrameNanos { }
                navigation.selectedTabFocus.requestFocus()
            }
            NovumTheme {
                CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                    Box(Modifier.fillMaxSize()) {
                        val page: @Composable (NovumNavTab) -> Unit = { tab ->
                            val focus = remember { FocusRequester() }
                            NovumInitialFocus(focus)
                            Column(Modifier.fillMaxSize().onGloballyPositioned {
                                positions[tab] = it.positionInRoot()
                            }.padding(top = 100.dp)) {
                                NovumButton(onClick = {}, modifier = Modifier.focusRequester(focus)) {
                                    Text("content-${tab.name}")
                                }
                            }
                        }
                        NavHost(controller, startDestination = HomeRoute) {
                            tabPage<HomeRoute> { page(NovumNavTab.Home) }
                            tabPage<LibrariesRoute> { page(NovumNavTab.Libraries) }
                            tabPage<FavoritesRoute> { page(NovumNavTab.Favorites) }
                            tabPage<CalendarRoute> { page(NovumNavTab.Calendar) }
                            tabPage<WatchPartyRoute> { page(NovumNavTab.WatchParty) }
                            tabPage<SearchRoute> { page(NovumNavTab.Search) }
                            tabPage<SettingsRoute> { page(NovumNavTab.Settings) }
                        }
                        NovumTopBar(
                            current = current,
                            onNavigateTab = controller::navigateBrowseTab,
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                            showWatchParty = true,
                            modifier = Modifier.onGloballyPositioned { barPosition = it.positionInRoot() },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        val labels = listOf("首页", "媒体库", "搜索", "收藏", "日历", "同播", "设置")
        val tabs = NovumNavTab.entries
        composeRule.mainClock.autoAdvance = false
        fun move(from: Int, to: Int) {
            val direction = if (to > from) 1 else -1
            composeRule.onNodeWithContentDescription(labels[from]).performKeyInput {
                pressKey(if (direction > 0) Key.DirectionRight else Key.DirectionLeft)
            }
            composeRule.mainClock.advanceTimeBy(128)
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription(labels[to]).assertIsFocused().assertIsSelected()
            composeRule.runOnIdle {
                assertTrue("Incoming page must slide from the selected direction", positions.getValue(tabs[to]).x * direction > 0f)
                assertTrue("Outgoing page must slide in the opposite direction", positions.getValue(tabs[from]).x * direction < 0f)
                assertEquals(Offset.Zero, barPosition)
            }
            composeRule.mainClock.advanceTimeBy(400)
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.runOnIdle { assertEquals(0f, positions.getValue(tabs[to]).x, 0.1f) }
            composeRule.mainClock.autoAdvance = false
        }
        (0 until tabs.lastIndex).forEach { move(it, it + 1) }
        (tabs.lastIndex downTo 1).forEach { move(it, it - 1) }
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("content-Home").assertIsFocused()
    }
}

private inline fun <reified T : Any> NavGraphBuilder.tabPage(noinline content: @Composable () -> Unit) {
    composable<T>(
        enterTransition = { tabEnterTransition(this) },
        exitTransition = { tabExitTransition(this) },
        popEnterTransition = { tabEnterTransition(this) },
        popExitTransition = { tabExitTransition(this) },
    ) { content() }
}
