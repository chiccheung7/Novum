package com.novum.tv.navigation

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
            HomeRoute to true,
            LibrariesRoute to true,
            FavoritesRoute to true,
            CalendarRoute to true,
            WatchPartyRoute to true,
            SearchRoute to true,
            SettingsRoute to true,
            DetailRoute("hero-item") to false,
            PersonRoute("person", "演员") to false,
            GridRoute("library", "媒体库") to false,
            PlayerRoute("hero-item") to false,
            LoginRoute() to false,
        ).forEach { (route, visible) ->
            composeRule.runOnIdle { nav.navigate(route) }
            composeRule.runOnIdle { assertEquals(route.toString(), visible, nav.currentDestination!!.showsBrowseNavigation()) }
        }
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
