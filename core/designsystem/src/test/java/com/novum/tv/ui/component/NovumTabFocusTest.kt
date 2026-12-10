package com.novum.tv.ui.component

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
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
    fun everyTabIsReachableWithoutNavigatingAndSelectionWaitsForOk() {
        val navigated = mutableListOf<NovumNavTab>()
        composeRule.setContent {
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            NovumTheme {
                Column(Modifier.requiredSize(960.dp, 540.dp)) {
                    NovumTopBar(
                        current = selected,
                        onNavigateTab = { selected = it; navigated += it },
                        showCalendar = true,
                        showWatchParty = true,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        listOf("首页", "媒体库", "收藏", "日历", "同播", "搜索", "设置").zipWithNext().forEach { (from, to) ->
            composeRule.onNodeWithContentDescription(from).performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
            composeRule.onNodeWithContentDescription(to).assertIsFocused().assertIsNotSelected()
            composeRule.onNodeWithContentDescription("首页").assertIsSelected()
            composeRule.runOnIdle { assertTrue(navigated.isEmpty()) }
        }
        composeRule.onNodeWithContentDescription("设置").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithContentDescription("设置").assertIsSelected()
        composeRule.runOnIdle { assertEquals(listOf(NovumNavTab.Settings), navigated) }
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
            .assertIsNotSelected().performKeyInput { pressKey(Key.DirectionCenter) }.assertIsSelected()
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
