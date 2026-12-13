package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumBrandLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sufficientWidthKeepsTheMastersHorizontalRatioAndIntendedHeight() {
        mount { Box(Modifier.width(160.dp)) { NovumBrandLockup(height = 28.dp) } }

        val bounds = compose.onNodeWithTag("novum-brand-lockup").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(28f, bounds.height, .5f)
        assertEquals(28f * 489f / 130f, bounds.width, .5f)
        compose.onNodeWithTag("novum-brand-mark").assertDoesNotExist()
    }

    @Test
    fun narrowWidthDropsTheWordmarkWithoutSqueezingTheSymbol() {
        mount { Box(Modifier.width(44.dp)) { NovumBrandLockup(height = 28.dp) } }

        compose.onNodeWithTag("novum-brand-lockup").assertDoesNotExist()
        val mark = compose.onNodeWithTag("novum-brand-mark").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(28f, mark.height, .5f)
        assertEquals(28f * 54f / 51f, mark.width, .5f)
        assertTrue(mark.left >= 0f && mark.right <= 44f)
    }

    @Test
    fun evenVeryNarrowSlotsKeepTheMarksAspectRatioInsideTheirBounds() {
        mount { Box(Modifier.width(20.dp)) { NovumBrandLockup(height = 28.dp) } }

        val mark = compose.onNodeWithTag("novum-brand-mark").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("novum-brand-lockup").assertDoesNotExist()
        assertEquals(20f, mark.width, .5f)
        assertEquals(20f * 51f / 54f, mark.height, .5f)
    }

    @Test
    fun navigationUsesACenteredMarkWhenClosedAndOneHorizontalIdentityWhenExpanded() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        mount {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumNavigationDrawer(
                    current = NovumNavTab.Home, enabled = true, navigation = navigation,
                    onNavigate = {}, showCalendar = true, showWatchParty = true,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        val mark = compose.onNodeWithTag("novum-brand-mark").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(40f, mark.center.x, .5f)
        assertEquals(32f, mark.height, .5f)
        compose.onNodeWithTag("novum-brand-lockup").assertDoesNotExist()

        compose.runOnIdle { assertTrue(navigation.openDrawer()) }
        val horizontal = compose.onNodeWithTag("novum-brand-lockup").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(28f, horizontal.height, .5f)
        assertEquals(28f * 489f / 130f, horizontal.width, .5f)
        assertTrue(horizontal.left >= 12f && horizontal.right <= 244f)
        compose.onNodeWithTag("novum-brand-mark").assertDoesNotExist()
    }

    private fun mount(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme { content() }
            }
        }
    }
}
