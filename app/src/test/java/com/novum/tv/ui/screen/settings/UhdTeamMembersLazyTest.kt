package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import com.novum.tv.data.repository.team.teamText
import com.novum.tv.ui.theme.NovumTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class UhdTeamMembersLazyTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun largeMemberListComposesVisibleRowsAndCanOpenItsLastMember() {
        val members = List(1_000) { index -> buildJsonObject {
            put("id", "member-$index")
            put("username", "user-$index")
        } }
        var opened: String? = null
        val state = TeamSettingsState(members = members, membersNeedRefresh = false)
        composeRule.setContent {
            NovumTheme {
                val inputMode = LocalInputModeManager.current
                LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    TeamMemberList(state, { _, _ -> }, {}, { opened = it.teamText("id") })
                }
            }
        }
        composeRule.onNodeWithText("已加载 1000 名成员。名额占用数见团队概览，成员列表不提供总数。")
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription("user-0").assertExists()
        composeRule.onNodeWithContentDescription("user-999").assertDoesNotExist()
        composeRule.onNodeWithTag("team-members").performScrollTo()
        composeRule.onNodeWithContentDescription("user-0").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        for (index in 0 until 15) {
            composeRule.onNodeWithContentDescription("user-$index").performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("user-${index + 1}").assertIsFocused()
        }
        composeRule.onNodeWithTag("team-members").performScrollToIndex(999)
        composeRule.onNodeWithContentDescription("user-999").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("member-999", opened) }
    }
}
