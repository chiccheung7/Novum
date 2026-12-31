package com.novum.tv.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class NovumTabScrollTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun contentInsetStopsRecomposingOnceTheTabsAreHidden() {
        val offset = mutableStateOf(300f)
        val navigation = NovumTabNavigationState().apply {
            registerScrollSource("page", TabScrollSource("page", { offset.value }, {}))
        }
        var compositions = 0
        var inset = 0.dp
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                val visible = novumVisibleTabContentInset()
                SideEffect { compositions++; inset = visible }
            }
        }
        composeRule.waitForIdle()
        val before = compositions
        composeRule.runOnIdle { offset.value = 400f }
        composeRule.waitForIdle()
        assertEquals(0.dp, inset)
        assertEquals(before, compositions)
        composeRule.runOnIdle { offset.value = 0f }
        composeRule.waitForIdle()
        assertTrue(inset > 0.dp)
    }

    @Test
    fun pageScrollReclaimsTheHeaderSpaceAndRestoresItAtTheTop() {
        val navigation = NovumTabNavigationState().apply { active = true }
        lateinit var scroll: ScrollState
        lateinit var scope: CoroutineScope
        var fullInsetPx = 0f
        var tabsTop = Float.NaN
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    scroll = rememberScrollState()
                    scope = rememberCoroutineScope()
                    fullInsetPx = with(LocalDensity.current) { novumTabContentInset().toPx() }
                    NovumTabScrollBinding(scroll)
                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumContentScaffold(
                            contentHorizontalPadding = 0.dp,
                            bottomPadding = 0.dp,
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Text("Page title", Modifier.testTag("page-title"))
                                Column(
                                    Modifier.weight(1f).verticalScroll(scroll).padding(bottom = novumTabScrollBottomInset()),
                                ) {
                                    repeat(30) { Text("Setting $it", Modifier.height(64.dp)) }
                                }
                            }
                        }
                        Box(
                            Modifier.requiredSize(800.dp, novumTabContentInset())
                                .novumTabScrollOffset()
                                .onGloballyPositioned { tabsTop = it.positionInRoot().y },
                        )
                    }
                }
            }
        }

        val top = { composeRule.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot.top }
        assertEquals("A page starts below the shared tabs", fullInsetPx, top(), 0.5f)
        assertEquals("Tabs start at the page's top", 0f, tabsTop, 0.5f)

        composeRule.runOnIdle { scope.launch { scroll.scrollTo(24) } }
        composeRule.waitForIdle()
        assertEquals("The title moves with the collapsing tabs", fullInsetPx - 24f, top(), 0.5f)
        assertEquals("Tabs move upward with the page", -24f, tabsTop, 0.5f)

        composeRule.runOnIdle { scope.launch { scroll.scrollTo(300) } }
        composeRule.waitForIdle()
        assertEquals("No fixed empty header area remains", 0f, top(), 0.5f)
        assertEquals("Tabs move fully above the visible page", -fullInsetPx, tabsTop, 0.5f)

        composeRule.runOnIdle { scope.launch { scroll.scrollTo(0) } }
        composeRule.waitForIdle()
        assertEquals("Returning to the top restores the tabs' space", fullInsetPx, top(), 0.5f)
        assertEquals("Returning to the top restores the tabs themselves", 0f, tabsTop, 0.5f)
    }

    @Test
    fun revealingAnIdleListAtTheTopSkipsMeasurementButResetsAPartialOffset() {
        val navigation = NovumTabNavigationState()
        val list = LazyListState()
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTabScrollBinding(list)
                LazyColumn(state = list, modifier = Modifier.height(180.dp)) {
                    items(8) { Box(Modifier.height(90.dp)) }
                }
            }
        }
        composeRule.runOnIdle {
            val original = list.layoutInfo
            runBlocking { navigation.revealHeader() }
            assertSame("An idle header reveal should reuse the current layout", original, list.layoutInfo)
            runBlocking {
                list.scrollToItem(0, 32)
                assertEquals(32, list.firstVisibleItemScrollOffset)
                navigation.revealHeader()
            }
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun aRestoredScrolledPageThatBindsLateReturnsToTopWhileTheHeaderIsFocused() {
        val navigation = NovumTabNavigationState().apply { headerFocused = true }
        val bindingReady = mutableStateOf(false)
        lateinit var scroll: ScrollState
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                scroll = rememberScrollState(initial = 300)
                if (bindingReady.value) NovumTabScrollBinding(scroll)
                Column(Modifier.requiredSize(960.dp, 540.dp).verticalScroll(scroll)) {
                    repeat(30) { Box(Modifier.height(64.dp)) }
                }
            }
        }
        composeRule.runOnIdle {
            assertEquals("The restored page initially keeps its saved scroll", 300, scroll.value)
            bindingReady.value = true
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("The late binding must reset the actual scroll state", 0, scroll.value)
            navigation.headerFocused = false
            assertEquals("Moving focus into the page keeps its tabs visible", 0f, navigation.scrollOffsetPx, 0f)
        }
    }

    @Test
    fun shortContentSettlesWhenHeaderCollapseChangesItsMaximumScroll() {
        val navigation = NovumTabNavigationState().apply { active = true }
        lateinit var scroll: ScrollState
        lateinit var scope: CoroutineScope
        var tabsTop = Float.NaN
        var contentBottom = Float.NaN
        var initialMaximum = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    scroll = rememberScrollState()
                    scope = rememberCoroutineScope()
                    NovumTabScrollBinding(scroll)
                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumContentScaffold(contentHorizontalPadding = 0.dp, bottomPadding = 0.dp) {
                            Column(
                                Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = novumTabScrollBottomInset()),
                            ) {
                                // Taller than the initial viewport below the tabs,
                                // but shorter than the fully expanded viewport.
                                Box(Modifier.height(499.dp))
                                Box(
                                    Modifier.height(1.dp).onGloballyPositioned {
                                        contentBottom = it.positionInRoot().y + it.size.height
                                    },
                                )
                            }
                        }
                        Box(
                            Modifier.requiredSize(800.dp, novumTabContentInset())
                                .novumTabScrollOffset()
                                .onGloballyPositioned { tabsTop = it.positionInRoot().y },
                        )
                    }
                }
            }
        }
        composeRule.runOnIdle {
            assertTrue("Short content must initially overflow below the tabs", scroll.maxValue > 0)
            initialMaximum = scroll.maxValue
            scope.launch { scroll.scrollTo(scroll.maxValue) }
        }
        composeRule.waitForIdle()
        val settledScroll = composeRule.runOnIdle { scroll.value }
        val settledMaximum = composeRule.runOnIdle { scroll.maxValue }
        val settledTabsTop = tabsTop
        assertTrue("Collapsing the tabs must not clamp short content back to the top", settledScroll > 0)
        assertEquals("Viewport growth must preserve the available scroll range", initialMaximum, settledMaximum)
        assertEquals("The requested bottom scroll must not be lost", initialMaximum, settledScroll)
        assertTrue("The last content row must be fully visible", contentBottom <= 540f && contentBottom > 0f)
        repeat(6) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                assertEquals("Viewport resizing must not keep changing the scroll", settledScroll, scroll.value)
                assertEquals("The maximum scroll must settle", settledMaximum, scroll.maxValue)
                assertEquals("The tabs must stop moving after scrolling settles", settledTabsTop, tabsTop, 0.5f)
                assertEquals("The settled tabs must match the actual page offset", -scroll.value.toFloat(), tabsTop, 0.5f)
            }
        }
    }

    @Test
    fun programmaticListScrollingUpdatesTheHeaderWithoutNestedScrollEvents() {
        val navigation = NovumTabNavigationState()
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                list = rememberLazyListState()
                scope = rememberCoroutineScope()
                NovumTabScrollBinding(list)
                LazyColumn(Modifier.requiredSize(960.dp, 540.dp), state = list) {
                    items(30) { Box(Modifier.height(64.dp)) }
                }
            }
        }
        composeRule.runOnIdle { assertEquals(0f, navigation.scrollOffsetPx, 0f) }

        composeRule.runOnIdle { scope.launch { list.scrollToItem(0, 24) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(24f, navigation.scrollOffsetPx, 0f) }

        composeRule.runOnIdle { scope.launch { list.scrollToItem(8, 12) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(list.firstVisibleItemIndex > 0)
            assertTrue("Later rows fully collapse the tabs", navigation.scrollOffsetPx > 1000f)
        }

        composeRule.runOnIdle { scope.launch { navigation.revealHeader() } }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(0, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            assertEquals(0f, navigation.scrollOffsetPx, 0f)
        }
    }

    @Test
    fun programmaticGridScrollingUpdatesTheHeaderAndCanReturnToTheTop() {
        val navigation = NovumTabNavigationState()
        lateinit var grid: LazyGridState
        lateinit var scope: CoroutineScope
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                grid = rememberLazyGridState()
                scope = rememberCoroutineScope()
                NovumTabScrollBinding(grid)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.requiredSize(960.dp, 540.dp),
                    state = grid,
                ) {
                    items(90) { Box(Modifier.height(64.dp)) }
                }
            }
        }
        composeRule.runOnIdle { scope.launch { grid.scrollToItem(0, 24) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(24f, navigation.scrollOffsetPx, 0f) }

        composeRule.runOnIdle { scope.launch { grid.scrollToItem(24) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(grid.firstVisibleItemIndex > 0)
            assertTrue(navigation.scrollOffsetPx > 1000f)
        }

        composeRule.runOnIdle { scope.launch { navigation.revealHeader() } }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(0, grid.firstVisibleItemIndex)
            assertEquals(0, grid.firstVisibleItemScrollOffset)
            assertEquals(0f, navigation.scrollOffsetPx, 0f)
        }
    }

    @Test
    fun focusingTheHeaderShowsItAndRevealingItResetsTheActualPageScroll() {
        val navigation = NovumTabNavigationState()
        lateinit var scroll: ScrollState
        lateinit var scope: CoroutineScope
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                scroll = rememberScrollState()
                scope = rememberCoroutineScope()
                NovumTabScrollBinding(scroll)
                Column(Modifier.requiredSize(960.dp, 540.dp).verticalScroll(scroll)) {
                    repeat(30) { Box(Modifier.height(64.dp)) }
                }
            }
        }
        composeRule.runOnIdle { scope.launch { scroll.scrollTo(300) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(300f, navigation.scrollOffsetPx, 0f)
            navigation.headerFocused = true
            assertEquals("Tabs must be visible while focused", 0f, navigation.scrollOffsetPx, 0f)
            assertEquals(300, scroll.value)
            scope.launch { navigation.revealHeader() }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("The page returns to its real top", 0, scroll.value)
            navigation.headerFocused = false
            assertEquals("Entering content again must not hide the tabs immediately", 0f, navigation.scrollOffsetPx, 0f)
        }
    }

    @Test
    fun anOutgoingDestinationCannotChangeTheCurrentDestinationsHeader() = runBlocking {
        val navigation = NovumTabNavigationState()
        val oldOwner = Any()
        val newOwner = Any()
        val oldKey = Any()
        val newKey = Any()
        var oldOffset = 300f
        var newOffset = 12f
        navigation.registerScrollSource(newKey, TabScrollSource(newOwner, { newOffset }, { newOffset = 0f }))
        // The outgoing page can still compose during the destination animation.
        navigation.registerScrollSource(oldKey, TabScrollSource(oldOwner, { oldOffset }, { oldOffset = 0f }))
        navigation.scrollOwner = newOwner
        assertEquals(12f, navigation.scrollOffsetPx, 0f)
        oldOffset = 500f
        assertEquals("Old page scrolling cannot collapse the new page's tabs", 12f, navigation.scrollOffsetPx, 0f)

        navigation.revealHeader()
        assertEquals(0f, newOffset, 0f)
        assertEquals("Revealing the new page must not scroll the outgoing one", 500f, oldOffset, 0f)
        navigation.unregisterScrollSource(oldKey)
        assertEquals(0f, navigation.scrollOffsetPx, 0f)

        navigation.scrollOwner = Any()
        assertEquals("A destination without a scroller starts with visible tabs", 0f, navigation.scrollOffsetPx, 0f)
    }
}
