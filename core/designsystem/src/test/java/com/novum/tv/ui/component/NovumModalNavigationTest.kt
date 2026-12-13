package com.novum.tv.ui.component

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.tv.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class NovumModalNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchAndSettingsAnchorTheCenteredMainDestinations() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        compose.setContent {
            NovumTheme {
                NovumNavigationDrawer(
                    current = NovumNavTab.Home, enabled = true, navigation = navigation,
                    onNavigate = {}, showCalendar = true, showWatchParty = true,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.runOnIdle { navigation.openDrawer() }
        val search = compose.onNodeWithContentDescription("搜索").fetchSemanticsNode().boundsInRoot
        val settings = compose.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithContentDescription("首页").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithContentDescription("同播").fetchSemanticsNode().boundsInRoot
        assertTrue("Main destinations have breathing room below Search", first.top > search.bottom)
        assertTrue("Settings remains separate from main destinations", last.bottom < settings.top)
        assertEquals((search.bottom + settings.top) / 2f, (first.top + last.bottom) / 2f, 2f)
    }

    @Test
    @Config(qualifiers = "w600dp-h338dp-land-mdpi")
    fun largeFontMainDestinationsScrollWhileSearchAndSettingsStayAnchored() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    NovumNavigationDrawer(
                        current = NovumNavTab.Home, enabled = true, navigation = navigation,
                        onNavigate = {}, showCalendar = true, showWatchParty = true,
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.runOnIdle { navigation.openDrawer() }
        val searchBefore = compose.onNodeWithContentDescription("搜索").fetchSemanticsNode().boundsInRoot
        val settingsBefore = compose.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInRoot
        listOf("首页", "媒体库", "收藏", "日历").forEach { label ->
            compose.onNodeWithContentDescription(label).assertIsFocused()
                .performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        }
        val last = compose.onNodeWithContentDescription("同播").assertIsFocused().assertIsDisplayed()
        val lastBounds = last.fetchSemanticsNode().boundsInRoot
        assertTrue(lastBounds.top >= searchBefore.bottom && lastBounds.bottom <= settingsBefore.top)
        assertEquals(searchBefore, compose.onNodeWithContentDescription("搜索").fetchSemanticsNode().boundsInRoot)
        assertEquals(settingsBefore, compose.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInRoot)
        last.performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        compose.onNodeWithContentDescription("设置").assertIsFocused().assertIsDisplayed()
    }

    @Test fun leftBoundaryOpensModalFocusDoesNotNavigateAndRightRestoresTheSameContent() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        val content = FocusRequester()
        val choices = mutableListOf<NovumNavTab>()
        compose.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    NovumNavigationDrawer(
                        current = NovumNavTab.Home, enabled = true, navigation = navigation,
                        onNavigate = { choices += it }, showCalendar = true, showWatchParty = true,
                    ) {
                        Column(Modifier.fillMaxSize().padding(start = NovumNavigationRailWidth)
                            .novumTabContentFocus()) {
                            Text("first-content", Modifier.height(80.dp).focusable())
                            Text("remembered-content", Modifier.height(80.dp).focusRequester(content).focusable())
                        }
                    }
                }
            }
        }
        compose.runOnIdle { content.requestFocus() }
        val before = compose.onNodeWithText("remembered-content").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("remembered-content").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_LEFT))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("首页").assertIsFocused()
        compose.onNodeWithContentDescription("首页").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        compose.onNodeWithContentDescription("媒体库").assertIsFocused()
        compose.runOnIdle { assertTrue(choices.isEmpty()); assertTrue(navigation.drawerOpen) }
        compose.onNodeWithTag("modal-navigation-rail").assertWidthIsEqualTo(256.dp)
        assertEquals(before, compose.onNodeWithText("remembered-content").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("媒体库").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        compose.onNodeWithText("remembered-content").assertIsFocused()
        compose.onNodeWithTag("modal-navigation-rail").assertWidthIsEqualTo(NovumNavigationRailWidth)
        compose.runOnIdle { assertFalse(navigation.drawerOpen) }
    }

    @Test fun onlyConfirmationSelectsADestinationAndModalRootsReserveNoTopBarInset() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        var chosen: NovumNavTab? = null
        var inset = (-1).dp
        compose.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                inset = novumTabContentInset()
                NovumTheme {
                    NovumNavigationDrawer(
                        current = NovumNavTab.Home, enabled = true, navigation = navigation,
                        onNavigate = { chosen = it }, showCalendar = true, showWatchParty = true,
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.runOnIdle { navigation.openDrawer() }
        compose.onNodeWithContentDescription("首页").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        compose.runOnIdle { assertNull(chosen); assertEquals(0.dp, inset) }
        compose.onNodeWithContentDescription("媒体库").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(NovumNavTab.Libraries, chosen) }
    }

    @Test fun selectionRetainsDrawerFocusUntilTheCurrentPagesInitialTargetMounts() {
        val oldPage = PageOwner()
        val newPage = PageOwner()
        val navigation = NovumTabNavigationState().apply {
            modalDrawer = true
            active = true
            scrollOwner = oldPage
        }
        var current by mutableStateOf(NovumNavTab.Home)
        var loaded by mutableStateOf(false)
        var newFocusEntries = 0
        val choices = mutableListOf<NovumNavTab>()
        compose.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    NovumNavigationDrawer(
                        current = current, enabled = true, navigation = navigation,
                        onNavigate = {
                            choices += it
                            current = it
                            navigation.scrollOwner = newPage
                        },
                        showCalendar = true, showWatchParty = true,
                    ) {
                        Column(Modifier.fillMaxSize().padding(start = NovumNavigationRailWidth)
                            .novumTabContentFocus()) {
                            // NavHost keeps the outgoing destination composed throughout
                            // the transition. Its registered target must never win.
                            CompositionLocalProvider(LocalLifecycleOwner provides oldPage) {
                                val focus = remember { FocusRequester() }
                                NovumInitialFocus(focus)
                                Text("outgoing-content", Modifier.focusRequester(focus).focusable())
                            }
                            if (current == NovumNavTab.Libraries && loaded) {
                                CompositionLocalProvider(LocalLifecycleOwner provides newPage) {
                                    val focus = remember { FocusRequester() }
                                    NovumInitialFocus(focus)
                                    Text("incoming-content", Modifier.focusRequester(focus)
                                        .onFocusChanged { if (it.isFocused) newFocusEntries++ }
                                        .focusable())
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("outgoing-content").assertIsFocused()
        compose.onNodeWithText("outgoing-content").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_LEFT))
        compose.onNodeWithContentDescription("首页").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        compose.onNodeWithContentDescription("媒体库").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(listOf(NovumNavTab.Libraries), choices)
            assertEquals(newPage, navigation.scrollOwner)
            assertTrue(navigation.retainHeaderFocus)
            assertTrue(navigation.drawerOpen)
        }
        compose.onNodeWithContentDescription("媒体库").assertIsFocused()
        compose.onNodeWithText("outgoing-content").assertIsNotFocused()

        // Simulate a loading page whose NovumInitialFocus registration happens
        // after the selection's initial frame retry window has finished.
        compose.runOnIdle { loaded = true }
        compose.waitForIdle()

        compose.onNodeWithText("incoming-content").assertIsFocused()
        compose.runOnIdle {
            assertFalse(navigation.retainHeaderFocus)
            assertFalse(navigation.drawerOpen)
            assertFalse(navigation.headerFocused)
            assertEquals(1, newFocusEntries)
        }
        // Returning to the drawer must not restart the new page's initial-focus
        // effect after it was successfully entered by the selection hand-off.
        compose.onNodeWithText("incoming-content").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_LEFT))
        compose.onNodeWithContentDescription("媒体库").assertIsFocused()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("媒体库").assertIsFocused()
        compose.runOnIdle { assertEquals(1, newFocusEntries) }
    }

    @Test fun disablingNavigationClearsAllModalFocusFlags() {
        val navigation = NovumTabNavigationState().apply { modalDrawer = true; active = true }
        var enabled by mutableStateOf(true)
        compose.setContent {
            NovumTheme {
                NovumNavigationDrawer(
                    current = NovumNavTab.Home, enabled = enabled, navigation = navigation,
                    onNavigate = {}, showCalendar = true, showWatchParty = true,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.runOnIdle {
            navigation.openDrawer()
        }
        compose.onNodeWithContentDescription("首页").assertIsFocused()
        compose.runOnIdle { enabled = false }
        compose.onNodeWithTag("modal-navigation-rail").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(navigation.drawerOpen)
            assertFalse(navigation.headerFocused)
            assertFalse(navigation.retainHeaderFocus)
        }
    }

    private class PageOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
    }

    private fun key(code: Int) = KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, code, 0))
}