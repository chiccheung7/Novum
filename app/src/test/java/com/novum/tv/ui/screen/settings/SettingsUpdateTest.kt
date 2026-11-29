package com.novum.tv.ui.screen.settings

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.update.AppRelease
import com.novum.tv.update.UpdatePhase
import com.novum.tv.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class SettingsUpdateTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun downloadConfirmationUsesFullFormattedNotesAndRetainsRemoteActions() {
        var downloads = 0
        val tail = "升级前请先备份设置。"
        val notes = "## 改进\n" + "- 修复长说明的显示与滚动。\n".repeat(30) + "\n## 注意事项\n$tail"
        showUpdate(notes, onDownload = { downloads++ })
        composeRule.onNodeWithText("检查更新").performClick()
        composeRule.mainClock.advanceTimeBy(500L)

        composeRule.onNodeWithText(tail, substring = true).assertExists()
        composeRule.onNodeWithText("## 改进", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("版本 9.8.7 · 12.0 MB", substring = true).assertExists()
        composeRule.onNodeWithText("稍后").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("下载").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, downloads) }
        composeRule.onNodeWithText("稍后").assertDoesNotExist()
    }

    @Test
    fun notesWithOnlyMarkupUseTheLocalizedEmptyMessage() {
        showUpdate("<!-- unpublished -->\n---")
        composeRule.onNodeWithText("检查更新").performClick()

        composeRule.onNodeWithText("此版本未提供更新说明。", substring = true).assertExists()
    }

    private fun showUpdate(notes: String, onDownload: () -> Unit = {}) {
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme {
                    SettingsUpdate(
                        state = UpdateState(
                            phase = UpdatePhase.Available,
                            release = AppRelease("9.8.7", notes, "https://example.com/novum.apk", 12L * 1024 * 1024, null),
                        ),
                        onCheck = {},
                        onDownload = onDownload,
                        onCancelDownload = {},
                    )
                }
            }
        }
    }
}
