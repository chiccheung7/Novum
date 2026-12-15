package com.novum.tv.ui.screen.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerOsdLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun bufferingArcHasClearPixelsAroundEveryRotatedEdge() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    BufferingIndicator(true, Modifier.testTag("buffering-bounds"))
                }
            }
        }
        compose.mainClock.advanceTimeBy(320)
        val bounds = compose.onNodeWithTag("buffering-bounds").fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertEquals(36f * density, bounds.width, 1f)
        assertEquals(36f * density, bounds.height, 1f)
        repeat(4) {
            compose.mainClock.advanceTimeBy(210)
            compose.waitForIdle()
            val bitmap = compose.onNodeWithTag("buffering-bounds").captureToImage().asAndroidBitmap()
            // The full arc, rounded end caps and antialiasing must fit inside its bounds.
            val background = bitmap.getPixel(0, 0)
            var paintedPixels = 0
            for (y in 1 until bitmap.height - 1) {
                for (x in 1 until bitmap.width - 1) {
                    if (bitmap.getPixel(x, y) != background) paintedPixels++
                }
            }
            assertTrue("The rotating buffering arc must actually be drawn", paintedPixels > bitmap.width)
            for (x in 0 until bitmap.width) {
                assertEquals(background, bitmap.getPixel(x, 0))
                assertEquals(background, bitmap.getPixel(x, bitmap.height - 1))
            }
            for (y in 0 until bitmap.height) {
                assertEquals(background, bitmap.getPixel(0, y))
                assertEquals(background, bitmap.getPixel(bitmap.width - 1, y))
            }
        }
    }

    @Test
    fun playbackInfoToolsTimelineAndCenteredTransportUseTheNewTvLayout() {
        val requesters = ControlItem.entries.associateWith { FocusRequester() }
        val progress = FocusRequester()
        var activated: ControlItem? = null
        val still = BitmapFactory.decodeFile(
            RepoPaths.root.resolve("feature/home/src/test/resources/art/art0.jpg").absolutePath,
        ).asImageBitmap()
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    Image(still, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(ControlScrimBrush))
                    PlayerControlOverlay(
                        title = "灯塔之下", logoUrl = null, episodeTitle = "第 2 季 · 第 4 集　灰烬与回声",
                        isPlaying = true, interactive = true,
                        focusedItem = ControlItem.PlayPause,
                        seekForwardStepSeconds = 10, seekBackStepSeconds = 5,
                        alpha = remember { mutableStateOf(1f) }, position = remember { mutableStateOf(1_938_000L) },
                        duration = remember { mutableStateOf(5_238_000L) }, buffered = remember { mutableStateOf(3_352_320L) },
                        scrubTarget = null, requesters = requesters, progressRequester = progress,
                        onFocusedItemChange = {},
                        onActivate = { activated = it },
                        playbackInfo = listOf("HEVC", "2160p", "24fps", "17.3Mbps"),
                        videoBadge = VideoBadge.DolbyVision, atmosTrack = true,
                        networkSpeedText = { "12.20MB/s" },
                        canSkipPrevious = true,
                        canSkipNext = true,
                    )
                }
            }
        }
        compose.runOnIdle { requesters.getValue(ControlItem.PlayPause).requestFocus() }
        val play = compose.onNodeWithContentDescription("暂停")
        play.assertIsFocused()
        compose.onNodeWithText("32:18").assertIsDisplayed()
        compose.onNodeWithText("-55:00").assertIsDisplayed()
        val title = compose.onNodeWithText("灯塔之下").fetchSemanticsNode().boundsInRoot
        val fields = listOf("HEVC", "2160p", "24fps", "17.3Mbps").map {
            compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        val infoBounds = fields.last()
        val vision = compose.onNodeWithContentDescription("Dolby Vision").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val atmos = compose.onNodeWithContentDescription("Dolby Atmos").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val firstTool = compose.onNodeWithContentDescription("字幕").fetchSemanticsNode().boundsInRoot
        (fields + vision + atmos).zipWithNext().forEach { (previous, next) ->
            assertTrue("Adjacent metadata items need 10–12dp of space", next.left - previous.right in 19f..25f)
            assertEquals(previous.center.y, next.center.y, 1f)
        }
        assertTrue(atmos.right < firstTool.left)
        assertTrue(vision.width > vision.height * 6 && atmos.width > atmos.height * 6)
        val networkBounds = compose.onNodeWithText("12.20MB/s").fetchSemanticsNode().boundsInRoot
        val progressBounds = compose.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot
        val tools = compose.onNodeWithContentDescription("更多")
        val toolBounds = tools.fetchSemanticsNode().boundsInRoot
        val seekRow = compose.onNodeWithContentDescription("后退5秒")
        val seekBounds = seekRow.fetchSemanticsNode().boundsInRoot
        val nextBounds = compose.onNodeWithContentDescription("下一集").fetchSemanticsNode().boundsInRoot
        val playBounds = play.fetchSemanticsNode().boundsInRoot
        assertTrue("The media identity belongs in the upper-left OSD slot", title.top < infoBounds.top)
        assertTrue("Playback metadata and quick actions sit above the timeline", infoBounds.top < progressBounds.top && toolBounds.top < progressBounds.top)
        assertTrue("Network throughput remains at the upper-right", networkBounds.top < infoBounds.top)
        assertTrue("The timeline is above the centered transport controls", progressBounds.bottom < seekBounds.top)
        assertEquals("Play/pause sits on the screen centerline",
            compose.onRoot().fetchSemanticsNode().boundsInRoot.center.x, playBounds.center.x, 1f)
        assertTrue("Previous and next controls share the transport row", kotlin.math.abs(nextBounds.center.y - seekBounds.center.y) < 4f)
        assertTrue("Seek buttons show the configured independent values", seekRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription) == "5 秒")
        compose.onNodeWithContentDescription("快进10秒").assertIsDisplayed()
        val forward = compose.onNodeWithContentDescription("快进10秒")
        for ((button, seconds) in listOf(seekRow to "5", forward to "10")) {
            val bounds = button.fetchSemanticsNode().boundsInRoot
            val number = compose.onNodeWithText(seconds, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals("Step is centered inside the arrow", bounds.center.x, number.center.x, 1f)
            assertTrue("Step fits inside the ring", number.width < bounds.width * .45f && number.height < bounds.height * .45f)
            assertTrue("Step sits at the center of the arc", kotlin.math.abs(bounds.center.y - number.center.y) <= 3f)
        }
        press("暂停", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        forward.assertIsFocused()
        press("快进10秒", NativeKeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithContentDescription("播放进度").assertIsFocused()
        press("播放进度", NativeKeyEvent.KEYCODE_DPAD_UP)
        tools.assertIsFocused()
        tools.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(ControlItem.More, activated)
        for (label in listOf("版本", "弹幕", "音轨", "字幕")) {
            compose.onNode(androidx.compose.ui.test.isFocused()).performKeyPress(
                KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_LEFT, 0)),
            )
            compose.onNodeWithContentDescription(label).assertIsFocused()
        }
        press("字幕", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithContentDescription("播放进度").assertIsFocused()
        press("播放进度", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        play.assertIsFocused()
        savePreview("player-osd-960.png")
    }

    @Test
    fun compactFormatRowKeepsMetadataAndBothMarksVisibleAcrossTrackChanges() {
        val info = listOf("HEVC", "2160p", "23.976fps", "17.3Mbps")
        val badge = mutableStateOf<VideoBadge?>(VideoBadge.DolbyVision)
        val atmos = mutableStateOf(true)
        compose.setContent {
            NovumTheme {
                PlaybackFormatRow(info, badge.value, atmos.value, Modifier.width(196.dp))
            }
        }
        val metadata = info.map { field ->
            val node = compose.onNodeWithText(field).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(layouts.single().hasVisualOverflow)
            node.fetchSemanticsNode().boundsInRoot
        }
        val vision = compose.onNodeWithContentDescription("Dolby Vision").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val audio = compose.onNodeWithContentDescription("Dolby Atmos").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(metadata.maxOf { it.bottom } <= vision.top)
        assertTrue(vision.right < audio.left && vision.width > vision.height * 5 && audio.width > audio.height * 5)

        compose.runOnIdle { badge.value = VideoBadge.Hdr10Plus }
        compose.onNodeWithContentDescription("Dolby Vision").assertDoesNotExist()
        compose.onNodeWithContentDescription("HDR10+").assertIsDisplayed()
        compose.runOnIdle { badge.value = VideoBadge.Hdr10; atmos.value = false }
        compose.onNodeWithContentDescription("HDR10+").assertDoesNotExist()
        compose.onNodeWithContentDescription("Dolby Atmos").assertDoesNotExist()
        compose.onNodeWithContentDescription("HDR10").assertIsDisplayed()
        compose.runOnIdle { badge.value = null }
        compose.onNodeWithContentDescription("HDR10").assertDoesNotExist()
        info.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }

    @Test
    fun anchoredMenuKeepsEachFocusedRowVisibleWhenScrollingInBothDirections() {
        val rows = (1..10).map { PlayerOsdMenuOption("Track $it", selected = it == 1) {} }
        compose.setContent {
            NovumTheme {
                PlayerOsdAnchoredMenu(
                    content = PlayerOsdMenuContent(PlayerOsdMenuPage.Audio, "音轨", rows),
                    anchorTop = 300.dp,
                    onBack = {},
                    onDismiss = {},
                )
            }
        }
        fun checkRow(index: Int) {
            compose.waitForIdle()
            val row = compose.onNodeWithText("Track $index").assertIsFocused().fetchSemanticsNode()
            val list = compose.onNodeWithTag("player-osd-list").fetchSemanticsNode().boundsInRoot
            assertTrue("Track $index clipped", row.boundsInRoot.height >= row.size.height - 1f)
            assertTrue("Track $index touches edge", row.boundsInRoot.top > list.top && row.boundsInRoot.bottom < list.bottom)
        }
        checkRow(1)
        for (direction in listOf(1, -1)) {
            val key = if (direction == 1) NativeKeyEvent.KEYCODE_DPAD_DOWN else NativeKeyEvent.KEYCODE_DPAD_UP
            for (index in if (direction == 1) 1..9 else 10 downTo 2) {
                compose.onNodeWithText("Track $index").performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, key)))
                checkRow(index + direction)
            }
        }
    }

    @Test
    fun quickMenusOpenAboveTheIconAndStayInsideTheTvSafeArea() {
        val provider = AboveAnchorPopupPositionProvider(Density(2f))
        val window = androidx.compose.ui.unit.IntSize(1920, 1080)
        val menu = androidx.compose.ui.unit.IntSize(680, 600)
        for (left in listOf(1260, 1372, 1484, 1596, 1708)) {
            val anchor = androidx.compose.ui.unit.IntRect(left, 712, left + 96, 808)
            val pos = provider.calculatePosition(anchor, window, androidx.compose.ui.unit.LayoutDirection.Ltr, menu)
            assertEquals(anchor.top - 16, pos.y + menu.height)
            assertTrue(pos.y >= 48 && pos.x >= 48 && pos.x + menu.width <= window.width - 48)
            assertTrue(anchor.center.x in pos.x..(pos.x + menu.width))
        }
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
