package com.novum.tv.ui.component

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Text
import com.novum.tv.model.MediaItem
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class PosterGridReturnFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var navigation: NavHostController
    private lateinit var tabNavigation: NovumTabNavigationState
    private var items by mutableStateOf(mediaItems())
    private var loadMoreCalls = 0

    @Test
    fun returningFromDetailRestoresTheOpenedPosterAndItsViewport() {
        mount(focusOnEnter = true)
        val before = openPoster30()
        compose.runOnIdle { navigation.popBackStack() }
        assertPoster30Returned(before)
    }

    @Test
    fun searchKeepsInitialFieldFocusButReturnsFromDetailToTheOpenedPoster() {
        mount(focusOnEnter = false)
        compose.onNodeWithContentDescription("搜索输入").assertIsFocused()
        val before = openPoster30()
        compose.runOnIdle { navigation.popBackStack() }
        assertPoster30Returned(before)
    }

    @Test
    fun aRemovedPosterReturnsToTheNearestRemainingPoster() {
        mount(focusOnEnter = true)
        openPoster30()
        compose.runOnIdle { items = items.filterNot { it.id == "30" }; navigation.popBackStack() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("条目 31").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun returnedPosterRemainsAvailableWhenOpeningAndClosingTheDrawer() {
        mount(focusOnEnter = true, withDrawer = true)
        val before = openPoster30()
        compose.runOnIdle { navigation.popBackStack() }
        assertPoster30Returned(before)
        compose.runOnIdle { assertTrue(tabNavigation.hasCurrentContentTarget()) }
        compose.onNodeWithContentDescription("条目 30")
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithContentDescription("首页").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        assertPoster30Returned(before)
        compose.runOnIdle { assertFalse(tabNavigation.drawerOpen); assertEquals(0, loadMoreCalls) }
    }

    @Test
    fun emptyReturnWaitsForContentInsteadOfRegisteringAStaleCard() {
        mount(focusOnEnter = true, withDrawer = true)
        openPoster30()
        compose.runOnIdle { items = emptyList(); navigation.popBackStack() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("条目 30").assertDoesNotExist()
        compose.runOnIdle { assertFalse(tabNavigation.hasCurrentContentTarget()) }
        compose.runOnIdle { items = mediaItems().take(1) }
        compose.onNodeWithContentDescription("条目 0").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertTrue(tabNavigation.hasCurrentContentTarget()) }
    }

    @Test
    fun returnedGridCanReenterContentAfterMovingAndDeletingAnotherPoster() {
        mount(focusOnEnter = true, withDrawer = true)
        openPoster30()
        compose.runOnIdle { navigation.popBackStack() }
        compose.mainClock.advanceTimeBy(700)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.onNodeWithContentDescription("条目 60")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithContentDescription("首页").assertIsFocused()
        compose.runOnIdle { items = items.filterNot { it.id == "60" } }
        compose.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("条目 61").assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { assertFalse(tabNavigation.drawerOpen) }
    }

    private fun mount(focusOnEnter: Boolean, withDrawer: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                        navigation = rememberNavController()
                        val entry by navigation.currentBackStackEntryAsState()
                        val atGrid = entry?.destination?.route == "grid"
                        tabNavigation = remember { NovumTabNavigationState().apply { modalDrawer = true } }
                        SideEffect {
                            tabNavigation.active = atGrid
                            tabNavigation.headerAvailable = atGrid
                            tabNavigation.scrollOwner = entry
                        }
                        val host: @Composable () -> Unit = {
                        NavHost(navigation, startDestination = "grid") {
                            composable("grid") {
                                Column(Modifier.fillMaxSize()
                                    .padding(start = if (withDrawer) NovumNavigationRailWidth else 0.dp)
                                    .novumTabContentFocus()) {
                                    if (!focusOnEnter) {
                                        val field = remember { FocusRequester() }
                                        NovumInitialFocus(field)
                                        NovumTextField("", {}, "搜索输入", modifier = Modifier.focusRequester(field))
                                    }
                                    PosterGrid(
                                        items = items, onLoadMore = { loadMoreCalls++ }, focusOnEnter = focusOnEnter,
                                        onOpenDetail = { navigation.navigate("detail") },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            composable("detail") {
                                NovumButton(onClick = { navigation.popBackStack() }) { Text("作品详情") }
                            }
                        }
                        }
                        CompositionLocalProvider(LocalNovumTabNavigation provides tabNavigation.takeIf { withDrawer }) {
                            if (withDrawer) {
                                NovumNavigationDrawer(
                                    current = NovumNavTab.Home, enabled = atGrid, navigation = tabNavigation,
                                    onNavigate = {}, showCalendar = true, showWatchParty = true, content = host,
                                )
                            } else host()
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun openPoster30(): Rect {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        val card = compose.onNodeWithContentDescription("条目 30")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(700)
        val before = card.fetchSemanticsNode().boundsInRoot
        card.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("作品详情").assertIsDisplayed()
        return before
    }

    private fun assertPoster30Returned(before: Rect) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        val after = compose.onNodeWithContentDescription("条目 30").assertIsFocused().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals("The grid keeps its original horizontal viewport", before.left, after.left, 1f)
        assertEquals("The grid keeps its original vertical viewport", before.top, after.top, 1f)
    }

    private companion object {
        fun mediaItems() = List(90) { MediaItem("$it", "条目 $it", "Movie", null, null, null, null) }
    }
}
