package com.novum.tv.navigation

import android.app.Application
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class InitialContentReadinessTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var nav: NavHostController
    private lateinit var reportHomeReady: () -> Unit
    private var reports = 0

    @Test
    fun aRestoredDetailReportsWithoutReturningToHome() = verifyRestoredChild(DetailRoute("fixture"))

    @Test
    fun restoredSettingsReportWithoutReturningToHome() = verifyRestoredChild(SettingsRoute)

    @Test
    fun aRestoredPlayerReportsWithoutReturningToHome() = verifyRestoredChild(PlayerRoute("fixture"))

    @Test
    fun homeStillWaitsForItsActualContentAfterActivityStateRestoration() {
        val restoration = mount()
        composeRule.runOnIdle {
            assertTrue(nav.currentDestination!!.hasRoute<HomeRoute>())
            assertEquals(0, reports)
            reportHomeReady()
            reportHomeReady()
        }
        composeRule.runOnIdle { assertEquals(1, reports) }

        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.runOnIdle {
            assertTrue(nav.currentDestination!!.hasRoute<HomeRoute>())
            // A previous Activity's completed report must not make this Home ready.
            assertEquals(1, reports)
            reportHomeReady()
        }
        composeRule.runOnIdle { assertEquals(2, reports) }
    }

    @Test
    fun aChildWaitsForResumedAndANewFrameThenReportsOnlyOnce() {
        val state = mutableStateOf(Lifecycle.State.STARTED)
        mount(destinationState = { state.value })
        composeRule.runOnIdle { nav.navigate(SettingsRoute) }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.runOnIdle { assertEquals(0, reports) }

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { state.value = Lifecycle.State.RESUMED }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { assertEquals(0, reports) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, reports) }
        composeRule.runOnIdle { state.value = Lifecycle.State.STARTED }
        composeRule.runOnIdle { state.value = Lifecycle.State.RESUMED }
        composeRule.runOnIdle { reportHomeReady() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, reports) }
    }

    private fun verifyRestoredChild(route: Any) {
        val restoration = mount()
        composeRule.runOnIdle {
            assertEquals(0, reports)
            nav.navigate(route)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, reports) }
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(!nav.currentDestination!!.hasRoute<HomeRoute>())
            assertEquals(2, reports)
        }
    }

    private fun mount(destinationState: (() -> Lifecycle.State)? = null): StateRestorationTester {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            nav = rememberNavController()
            val entry by nav.currentBackStackEntryAsState()
            val state = entry?.let { current ->
                key(current.id) {
                    val currentState by current.lifecycle.currentStateFlow.collectAsState()
                    currentState
                }
            } ?: Lifecycle.State.INITIALIZED
            val report = rememberInitialContentReadyReporter(
                entry = entry, destinationState = destinationState?.invoke() ?: state,
                onContentReady = { reports++ },
            )
            SideEffect { reportHomeReady = report }
            NavHost(
                navController = nav, startDestination = HomeRoute,
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { ExitTransition.None },
            ) {
                composable<HomeRoute> { Text("pending-home") }
                composable<DetailRoute> { Text("detail") }
                composable<SettingsRoute> { Text("settings") }
                composable<PlayerRoute> { Text("player") }
            }
        }
        composeRule.waitForIdle()
        return restoration
    }
}
