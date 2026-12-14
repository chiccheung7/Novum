package com.novum.tv.ui.screen.player

import android.graphics.Bitmap
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerOsdLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun transportAndSecondaryControlsRemainOneRemoteFocusRowWithVisibleTime() {
        val requesters = ControlItem.entries.associateWith { FocusRequester() }
        val progress = FocusRequester()
        var activated: ControlItem? = null
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    PlayerControlOverlay(
                        title = "测试作品", logoUrl = null, episodeTitle = "S01E02 · 第二集",
                        isPlaying = true, interactive = true,
                        focusedItem = ControlItem.PlayPause, speedText = "1.0x", scaleText = "默认",
                        seekForwardStepSeconds = 10, seekBackStepSeconds = 5,
                        alpha = remember { mutableStateOf(1f) }, position = remember { mutableStateOf(60_000L) },
                        duration = remember { mutableStateOf(3_600_000L) }, buffered = remember { mutableStateOf(90_000L) },
                        scrubTarget = null, requesters = requesters, progressRequester = progress,
                        onFocusedItemChange = {}, onActivate = { activated = it },
                    )
                }
            }
        }
        compose.runOnIdle { requesters.getValue(ControlItem.PlayPause).requestFocus() }
        val play = compose.onNodeWithContentDescription("暂停")
        play.assertIsFocused()
        compose.onNodeWithText("01:00").assertIsDisplayed()
        compose.onNodeWithText("-59:00").assertIsDisplayed()
        val title = compose.onNodeWithText("测试作品").fetchSemanticsNode().boundsInRoot
        val progressBounds = compose.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot
        val seekRow = compose.onNodeWithContentDescription("后退5秒").fetchSemanticsNode().boundsInRoot
        val playBounds = play.fetchSemanticsNode().boundsInRoot
        assertTrue("The media identity belongs in the upper-left OSD slot", title.bottom < seekRow.top)
        assertTrue("The transport row remains above the timeline", seekRow.top < progressBounds.top)
        assertTrue("Play/pause begins the horizontal seeker row", playBounds.right <= progressBounds.left)
        val forward = compose.onNodeWithContentDescription("快进10秒")
        press("暂停", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription("播放进度").assertIsFocused()
        press("播放进度", NativeKeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithContentDescription("后退5秒").assertIsFocused()
        press("后退5秒", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        forward.assertIsFocused()
        press("快进10秒", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription("倍速").assertIsFocused()
        press("倍速", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithContentDescription("播放进度").assertIsFocused()
        compose.runOnIdle { requesters.getValue(ControlItem.PlayPause).requestFocus() }
        play.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(ControlItem.PlayPause, activated) }
        savePreview("player-osd-960.png")
    }

    @Test
    fun panelLeavesMostOfVideoVisibleAndNarrowAdjustmentsKeepLabelsAndValuesReadable() {
        val delay = mutableStateOf(0L)
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    PlayerSettingsDrawer(
                        visible = true, initialTab = DrawerTab.Audio, onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = listOf(TrackOption("a", "English", true), TrackOption("b", "中文", false)),
                        textTracks = emptyList(), passthrough = false,
                        plan = PlaybackPlan("https://example.test/video", PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), null, 0L),
                        subtitle = "", audioLabel = "", subtitleLabel = "",
                        onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                        audioDelayMs = delay.value, onAudioDelayChanged = { delay.value = it },
                    )
                }
            }
        }
        compose.waitForIdle()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val panel = compose.onNodeWithTag("player-settings-drawer").fetchSemanticsNode().boundsInRoot
        assertTrue("Playback panel should leave over half the video visible", panel.width < root.width / 2f)
        assertTrue("Playback panel should have space above and below", panel.top > root.top && panel.bottom < root.bottom)
        val control = compose.onNodeWithContentDescription("音频延迟")
        control.performSemanticsAction(SemanticsActions.RequestFocus)
        control.assertIsFocused()
        compose.onNodeWithText("音频延迟").assertIsDisplayed()
        compose.onNodeWithText("0ms").assertIsDisplayed()
        val label = compose.onNodeWithText("音频延迟").fetchSemanticsNode().boundsInRoot
        val value = compose.onNodeWithText("0ms").fetchSemanticsNode().boundsInRoot
        assertTrue("Label and value must have separate space", label.right <= value.left)
        press("音频延迟", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.runOnIdle { assertEquals(100L, delay.value) }
        control.assertIsFocused()
        savePreview("player-drawer-audio-960.png")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w600dp-h338dp-land-xhdpi")
    fun maximumInterfaceAndFontSizesStackLongAdjustmentLabelsWithoutClippingOrLosingRemoteInput() {
        val step = mutableStateOf(10)
        val label = "快进 / 快退步长"
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                        // 600dp viewport × 42% panel, with the actual 16dp content padding on each side.
                        Box(Modifier.align(Alignment.CenterEnd).width(252.dp).padding(horizontal = 16.dp)) {
                            PlayerDrawerAdjustmentRow(
                                label = label, value = "${step.value}秒", fraction = .25f, stepCount = 5,
                                onClick = { step.value += 5 }, onStep = { step.value += it * 5 },
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val labelNode = compose.onNodeWithText(label)
        val control = compose.onNodeWithContentDescription(label)
        labelNode.assertIsDisplayed()
        compose.onNodeWithText("10秒").assertIsDisplayed()
        val labelBounds = labelNode.fetchSemanticsNode().boundsInRoot
        val controlBounds = control.fetchSemanticsNode().boundsInRoot
        assertTrue("Large text label should be above its control", labelBounds.bottom <= controlBounds.top)
        val layouts = mutableListOf<TextLayoutResult>()
        labelNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        compose.runOnIdle {
            assertEquals(1, layouts.size)
            assertFalse("Full long adjustment label must remain readable", layouts.single().hasVisualOverflow)
            assertFalse(layouts.single().isLineEllipsized(layouts.single().lineCount - 1))
        }
        control.performSemanticsAction(SemanticsActions.RequestFocus)
        press(label, NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        compose.runOnIdle { assertEquals(15, step.value) }
        control.assertIsFocused()
        compose.onNodeWithText("15秒").assertIsDisplayed()
        savePreview("player-drawer-adjustment-600-large-font.png")
    }

    private fun press(description: String, keyCode: Int) {
        compose.onNodeWithContentDescription(description).performKeyPress(
            KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, keyCode, 0)),
        )
        compose.waitForIdle()
    }

    private fun savePreview(filename: String) {
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val scaleX = bitmap.width / root.width
        val scaleY = bitmap.height / root.height
        val hotspots = JSONArray()
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
            val label = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
            val bounds = node.boundsInRoot
            val left = bounds.left.coerceAtLeast(root.left)
            val top = bounds.top.coerceAtLeast(root.top)
            val right = bounds.right.coerceAtMost(root.right)
            val bottom = bounds.bottom.coerceAtMost(root.bottom)
            if (label.isNotBlank() && right > left && bottom > top) hotspots.put(JSONObject()
                .put("label", label).put("x", (left - root.left) * scaleX)
                .put("y", (top - root.top) * scaleY).put("width", (right - left) * scaleX)
                .put("height", (bottom - top) * scaleY))
        }
        output.resolveSibling(output.nameWithoutExtension + ".hotspots.json").writeText(
            JSONObject().put("width", bitmap.width).put("height", bitmap.height).put("hotspots", hotspots).toString())
    }
}
