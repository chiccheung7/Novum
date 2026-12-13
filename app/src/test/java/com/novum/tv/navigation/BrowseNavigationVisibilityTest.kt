package com.novum.tv.navigation

import android.app.Application
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.novum.tv.ui.component.NovumNavTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BrowseNavigationVisibilityTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun navigationShowsOnRootTabsAndHidesOnChildPagesLoginAndPlayback() {
        val nav = setNavigationContent()
        composeRule.runOnIdle { assertEquals(true, nav.currentDestination!!.showsBrowseNavigation()) }
        listOf(
            Triple(HomeRoute, NovumNavTab.Home.ordinal, true),
            Triple(LibrariesRoute, NovumNavTab.Libraries.ordinal, true),
            Triple(FavoritesRoute, NovumNavTab.Favorites.ordinal, true),
            Triple(CalendarRoute, NovumNavTab.Calendar.ordinal, true),
            Triple(WatchPartyRoute, NovumNavTab.WatchParty.ordinal, true),
            Triple(SearchRoute, NovumNavTab.Search.ordinal, true),
            Triple(SettingsRoute, NovumNavTab.Settings.ordinal, true),
            Triple(DetailRoute("hero-item"), null, false),
            Triple(PersonRoute("person", "演员"), null, false),
            Triple(GridRoute("library", "媒体库"), null, false),
            Triple(PlayerRoute("hero-item"), null, false),
            Triple(LoginRoute(), null, false),
        ).forEach { (route, index, visible) ->
            composeRule.runOnIdle { nav.navigate(route) }
            composeRule.runOnIdle {
                assertEquals(route.toString(), index, nav.currentDestination!!.tabIndex())
                assertEquals(route.toString(), visible, nav.currentDestination!!.showsBrowseNavigation())
            }
        }
    }

    @Test
    fun returningFromDetailWaitsForTheRootsOwnLifecycleBeforeShowingItsNavigation() {
        lateinit var nav: NavHostController
        composeRule.setContent {
            nav = rememberNavController()
            val entry by nav.currentBackStackEntryAsState()
            val state = entry?.let {
                key(it.id) {
                    val lifecycleState by it.lifecycle.currentStateFlow.collectAsState()
                    lifecycleState
                }
            } ?: Lifecycle.State.INITIALIZED
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    NavHost(
                        nav, startDestination = HomeRoute,
                        enterTransition = { fadeIn(tween(300)) },
                        exitTransition = { fadeOut(tween(300)) },
                        popEnterTransition = { fadeIn(tween(300)) },
                        popExitTransition = { fadeOut(tween(300)) },
                    ) {
                        composable<HomeRoute> { Text("home-content") }
                        composable<DetailRoute> { Text("detail-content") }
                    }
                    if (entry?.destination?.showsBrowseNavigation() == true &&
                        shouldShowBrowseHeader(retainingHeader = false, destinationState = state)) {
                        Text("shared-header")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { nav.navigate(DetailRoute("hero-item")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("shared-header").assertDoesNotExist()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { nav.popBackStack() }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertTrue(nav.currentDestination!!.hasRoute<HomeRoute>()) }
        composeRule.onNodeWithText("shared-header").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("home-content").assertIsDisplayed()
        composeRule.onNodeWithText("shared-header").assertIsDisplayed()
    }

    @Test
    fun sourceTabReturnsToItsRootAndSwitchingTabsDoesNotRestoreTheDetail() {
        val nav = setNavigationContent()
        composeRule.runOnIdle { nav.navigate(DetailRoute("hero-item")) }
        composeRule.runOnIdle { nav.navigateBrowseTab(NovumNavTab.Home) }
        composeRule.runOnIdle {
            assertTrue(nav.currentDestination!!.hasRoute<HomeRoute>())
            nav.navigateBrowseTab(NovumNavTab.Libraries)
        }
        composeRule.runOnIdle { nav.navigate(DetailRoute("library-item")) }
        composeRule.runOnIdle { nav.navigate(PersonRoute("person", "演员")) }
        composeRule.runOnIdle { nav.navigateBrowseTab(NovumNavTab.Favorites) }
        composeRule.runOnIdle {
            assertTrue(nav.currentDestination!!.hasRoute<FavoritesRoute>())
            nav.navigateBrowseTab(NovumNavTab.Libraries)
        }
        composeRule.runOnIdle { assertTrue(nav.currentDestination!!.hasRoute<LibrariesRoute>()) }
    }

    private fun setNavigationContent(): NavHostController {
        lateinit var nav: NavHostController
        composeRule.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> {}
                composable<LibrariesRoute> {}
                composable<FavoritesRoute> {}
                composable<CalendarRoute> {}
                composable<WatchPartyRoute> {}
                composable<SearchRoute> {}
                composable<SettingsRoute> {}
                composable<DetailRoute> {}
                composable<PersonRoute> {}
                composable<GridRoute> {}
                composable<PlayerRoute> {}
                composable<LoginRoute> {}
            }
        }
        composeRule.waitForIdle()
        return nav
    }
}
