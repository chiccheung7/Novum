package com.novum.tv.navigation

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AuthenticationNavigationTest {
    @get:Rule val composeRule = createComposeRule()
    @Test fun logoutDiscardsSavedTabsAndTheirAccountViewModels() = verifyReset(false)
    @Test fun reauthenticationDiscardsSavedTabsAndTheirAccountViewModels() = verifyReset(true)

    private fun verifyReset(reauthenticate: Boolean) {
        lateinit var nav: NavHostController
        composeRule.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> {}
                composable<CalendarRoute> {}
                composable<SettingsRoute> {}
                composable<FavoritesRoute> {}
                composable<LibrariesRoute> {}
                composable<WatchPartyRoute> {}
                composable<SearchRoute> {}
                composable<LoginRoute> {}
            }
        }
        lateinit var home: AccountModel
        lateinit var calendar: AccountModel
        lateinit var settings: AccountModel
        composeRule.runOnIdle {
            home = accountModel(nav)
            nav.navigate(CalendarRoute)
        }
        composeRule.runOnIdle {
            calendar = accountModel(nav)
            nav.navigate(SettingsRoute) { popUpTo(HomeRoute) { saveState = true } }
        }
        composeRule.runOnIdle {
            settings = accountModel(nav)
            nav.navigate(HomeRoute) { popUpTo(HomeRoute) { saveState = true }; launchSingleTop = true }
        }
        composeRule.runOnIdle {
            assertFalse(calendar.cleared)
            assertFalse(settings.cleared)
            nav.resetForAuthentication(reauthenticate)
        }
        // Let NavHost finish the outgoing transition and release its active ViewModels.
        composeRule.runOnIdle {
            assertEquals(reauthenticate, nav.currentBackStackEntry!!.toRoute<LoginRoute>().reauthenticate)
            assertTrue(home.cleared)
            assertTrue(calendar.cleared)
            assertTrue(settings.cleared)
            nav.navigate(HomeRoute) { popUpTo<LoginRoute> { inclusive = true } }
        }
        composeRule.runOnIdle {
            assertNull(nav.previousBackStackEntry)
            nav.navigate(CalendarRoute) { restoreState = true }
        }
        composeRule.runOnIdle {
            assertNotSame(calendar, accountModel(nav))
            nav.navigate(SettingsRoute) { popUpTo(HomeRoute) { saveState = true }; restoreState = true }
        }
        composeRule.runOnIdle {
            assertNotSame(settings, accountModel(nav))
        }
    }

    private fun accountModel(nav: NavHostController): AccountModel =
        ViewModelProvider(nav.currentBackStackEntry!!, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AccountModel() as T
        })[AccountModel::class.java]

    private class AccountModel : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }
}
