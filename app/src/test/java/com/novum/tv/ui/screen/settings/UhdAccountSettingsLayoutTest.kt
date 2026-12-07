package com.novum.tv.ui.screen.settings

import android.app.Application
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w800dp-h450dp-land-mdpi")
class UhdAccountSettingsLayoutTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun readOnlyAccountBlocksCanBeReachedAndScrolledInBothDpadDirections() {
        lateinit var scroll: ScrollState
        composeRule.setContent {
            scroll = rememberScrollState()
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(800.dp, 450.dp)) {
                        Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
                            UhdAccountContent(accountState(), onRefresh = {})
                        }
                    }
                }
            }
        }

        val usage = composeRule.onNodeWithContentDescription("订阅与用量")
        val device = composeRule.onNodeWithContentDescription("设备与权限")
        val status = composeRule.onNodeWithContentDescription("数据状态")
        usage.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        usage.performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        device.assertIsFocused()
        device.performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        status.assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertTrue("DPAD must bring the lower read-only block into view", scroll.value > 0) }

        status.performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP)))
        device.assertIsFocused()
        device.performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP)))
        usage.assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("套餐").assertIsDisplayed()
        composeRule.runOnIdle { assertTrue("DPAD Up must return to the top information block", scroll.value <= 14) }
    }

    @Test
    fun accountContainsOnlyAccountDetailsAndRefreshAction() {
        composeRule.setContent {
            NovumTheme { UhdAccountContent(accountState(), onRefresh = {}) }
        }
        composeRule.onAllNodesWithText("UHDNow 账户").assertCountEquals(0)
        composeRule.onAllNodesWithText("团队管理").assertCountEquals(0)
        composeRule.onAllNodesWithText("集合显示与排列").assertCountEquals(0)
        composeRule.onNodeWithText("账户信息").assertExists()
    }

    private fun accountState() = NativeAccountState(
        subscription = buildJsonObject {
            put("plan", buildJsonObject { put("name", "家庭年度套餐"); put("login_device_limit", 8) })
            put("expires_at", "2027-01-31T23:59:59+08:00")
            put("active_video_delivery_limit", 3)
            put("allow_download", true)
            put("auto_renew", false)
        },
        traffic = buildJsonObject {
            put("used_bytes", 5_368_709_120L)
            put("limit_bytes", 1_073_741_824_000L)
            put("updated_at", "2026-12-07T12:34:56Z")
        },
        checkedAt = "2026-12-07T12:35:00Z",
    )
}
