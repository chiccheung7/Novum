package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The outgoing page can remain composed while a new tab loads or animates in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class NovumTabPageFocusTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun pendingInitialFocusFollowsAReplacementTargetOnlyUntilFocusIsAcquired() {
        val replacement = FocusRequester()
        val other = FocusRequester()
        var target by mutableStateOf(FocusRequester())
        composeRule.setContent {
            NovumTheme {
                NovumInitialFocus(target, key = 1)
                Column {
                    NovumButton(onClick = {}, modifier = Modifier.focusRequester(other)) { Text("其他内容") }
                    NovumButton(onClick = {}, modifier = Modifier.focusRequester(replacement)) { Text("新的落点") }
                }
            }
        }
        val first = composeRule.onNodeWithText("其他内容")
        first.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.runOnIdle { target = replacement }
        composeRule.mainClock.advanceTimeBy(240L)
        val second = composeRule.onNodeWithText("新的落点")
        second.assertIsFocused()
        composeRule.runOnIdle { target = other }
        composeRule.mainClock.advanceTimeBy(240L)
        second.assertIsFocused()
    }

    @Test
    fun enteringContentIgnoresAnOutgoingPagesTargetEvenWhenItRegistersLast() {
        val oldOwner = Any()
        val newOwner = Any()
        val oldTarget = Any()
        val newTarget = Any()
        val oldFocus = FocusRequester()
        val newFocus = FocusRequester()
        val navigation = NovumTabNavigationState().apply {
            active = true
            retainHeaderFocus = true
            scrollOwner = newOwner
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumTopBar(
                            current = NovumNavTab.Home,
                            onNavigateTab = {},
                            selectedTabFocus = navigation.selectedTabFocus,
                        )
                        NovumButton(onClick = {}, modifier = Modifier.focusRequester(oldFocus)) {
                            Text("旧页内容")
                        }
                        NovumButton(onClick = {}, modifier = Modifier.focusRequester(newFocus)) {
                            Text("当前页内容")
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.runOnIdle {
            navigation.registerContentTarget(newTarget, newFocus, newOwner)
            // Late composition of an outgoing destination must not win focus.
            navigation.registerContentTarget(oldTarget, oldFocus, oldOwner)
            assertTrue(navigation.enterContent())
        }
        composeRule.onNodeWithText("当前页内容").assertIsFocused()
        composeRule.onNodeWithText("旧页内容").assertIsNotFocused()
        composeRule.runOnIdle {
            assertTrue(navigation.hasEntered(newTarget))
            assertFalse(navigation.hasEntered(oldTarget))
            assertFalse(navigation.retainHeaderFocus)
        }
    }

    @Test
    fun downWaitsInTheTabsUntilTheCurrentPagesTargetIsReady() {
        val oldOwner = Any()
        val newOwner = Any()
        val oldFocus = FocusRequester()
        val newFocus = FocusRequester()
        val newTarget = Any()
        var loaded by mutableStateOf(false)
        val navigation = NovumTabNavigationState().apply {
            active = true
            retainHeaderFocus = true
            scrollOwner = newOwner
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    Column(Modifier.requiredSize(960.dp, 540.dp)) {
                        NovumTopBar(
                            current = NovumNavTab.Home,
                            onNavigateTab = {},
                            selectedTabFocus = navigation.selectedTabFocus,
                        )
                        NovumButton(onClick = {}, modifier = Modifier.focusRequester(oldFocus)) {
                            Text("旧页内容")
                        }
                        if (loaded) {
                            NovumButton(onClick = {}, modifier = Modifier.focusRequester(newFocus)) {
                                Text("延迟加载内容")
                            }
                        }
                    }
                }
            }
        }
        composeRule.runOnIdle { navigation.registerContentTarget(Any(), oldFocus, oldOwner) }
        val tab = composeRule.onNodeWithContentDescription("首页")
        tab.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
            .assertIsFocused()
        composeRule.onNodeWithText("旧页内容").assertIsNotFocused()
        composeRule.runOnIdle {
            assertTrue("A loading page must keep focus in the tabs", navigation.retainHeaderFocus)
            assertFalse(navigation.contentHadFocus)
            loaded = true
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { navigation.registerContentTarget(newTarget, newFocus, newOwner) }
        tab.assertIsFocused()
        composeRule.runOnIdle {
            assertTrue("Loading alone must not enter the content", navigation.retainHeaderFocus)
            assertFalse(navigation.hasEntered(newTarget))
        }

        tab.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("延迟加载内容").assertIsFocused()
        composeRule.onNodeWithText("旧页内容").assertIsNotFocused()
        composeRule.runOnIdle {
            assertFalse(navigation.retainHeaderFocus)
            assertTrue(navigation.hasEntered(newTarget))
        }
    }
}
