package com.novum.tv.ui.component

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumDimens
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
class NovumTabContentFocusTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun upFromTheLeftmostCalendarDateReturnsToCalendarInsteadOfOpeningHome() {
        assertContentUpReturnsToSelectedTab(NovumNavTab.Calendar, "日历")
    }

    @Test
    fun upFromLeftAlignedContentReturnsToEverySelectedRootTab() {
        val navigated = mutableListOf<NovumNavTab>()
        var selected by mutableStateOf(NovumNavTab.Home)
        mountContent({ selected }, { selected = it; navigated += it })
        val labels = listOf("首页", "媒体库", "收藏", "日历", "同播", "搜索", "设置")
        NovumNavTab.entries.forEachIndexed { index, tab ->
            composeRule.runOnIdle { selected = tab }
            composeRule.onNodeWithText("周一")
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.onNodeWithContentDescription(labels[index]).assertIsFocused().assertIsSelected()
            composeRule.runOnIdle { assertEquals(tab, selected) }
        }
        composeRule.runOnIdle { assertEquals(emptyList<NovumNavTab>(), navigated) }
    }

    @Test
    fun upWithinContentReachesTheDateBeforeReturningToTheTab() {
        var selected by mutableStateOf(NovumNavTab.Calendar)
        mountContent({ selected }, { selected = it })
        composeRule.onNodeWithText("首张海报")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("周一").assertIsFocused()
        composeRule.runOnIdle { assertEquals(NovumNavTab.Calendar, selected) }
    }

    @Test
    fun upWhileTheReturningHeaderIsUnmountedKeepsFocusUntilTheHeaderIsReady() {
        val navigation = NovumTabNavigationState().apply {
            active = true
            headerAvailable = false
        }
        var headerMounted by mutableStateOf(false)
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        if (headerMounted) NovumTopBar(
                            current = NovumNavTab.Calendar, onNavigateTab = {},
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                        )
                        Column(Modifier.weight(1f).fillMaxWidth().novumTabContentFocus()) {
                            NovumButton(onClick = {}) { Text("返回中的内容") }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithText("返回中的内容")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionUp) }
            .assertIsFocused()
        composeRule.runOnIdle {
            assertFalse("An unmounted header must not be revealed by an early Up", navigation.retainHeaderFocus)
            headerMounted = true
            navigation.headerAvailable = true
        }
        composeRule.onNodeWithText("返回中的内容")
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("日历").assertIsFocused()
    }

    @Test
    fun childPageDoesNotRedirectUpToTheBrowseTabs() {
        var selected by mutableStateOf(NovumNavTab.Calendar)
        mountContent({ selected }, { selected = it }, active = false)
        composeRule.onNodeWithText("首张海报")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("周一").assertIsFocused()
        composeRule.onNodeWithText("周一").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("周一").assertIsFocused()
        composeRule.runOnIdle { assertEquals(NovumNavTab.Calendar, selected) }
    }

    @Test
    fun removedContentDoesNotLetDefaultTabFocusOpenHomeOrBlockItsReplacement() {
        val navigated = mutableListOf<NovumNavTab>()
        var selected by mutableStateOf(NovumNavTab.Calendar)
        var contentEpoch by mutableStateOf<Int?>(0)
        val defaultEntry = FocusRequester()
        val navigation = NovumTabNavigationState().apply {
            active = true
            retainHeaderFocus = true
        }
        lateinit var focusManager: FocusManager
        composeRule.setContent {
            focusManager = LocalFocusManager.current
            LaunchedEffect(Unit) {
                withFrameNanos { }
                navigation.selectedTabFocus.requestFocus()
            }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(
                        Modifier.requiredSize(960.dp, 540.dp)
                            .focusRequester(defaultEntry).focusGroup(),
                    ) {
                        NovumTopBar(
                            current = selected,
                            onNavigateTab = { tab ->
                                if (selected != tab) {
                                    selected = tab
                                    navigated += tab
                                }
                            },
                            modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal),
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                            showWatchParty = true,
                        )
                        Box(Modifier.weight(1f).fillMaxWidth().novumTabContentFocus()) {
                            contentEpoch?.let { epoch ->
                                key(epoch) {
                                    val firstFocus = remember { FocusRequester() }
                                    NovumInitialFocus(firstFocus)
                                    NovumButton(
                                        onClick = { contentEpoch = null },
                                        modifier = Modifier.padding(24.dp).focusRequester(firstFocus),
                                    ) { Text("内容 $epoch") }
                                }
                            }
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("日历").assertIsFocused().assertIsSelected()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("内容 0").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("内容 0").assertDoesNotExist()
        composeRule.runOnIdle {
            assertTrue(navigation.contentHadFocus)
            assertFalse(navigation.retainHeaderFocus)
            assertEquals(emptyList<NovumNavTab>(), navigated)
            // Android can re-enter the composition through its default focus
            // target after the focused control disappears. Request the root,
            // rather than a particular tab, to exercise that normal traversal.
            focusManager.clearFocus(force = true)
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { assertTrue(defaultEntry.requestFocus()) }
        // Freeze the frame so the guard's delayed correction has not run yet:
        // the default traversal must actually visit Home for this regression.
        composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(NovumNavTab.Calendar, selected)
            assertEquals(emptyList<NovumNavTab>(), navigated)
            assertFalse("Automatic focus must not suppress new content's initial focus", navigation.retainHeaderFocus)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("日历").assertIsFocused().assertIsSelected()

        composeRule.runOnIdle { contentEpoch = 1 }
        composeRule.onNodeWithText("内容 1").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(NovumNavTab.Calendar, selected)
            assertEquals(emptyList<NovumNavTab>(), navigated)
        }
        composeRule.onNodeWithText("内容 1").performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription("日历").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithContentDescription("收藏").assertIsFocused().assertIsSelected()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("日历").assertIsFocused().assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(listOf(NovumNavTab.Favorites, NovumNavTab.Calendar), navigated)
        }
    }

    private fun assertContentUpReturnsToSelectedTab(tab: NovumNavTab, label: String) {
        var selected by mutableStateOf(tab)
        mountContent({ selected }, { selected = it })
        composeRule.onNodeWithText("周一")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithContentDescription(label).assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { assertEquals(tab, selected) }
    }

    private fun mountContent(
        selected: () -> NovumNavTab,
        onNavigate: (NovumNavTab) -> Unit,
        active: Boolean = true,
    ) {
        composeRule.setContent {
            val navigation = remember { NovumTabNavigationState().apply { this.active = active } }
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        if (active) NovumTopBar(
                            current = selected(),
                            onNavigateTab = { if (it != selected()) onNavigate(it) },
                            modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal),
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                            showWatchParty = true,
                        )
                        Box(Modifier.weight(1f).fillMaxWidth().novumTabContentFocus()) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = NovumDimens.SafeHorizontal)) {
                                Spacer(Modifier.height(24.dp))
                                Row(Modifier.fillMaxWidth().focusGroup()) {
                                    NovumChip("周一", selected = true, onClick = {})
                                    NovumChip("周二", selected = false, onClick = {})
                                }
                                Spacer(Modifier.height(24.dp))
                                NovumButton(onClick = {}) { Text("首张海报") }
                            }
                        }
                    }
                }
            }
        }
    }
}
