package com.novum.tv.ui.screen.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.novum.tv.core.error.NovumError
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class PlayerDanmuErrorUiTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val danmu = mutableStateOf(DanmuSession(config = DanmuConfig(enabled = true)))

    @Test
    fun loadFailuresRetainTheContractMeaningInsteadOfClaimingTheServerHasNoDanmuService() {
        showDrawer()
        for (code in listOf(401, 403, 404, 429, 502, 503, 504)) {
            val message = if (code == 429) FakeMediaStrings.danmuRateLimited(17L) else FakeMediaStrings.danmuHttpError(code)
            composeRule.runOnIdle { danmu.value = danmu.value.copy(load = DanmuLoad.Failed(NovumError.Server(code, message))) }
            composeRule.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("该服务器没有弹幕服务或暂无权限").assertDoesNotExist()
            composeRule.onAllNodesWithText("重试").assertCountEquals(1)
        }
    }

    @Test
    fun manualSearchFailureShowsTheSameControlledCopyAndKeepsTheCloseSearchEntry() {
        val message = FakeMediaStrings.danmuHttpError(403)
        danmu.value = danmu.value.copy(search = DanmuSearch.Failed(NovumError.Server(403, message)))
        showDrawer()
        composeRule.onNodeWithContentDescription("手动搜索")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("player-drawer-list").performScrollToNode(hasText(message))
        composeRule.onNodeWithText(message).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("关闭搜索").assertExists()
        composeRule.onNodeWithText("该服务器没有弹幕服务或暂无权限").assertDoesNotExist()
    }

    private fun showDrawer() {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                    PlayerSettingsDrawer(
                        visible = true, initialTab = DrawerTab.Danmaku, onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = emptyList(), textTracks = emptyList(), passthrough = false,
                        plan = PlaybackPlan(
                            url = "https://fixture.test/video", method = PlayMethod.DirectPlay,
                            audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(),
                            durationMs = 60_000L, startPositionMs = 0L,
                        ),
                        subtitle = "", audioLabel = "", subtitleLabel = "",
                        onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                        danmu = danmu.value,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
