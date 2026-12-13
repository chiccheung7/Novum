package com.novum.tv.ui.screen.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.testing.RepoPaths
import com.novum.tv.update.AppRelease
import com.novum.tv.update.UpdatePhase
import com.novum.tv.update.UpdateState
import com.novum.tv.update.UpdateError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsUpdateTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun downloadConfirmationUsesFullFormattedNotesAndRetainsRemoteActions() {
        var downloads = 0
        val tail = "升级前请先备份设置。"
        val notes = "## 改进\n" + "- 修复长说明的显示与滚动。\n".repeat(30) + "\n## 注意事项\n$tail"
        showUpdate(notes, onDownload = { downloads++ })
        openUpdateDialog()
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
        openUpdateDialog()

        composeRule.onNodeWithText("此版本未提供更新说明。", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleKeepsLongNotesScrollableAndBothActionsClearOfThePanel() {
        val notes = "## 修改说明\n" + "- 修复更新弹层与长说明显示。\n".repeat(80) + "\n请先备份设置。"
        showUpdate(notes)
        openUpdateDialog()
        saveDialogPreview("update-long-notes-800x450.png")
        val cancel = composeRule.onNode(hasText("稍后") and hasClickAction()).assertIsFocused().assertIsDisplayed()
        val confirm = composeRule.onNode(hasText("下载") and hasClickAction()).assertIsDisplayed()
        val body = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val bodyBounds = body.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val window = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        val confirmBounds = confirm.fetchSemanticsNode().boundsInRoot
        assertTrue("Long notes leave a usable reading viewport", bodyBounds.height >= 100f)
        assertTrue("Body leaves fixed actions below it", bodyBounds.bottom < cancelBounds.top)
        assertTrue("Focused action scale fits inside the panel's inner padding",
            confirmBounds.right + confirmBounds.width * 0.05f < window.right - 24f &&
                cancelBounds.bottom + cancelBounds.height * 0.05f < window.bottom - 24f)
        assertTrue("Buttons leave room for focus scaling", cancelBounds.right < confirmBounds.left - 12f)
        cancel.performKeyInput { pressKey(Key.DirectionUp) }
        body.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        assertTrue(body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, Float.MAX_VALUE) }
        val range = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(range.maxValue(), range.value(), 0.5f)
        body.performKeyInput { pressKey(Key.DirectionDown) }
        cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        confirm.assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleKeepsDownloadCancellationLabelsCompleteAndRemoteActionsReachable() {
        var cancellations = 0
        val state = mutableStateOf(UpdateState(UpdatePhase.Downloading, release(), downloadedBytes = 6L * 1024 * 1024))
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController(), LocalDensity provides Density(1f, 1f)) {
                NovumTheme { SettingsUpdate(state.value, {}, {}, { cancellations++ }) }
            }
        }
        composeRule.onNodeWithText("正在下载 · 50%", useUnmergedTree = true).assertIsDisplayed()
        openUpdateDialog()
        listOf("继续下载", "取消下载").forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("$text must be complete", !layouts.single().hasVisualOverflow)
        }
        composeRule.onNodeWithText("继续下载").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("取消下载").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, cancellations) }
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun failedDownloadStillOffersTheCompleteNotesAndRetryAction() {
        var downloads = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme {
                    SettingsUpdate(UpdateState(UpdatePhase.Failed, release("完整更新说明"), error = UpdateError.Network),
                        {}, { downloads++ }, {})
                }
            }
        }
        composeRule.onNodeWithText("无法连接 GitHub，请检查网络后重试。").assertIsDisplayed()
        openUpdateDialog()
        composeRule.onNodeWithText("完整更新说明", substring = true).assertExists()
        composeRule.onNodeWithText("下载").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, downloads) }
    }

    @Test
    fun completedDownloadDoesNotResurrectTheOldCancellationDialogOnANewDownload() {
        val state = mutableStateOf(UpdateState(UpdatePhase.Downloading, release()))
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme { SettingsUpdate(state.value, {}, {}, {}) }
            }
        }
        openUpdateDialog()
        composeRule.onNodeWithText("取消下载？").assertIsDisplayed()
        composeRule.runOnIdle { state.value = state.value.copy(phase = UpdatePhase.Ready) }
        composeRule.onNodeWithText("取消下载？").assertDoesNotExist()
        composeRule.runOnIdle { state.value = state.value.copy(phase = UpdatePhase.Downloading) }
        composeRule.onNodeWithText("取消下载？").assertDoesNotExist()
    }

    private fun release(notes: String = "更新说明") =
        AppRelease("9.8.7", notes, "https://example.com/novum.apk", 12L * 1024 * 1024, null)

    private fun openUpdateDialog() {
        // Exercise the official TV ListItem's key-up activation path used by a remote.
        composeRule.onNode(hasText("检查更新") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
    }

    private fun saveDialogPreview(filename: String) {
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        val output = RepoPaths.root.resolve(".workbuddy/dialog-layout/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        composeRule.runOnIdle {
            val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView
            val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(35, 42, 54))
            decor.draw(canvas)
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }

    private fun showUpdate(notes: String, onDownload: () -> Unit = {}) {
        composeRule.setContent {
            CompositionLocalProvider(LocalNovumToast provides NovumToastController()) {
                NovumTheme {
                    SettingsUpdate(
                        state = UpdateState(
                            phase = UpdatePhase.Available,
                            release = release(notes),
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
