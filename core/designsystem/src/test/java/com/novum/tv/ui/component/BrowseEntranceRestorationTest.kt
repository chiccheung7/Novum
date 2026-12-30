package com.novum.tv.ui.component

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowseEntranceRestorationTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun aRestoredDestinationDoesNotRestartItsOwnEntranceUnderTheReturnTransition() {
        val page = mutableStateOf<String?>("home")
        var animate = false
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            page.value?.let { key -> saved.SaveableStateProvider(key) {
                val entrance = rememberBrowseEntrance(true)
                SideEffect { animate = entrance }
            } }
        }
        composeRule.runOnIdle { assertTrue(animate); page.value = null }
        composeRule.waitForIdle()
        composeRule.runOnIdle { page.value = "home" }
        composeRule.runOnIdle { assertFalse(animate) }
        composeRule.runOnIdle { page.value = "another-page" }
        composeRule.runOnIdle { assertTrue(animate) }
    }

    @Test
    fun disablingEntranceDoesNotScheduleAnAnimation() {
        var animate = true
        composeRule.setContent {
            val entrance = rememberBrowseEntrance(false)
            SideEffect { animate = entrance }
        }
        composeRule.runOnIdle { assertFalse(animate) }
    }
}
