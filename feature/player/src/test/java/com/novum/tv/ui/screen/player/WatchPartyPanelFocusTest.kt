package com.novum.tv.ui.screen.player

import android.app.Application
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import com.novum.tv.data.repository.uhd.WatchPartyMedia
import com.novum.tv.data.repository.uhd.WatchPartyMember
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.data.repository.uhd.WatchPartyState
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class WatchPartyPanelFocusTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun connectedRoomStartsAtPlaybackAndTheRemoteCanReachMembersAndLeave() {
        show(mutableStateOf(WatchPartyState(room = ROOM, connected = true)))

        composeRule.onNodeWithText("进入同播播放").assertIsFocused()
        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused()
    }

    @Test
    fun joiningAReconnectingRoomHasAnEnabledFocusTargetAndReconnectPreservesMemberFocus() {
        val state = mutableStateOf(WatchPartyState())
        show(state)
        composeRule.onNodeWithContentDescription("8 位房间邀请码").assertIsFocused()

        composeRule.runOnIdle { state.value = WatchPartyState(room = ROOM, reconnecting = true) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("进入同播播放").assertIsNotEnabled()
        composeRule.onNodeWithText("退出同播房间").assertIsFocused()
        press("退出同播房间", NativeKeyEvent.KEYCODE_DPAD_UP)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()

        composeRule.runOnIdle { state.value = state.value.copy(connected = true, reconnecting = false) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
    }

    private fun show(state: MutableState<WatchPartyState>) {
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    WatchPartyPanelContent(
                        state = state.value,
                        onOpenMedia = { _, _, _ -> },
                        onJoin = {},
                        onCreate = {},
                        onLeave = {},
                        onLock = {},
                        onTransfer = {},
                        onKick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun press(text: String, key: Int) {
        composeRule.onNodeWithText(text).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        composeRule.onNodeWithText(text).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)),
        )
        composeRule.waitForIdle()
    }

    private companion object {
        val ROOM = WatchPartyRoom(
            id = "fixture-room-0001",
            invite = "12345678",
            hostId = "host",
            media = WatchPartyMedia("movie", "fixture-movie", "fixture-asset"),
            members = listOf(WatchPartyMember("host", "fixture-host", online = true, status = "ready")),
            phase = "paused",
            positionMs = 0L,
            serverMs = 0L,
            rate = 1f,
            intent = false,
            epoch = 1L,
            term = 1L,
            revision = 1L,
            locked = false,
            maxMembers = 10,
        )
    }
}
