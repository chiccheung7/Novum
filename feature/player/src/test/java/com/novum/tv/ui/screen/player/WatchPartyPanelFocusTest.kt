package com.novum.tv.ui.screen.player

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumOptionRow
import com.novum.tv.testing.RepoPaths
import com.novum.tv.data.repository.uhd.WatchPartyMedia
import com.novum.tv.data.repository.uhd.WatchPartyMember
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.data.repository.uhd.WatchPartyState
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumPalette
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class WatchPartyPanelFocusTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun drawerCanEnterConnectedRoomControlsAndReachMembersAndLeave() {
        show(mutableStateOf(WatchPartyState(room = ROOM, connected = true)))

        composeRule.onNodeWithText("同播").assertIsFocused()
        press("同播", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("进入同播播放").assertIsFocused()
        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused()
    }

    @Test
    fun drawerBusyWhileReconnectingFocusesTheFirstMemberInsteadOfDisabledActions() {
        val state = mutableStateOf(WatchPartyState(room = ROOM, reconnecting = true, busy = true))
        show(state)
        composeRule.onNodeWithText("同播").assertIsFocused()
        composeRule.onNodeWithText("进入同播播放").assertIsNotEnabled()
        composeRule.onNodeWithText("退出同播房间").assertIsNotEnabled()
        press("同播", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        composeRule.runOnIdle { state.value = state.value.copy(busy = false) }
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused()
    }

    @Test
    fun missingMemberNamesUseTheSameNumberOnTheRowAndHostActions() {
        val room = ROOM.copy(members = listOf(
            WatchPartyMember("host", "host", online = true, status = "ready"),
            WatchPartyMember("internal-guest-id", " ", online = true, status = "ready"),
        ))
        var target = ""
        show(mutableStateOf(WatchPartyState(room = room, connected = true, isHost = true)),
            onTransfer = { target = it })
        composeRule.onNodeWithText("internal-guest-id", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("同播").assertIsFocused()
        press("同播", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("成员 1 · 在线").assertIsFocused()
        press("成员 1 · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("成员 2 · 在线").assertIsFocused()
        press("成员 2 · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("移交房主给 成员 2").assertIsFocused()
        press("移交房主给 成员 2", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals("internal-guest-id", target) }
        press("移交房主给 成员 2", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("移出 成员 2").assertIsFocused()
    }

    @Test
    fun drawerRetainsCategoryFocusAcrossRoomAndConnectionUpdates() {
        val state = mutableStateOf(WatchPartyState())
        show(state)
        composeRule.onNodeWithText("同播").assertIsFocused()

        composeRule.runOnIdle { state.value = WatchPartyState(room = ROOM, connected = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("同播").assertIsFocused()

        composeRule.runOnIdle { state.value = state.value.copy(connected = false, reconnecting = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("同播").assertIsFocused()
    }

    @Test
    fun drawerDoesNotResetAnExplicitlyFocusedMemberWhenRoomStatusChanges() {
        val state = mutableStateOf(WatchPartyState(room = ROOM, connected = true))
        show(state)
        composeRule.onNodeWithText("同播").assertIsFocused()
        press("同播", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()

        composeRule.runOnIdle { state.value = state.value.copy(connected = false, reconnecting = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pageFormFitsBelowTheHeaderAndAValidInviteCanBeSubmittedWithTheRemote() {
        var joinedInvite: String? = null
        show(mutableStateOf(WatchPartyState()), fullPage = true, onJoin = { joinedInvite = it })
        savePreview("watchparty-current-lobby")

        val inviteField = composeRule.onNodeWithContentDescription("输入朋友分享的邀请码，即可同步播放进度。")
        inviteField.assertIsFocused()
        composeRule.onNodeWithText("加入房间").assertIsNotEnabled().assertIsDisplayed()
        composeRule.onNodeWithText("创建房间").assertDoesNotExist()
        composeRule.onNodeWithText("播放影片后，在播放器的“同播”中创建房间，再把 8 位邀请码分享给朋友。")
            .assertDoesNotExist()
        composeRule.onNodeWithText("输入8位房间邀请码").assertIsDisplayed()
        inviteField.performTextInput("12x34567890")
        composeRule.onNodeWithText("加入房间").assertIsEnabled()
        pressDescription("输入朋友分享的邀请码，即可同步播放进度。", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("加入房间").assertIsFocused()
        press("加入房间", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle { assertEquals("12345678", joinedInvite) }
        savePreview("watchparty-join")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pageRoomKeepsMemberFocusDuringReconnectAndTheRemoteReachesLeave() {
        val state = mutableStateOf(WatchPartyState(room = ROOM, connected = true))
        show(state, fullPage = true)
        savePreview("watchparty-current-room-connected")

        composeRule.onNodeWithText("进入同播播放").assertIsFocused()
        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        composeRule.runOnIdle { state.value = state.value.copy(connected = false, reconnecting = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused().assertIsDisplayed()
        savePreview("watchparty-room")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun busyReconnectingPageStartsAtAReadableMemberAndCanLeaveWhenTheRequestFinishes() {
        val state = mutableStateOf(WatchPartyState(room = ROOM, reconnecting = true, busy = true))
        show(state, fullPage = true)

        composeRule.onNodeWithText("进入同播播放").assertIsNotEnabled()
        composeRule.onNodeWithText("退出同播房间").assertIsNotEnabled()
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused().assertIsDisplayed()

        composeRule.runOnIdle { state.value = state.value.copy(busy = false) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("fixture-host · 在线").assertIsFocused()
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun enlargedPageStillExposesItsCompleteForm() {
        show(mutableStateOf(WatchPartyState()), fullPage = true, fontScale = 1.5f)

        composeRule.onNodeWithContentDescription("输入朋友分享的邀请码，即可同步播放进度。")
            .assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("加入房间").performScrollTo().assertIsDisplayed()
        savePreview("watchparty-join-large")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pageHostCanReachAndOperateEveryMemberAndRoomActionWithTheRemote() {
        val events = mutableListOf<String>()
        val room = ROOM.copy(members = ROOM.members + WatchPartyMember("guest", "fixture-guest", online = true, status = "ready"))
        show(mutableStateOf(WatchPartyState(room = room, connected = true, isHost = true)), fullPage = true,
            onTransfer = { events += "transfer:$it" }, onKick = { events += "kick:$it" },
            onLock = { events += "lock:$it" }, onLeave = { events += "leave:$it" })
        savePreview("watchparty-current-room-host")

        press("进入同播播放", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        press("fixture-host · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        press("fixture-guest · 在线", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("移交房主给 fixture-guest").assertIsFocused()
        press("移交房主给 fixture-guest", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        press("移交房主给 fixture-guest", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("移出 fixture-guest").assertIsFocused()
        press("移出 fixture-guest", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        press("移出 fixture-guest", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithContentDescription("锁定房间").assertIsFocused().assertIsDisplayed().assertIsOff()
        pressDescription("锁定房间", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        pressDescription("锁定房间", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("退出同播房间").assertIsFocused().assertIsDisplayed()
        press("退出同播房间", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        press("退出同播房间", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        composeRule.onNodeWithText("结束所有人的同播").assertIsFocused().assertIsDisplayed()
        savePreview("watchparty-current-room-actions")
        press("结束所有人的同播", NativeKeyEvent.KEYCODE_DPAD_CENTER)
        composeRule.runOnIdle {
            assertEquals(listOf("transfer:guest", "kick:guest", "lock:true", "leave:false", "leave:true"), events)
        }
    }

    private fun show(
        state: MutableState<WatchPartyState>,
        fullPage: Boolean = false,
        onJoin: (String) -> Unit = {},
        fontScale: Float = 1f,
        onLeave: (Boolean) -> Unit = {},
        onLock: (Boolean) -> Unit = {},
        onTransfer: (String) -> Unit = {},
        onKick: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
              NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink).then(if (fullPage) Modifier.padding(start = 58.dp, end = 58.dp, top = 92.dp, bottom = 24.dp) else Modifier)) {
                  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    if (!fullPage) {
                        val tabFocus = androidx.compose.runtime.remember { FocusRequester() }
                        NovumInitialFocus(tabFocus)
                        NovumOptionRow("同播", false, {}, focusRequester = tabFocus)
                    }
                    WatchPartyPanelContent(
                        state = state.value,
                        onOpenMedia = { _, _, _ -> },
                        onJoin = onJoin,
                        onCreate = {},
                        onLeave = onLeave,
                        onLock = onLock,
                        onTransfer = onTransfer,
                        onKick = onKick,
                        fullPage = fullPage,
                    )
                  }
                }
              }
            }
        }
        composeRule.waitForIdle()
    }

    private fun savePreview(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val destination = RepoPaths.resolve("build/reports/ui-preview/$name.png")
        checkNotNull(destination.parentFile).mkdirs()
        destination.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pressDescription(description: String, key: Int) {
        val node = composeRule.onNodeWithContentDescription(description)
        node.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)))
        node.performKeyPress(ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_UP, key, 0)))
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
