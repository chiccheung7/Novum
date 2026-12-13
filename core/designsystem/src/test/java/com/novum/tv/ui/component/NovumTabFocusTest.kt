package com.novum.tv.ui.component

import android.view.View
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumDimens
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class NovumTabFocusTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun allUhdTabsFitAndTheLastTabRemainsReadableAtLargeText() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp).padding(horizontal = NovumDimens.SafeHorizontal)) {
                        NovumTopBar(
                            current = NovumNavTab.Home,
                            onNavigateTab = {},
                            showCalendar = true,
                            showWatchParty = true,
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("设置")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsDisplayed()
        val button = composeRule.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInRoot
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("聚焦末页签应滚入可见安全区", button.right <= root.right && button.left >= root.left)
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("设置", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty())
        assertFalse("大字体标签不能裁字", layouts.any { it.hasVisualOverflow })
        assertTrue("药丸应容纳字体行高", button.height >= layouts.single().size.height)
    }

    @Test
    fun everyTabOpensOnHorizontalFocusAndRemainsReachableInBothDirections() {
        val navigated = mutableListOf<NovumNavTab>()
        val navigation = NovumTabNavigationState().apply { active = true }
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            // Match NavHost's post-navigation focus restoration. Requester
            // modifier nodes remain mounted while their entry binding changes.
            LaunchedEffect(selected) {
                withFrameNanos { }
                navigation.selectedTabFocus.requestFocus()
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumTopBar(
                            current = selected,
                            onNavigateTab = { tab ->
                                // Match navigateBrowseTab: repeated focus on the active
                                // destination does not create another navigation entry.
                                if (selected != tab) { selected = tab; navigated += tab }
                            },
                            showCalendar = true,
                            showWatchParty = true,
                            selectedTabFocus = navigation.selectedTabFocus,
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsSelected()
        val labels = listOf("首页", "媒体库", "搜索", "收藏", "日历", "同播", "设置")
        labels.zipWithNext().forEach { (from, to) ->
            composeRule.onNodeWithContentDescription(from).performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
            composeRule.onNodeWithContentDescription(to).assertIsFocused().assertIsSelected()
        }
        labels.asReversed().zipWithNext().forEach { (from, to) ->
            composeRule.onNodeWithContentDescription(from).performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_LEFT))
            composeRule.onNodeWithContentDescription(to).assertIsFocused().assertIsSelected()
        }
        // Edges stay in the row and do not issue a redundant navigation.
        composeRule.onNodeWithContentDescription("首页").performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_LEFT))
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(NovumNavTab.entries.drop(1) + NovumNavTab.entries.asReversed().drop(1), navigated)
        }
    }

    @Test
    fun rapidHorizontalKeysReachTheLastTabBeforePageRecomposition() {
        val navigated = mutableListOf<NovumNavTab>()
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            NovumTheme {
                NovumTopBar(
                    current = selected,
                    onNavigateTab = { tab ->
                                // Match navigateBrowseTab: repeated focus on the active
                                // destination does not create another navigation entry.
                                if (selected != tab) { selected = tab; navigated += tab }
                            },
                    showCalendar = true,
                    showWatchParty = true,
                )
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput {
            repeat(NovumNavTab.entries.size - 1) { pressKey(Key.DirectionRight) }
        }
        composeRule.onNodeWithContentDescription("设置").assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { assertEquals(NovumNavTab.entries.drop(1), navigated) }
    }

    @Test
    fun nativeHeldKeysKeepImmediateFocusAndOpenOnlyTheSettledPage() {
        val navigated = mutableListOf<NovumNavTab>()
        lateinit var view: View
        val navigation = NovumTabNavigationState().apply { active = true }
        composeRule.setContent {
            view = LocalView.current
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            LaunchedEffect(selected) {
                withFrameNanos { }
                if (navigation.pendingTab == null || navigation.pendingTab == selected) {
                    navigation.selectedTabFocus.requestFocus()
                }
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    NovumTopBar(
                        current = selected,
                        selectedTabFocus = navigation.selectedTabFocus,
                        onNavigateTab = { tab ->
                            if (selected != tab) { selected = tab; navigated += tab }
                        },
                        showCalendar = true,
                        showWatchParty = true,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.mainClock.autoAdvance = false
        // One real native repeat stream: intermediate focus nodes are visited
        // synchronously, before any pending page load can run.
        composeRule.runOnUiThread {
            repeat(12) { index ->
                view.dispatchKeyEvent(NativeKeyEvent(0L, index * 32L, NativeKeyEvent.ACTION_DOWN,
                    NativeKeyEvent.KEYCODE_DPAD_RIGHT, index))
            }
            view.dispatchKeyEvent(NativeKeyEvent(0L, 400L, NativeKeyEvent.ACTION_UP,
                NativeKeyEvent.KEYCODE_DPAD_RIGHT, 0))
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("设置").assertIsFocused().assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(listOf(NovumNavTab.Libraries, NovumNavTab.Settings), navigated)
        }
    }

    @Test
    fun rapidRightThenLeftReturnsToHomeBeforePageRecomposition() {
        assertRapidDirectionReversal(
            keys = listOf(Key.DirectionRight, Key.DirectionLeft),
            finalLabel = "首页",
            expectedNavigations = listOf(NovumNavTab.Libraries, NovumNavTab.Home),
        )
    }

    @Test
    fun rapidRightLeftRightFinishesOnTheLastFocusedPageBeforeRecomposition() {
        assertRapidDirectionReversal(
            keys = listOf(Key.DirectionRight, Key.DirectionLeft, Key.DirectionRight),
            finalLabel = "媒体库",
            expectedNavigations = listOf(NovumNavTab.Libraries, NovumNavTab.Home, NovumNavTab.Libraries),
        )
    }

    private fun assertRapidDirectionReversal(
        keys: List<Key>,
        finalLabel: String,
        expectedNavigations: List<NovumNavTab>,
    ) {
        val navigated = mutableListOf<NovumNavTab>()
        val navigation = NovumTabNavigationState().apply { active = true }
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            // The app restores the selected tab after its destination changes.
            // A stale callback must not turn that restoration into a lost key.
            LaunchedEffect(selected) {
                withFrameNanos { }
                navigation.selectedTabFocus.requestFocus()
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    NovumTopBar(
                        current = selected,
                        onNavigateTab = { tab ->
                            if (selected != tab) { selected = tab; navigated += tab }
                        },
                        showCalendar = true,
                        showWatchParty = true,
                        selectedTabFocus = navigation.selectedTabFocus,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsSelected()
        // One input batch deliberately allows no composition/idle boundary between keys.
        composeRule.onRoot().performKeyInput { keys.forEach { pressKey(it) } }
        composeRule.onNodeWithContentDescription(finalLabel).assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { assertEquals(expectedNavigations, navigated) }
    }

    @Test
    fun rapidRightThenLeftFromAChildReturnsToItsSourceRoot() {
        val navigated = mutableListOf<NovumNavTab>()
        val navigation = NovumTabNavigationState().apply { active = true }
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            var rootPage by remember { mutableStateOf(false) }
            LaunchedEffect(selected, rootPage) {
                if (rootPage) {
                    withFrameNanos { }
                    navigation.selectedTabFocus.requestFocus()
                }
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    NovumTopBar(
                        current = selected,
                        currentTabIsPage = rootPage,
                        selectedTabFocus = navigation.selectedTabFocus,
                        onNavigateTab = { tab ->
                            // Match navigation from a detail page: selecting a destination
                            // removes the child, then same-root requests are ignored.
                            if (!rootPage || selected != tab) {
                                rootPage = true
                                selected = tab
                                navigated += tab
                            }
                        },
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.runOnIdle {
            assertTrue("Returning focus to the source tab must leave its child open", navigated.isEmpty())
        }
        composeRule.onRoot().performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionLeft)
        }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(listOf(NovumNavTab.Libraries, NovumNavTab.Home), navigated)
        }
    }

    @Test
    fun sharedFocusEntryFollowsSelectionAndDoesNotRedirectDirectRequests() {
        val selectedFocus = FocusRequester()
        var selected by mutableStateOf(NovumNavTab.Home)
        composeRule.setContent {
            NovumTheme {
                Column {
                    NovumTopBar(
                        current = selected,
                        onNavigateTab = { selected = it },
                        selectedTabFocus = selectedFocus,
                    )
                    NovumButton(onClick = {}) { Text("内容") }
                }
            }
        }
        composeRule.onNodeWithText("内容").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { selectedFocus.requestFocus() }
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsSelected()
        // Direct focus requests also select the page, as TV Material Tab.onFocus specifies.
        composeRule.onNodeWithText("内容").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription("收藏")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { selectedFocus.requestFocus() }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { selected = NovumNavTab.Search }
        composeRule.onNodeWithText("内容").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { selectedFocus.requestFocus() }
        composeRule.onNodeWithContentDescription("搜索").assertIsFocused().assertIsSelected()
        composeRule.onNodeWithText("内容").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription("收藏")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
    }

    @Test
    fun selectingATabKeepsLateContentWaitingForDown() {
        var loaded by mutableStateOf(false)
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            val navigation = remember {
                NovumTabNavigationState().apply {
                    active = true
                    retainHeaderFocus = true
                }
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumTopBar(
                            current = selected,
                            onNavigateTab = { selected = it },
                            selectedTabFocus = navigation.selectedTabFocus,
                        )
                        Spacer(Modifier.height(80.dp))
                        if (loaded) {
                            val contentFocus = remember { FocusRequester() }
                            NovumInitialFocus(contentFocus)
                            NovumButton(onClick = {}, modifier = Modifier.focusRequester(contentFocus)) {
                                Text("测试内容")
                            }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        composeRule.onNodeWithContentDescription("媒体库").assertIsFocused()
            .assertIsSelected()
        composeRule.runOnIdle { loaded = true }
        composeRule.onNodeWithContentDescription("媒体库").assertIsFocused()
        composeRule.onNodeWithContentDescription("媒体库")
            .performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_DOWN))
        composeRule.onNodeWithText("测试内容").assertIsFocused()
    }

    @Test
    fun selectingTheSourceTabFromAChildPageReturnsToItsRoot() {
        val navigated = mutableListOf<NovumNavTab>()
        composeRule.setContent {
            NovumTheme {
                NovumTopBar(
                    current = NovumNavTab.Home,
                    onNavigateTab = { navigated += it },
                    currentTabIsPage = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(listOf(NovumNavTab.Home), navigated) }
    }

    @Test
    fun removingTabNavigationDoesNotRefocusAnOutgoingPage() {
        var tabsVisible by mutableStateOf(true)
        val navigation = NovumTabNavigationState().apply { active = true }
        val outgoingFocus = FocusRequester()
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.requiredSize(960.dp, 540.dp)) {
                    // NavHost retains the outgoing destination during its exit
                    // animation while the new destination owns window focus.
                    CompositionLocalProvider(
                        LocalNovumTabNavigation provides navigation.takeIf { tabsVisible },
                    ) {
                        NovumInitialFocus(outgoingFocus)
                        NovumButton(onClick = {}, modifier = Modifier.focusRequester(outgoingFocus)) {
                            Text("离开页面")
                        }
                    }
                    NovumButton(onClick = {}) { Text("进入页面") }
                }
            }
        }
        composeRule.onNodeWithText("离开页面").assertIsFocused()

        listOf(false, true).forEach { retainHeader ->
            composeRule.runOnIdle {
                tabsVisible = true
                navigation.retainHeaderFocus = retainHeader
            }
            composeRule.onNodeWithText("进入页面")
                .performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.runOnIdle { tabsVisible = false }
            composeRule.mainClock.advanceTimeBy(300L)
            composeRule.onNodeWithText("进入页面").assertIsFocused()
        }
    }

    @Test
    fun changingTheExplicitFocusKeyStillReanchorsContent() {
        var focusEpoch by mutableStateOf(0)
        val firstFocus = FocusRequester()
        composeRule.setContent {
            NovumTheme {
                Column {
                    NovumInitialFocus(firstFocus, key = focusEpoch)
                    NovumButton(onClick = {}, modifier = Modifier.focusRequester(firstFocus)) {
                        Text("首项")
                    }
                    NovumButton(onClick = {}) { Text("其他项") }
                }
            }
        }
        composeRule.onNodeWithText("首项").assertIsFocused()
        composeRule.onNodeWithText("其他项")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.runOnIdle { focusEpoch++ }
        composeRule.onNodeWithText("首项").assertIsFocused()
    }

    private fun key(code: Int) = KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, code))
}
