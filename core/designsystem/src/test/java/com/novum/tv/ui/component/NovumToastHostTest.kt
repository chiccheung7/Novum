package com.novum.tv.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumToastHostTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun exitingBeforeTheTimeoutAndReopeningDoesNotReplayTheOldToast() {
        val controller = NovumToastController()
        val visible = mutableStateOf(true)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NovumTheme { if (visible.value) NovumToastHost(controller) }
        }
        composeRule.runOnIdle { controller.show("退出之前的提示") }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("退出之前的提示").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = true
        composeRule.runOnIdle { visible.value = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("退出之前的提示").assertDoesNotExist()
        composeRule.runOnIdle {
            assertNull(controller.current.value)
            visible.value = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("退出之前的提示").assertDoesNotExist()
    }

    @Test
    fun stoppingTheExistingHostDoesNotShowACachedOrBackgroundToastOnResume() {
        val controller = NovumToastController()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                NovumTheme { NovumToastHost(controller) }
            }
        }
        composeRule.runOnIdle { controller.show("后台前的提示") }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("后台前的提示").assertIsDisplayed()

        composeRule.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            controller.show("后台迟到的提示")
        }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("后台前的提示").assertDoesNotExist()
        composeRule.onNodeWithText("后台迟到的提示").assertDoesNotExist()
        composeRule.runOnIdle { controller.show("返回后的新提示") }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("返回后的新提示").assertIsDisplayed()
    }
}
