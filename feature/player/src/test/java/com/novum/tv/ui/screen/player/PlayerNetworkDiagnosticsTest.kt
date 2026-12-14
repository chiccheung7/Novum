package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.player.EngineRuntimeStats
import com.novum.tv.core.player.IEmbyPlayerEngine
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerNetworkDiagnosticsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var rootView: android.view.View

    @Test
    fun upperRightOsdShowsLiveMegabytesWhileDetailedBufferStatsStayInInformation() {
        val previewPlayer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        val mounted = mutableStateOf(true)
        var network = NetworkTransferSample(receivedBitsPerSecond = 97_600_000, transferring = true)
        var runtime = EngineRuntimeStats(cacheAheadMs = 42_000)
        var runtimeReads = 0
        var displayReads = 0
        var networkReads = 0
        val engine = object : IEmbyPlayerEngine {
            override val player = previewPlayer
            override fun runtimeStats(): EngineRuntimeStats { runtimeReads++; return runtime }
            override fun release() = Unit
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                rootView = LocalView.current.rootView
                NovumTheme {
                    if (mounted.value) PlayerStage(
                        player = previewPlayer, engine = engine,
                        audioDelayMs = 0, onAudioDelayChanged = {},
                        subtitleDelayMs = 0, onSubtitleDelayChanged = {}, onRememberTrack = { _, _ -> },
                        plan = PlaybackPlan("https://fixture.example/video", PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), 3_600_000L, 60_000L),
                        videoAspectRatio = null, title = "测试作品", logoUrl = null, episodeTitle = "S01E02 · 第二集",
                        subtitle = "", subtitleSize = 2, subtitlesEnabled = true, nextEpisodeId = null,
                        onOpenEpisode = { _, _, _ -> }, onExit = {}, audioPassthrough = false,
                        onSetPassthrough = {}, networkSample = { networkReads++; network },
                        displayModeText = { displayReads++; null },
                    )
                }
            }
            settle()
            compose.runOnIdle {
                assertEquals(0, runtimeReads)
                assertEquals(0, displayReads)
                assertTrue("Network intervals still advance with the drawer closed", networkReads > 0)
            }
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val rate = compose.onNodeWithText("12.20MB/s").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("The live transfer rate belongs in the upper right corner",
                rate.left > root.left + root.width * .75f && rate.bottom < root.top + root.height * .25f)
            compose.onNodeWithText("42 秒", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("播放").assertIsFocused()
            for (label in listOf("后退5秒", "快进10秒", "字幕", "音轨", "弹幕", "版本", "更多", "播放进度")) {
                compose.onNodeWithContentDescription(label).assertIsDisplayed()
            }
            compose.onNodeWithContentDescription("倍速").assertDoesNotExist()
            compose.onNodeWithContentDescription("画面比例").assertDoesNotExist()
            savePreview()

            compose.runOnIdle { network = network.copy(receivedBitsPerSecond = 100_000_000) }
            settle()
            compose.onNodeWithText("12.20MB/s").assertDoesNotExist()
            compose.onNodeWithText("12.50MB/s").assertIsDisplayed()
            compose.onNodeWithText("12.5 MB/s").assertDoesNotExist()
            compose.onNodeWithContentDescription("播放").assertIsFocused()

            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_MENU, 0)))
            settle()
            compose.onNodeWithText("信息").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            scrollTo("12.5 MB/s")
            scrollTo("42 秒")
            compose.runOnIdle {
                network = network.copy(receivedBitsPerSecond = 64_000_000)
                runtime = EngineRuntimeStats(cacheAheadMs = 60_000)
            }
            settle()
            scrollTo("8.0 MB/s")
            scrollTo("60 秒")
            compose.onNodeWithText("12.5 MB/s").assertDoesNotExist()
            compose.runOnIdle { network = network.copy(receivedBitsPerSecond = 0, transferring = false) }
            settle()
            scrollTo("0 KB/s")
            compose.runOnIdle { assertTrue(runtimeReads > 0 && displayReads > 0) }
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0, 0,
                NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK, 0)))
            settle()
            compose.onNodeWithText("0.00MB/s").assertIsDisplayed()
            val readsAfterClose = runtimeReads to displayReads
            val networkAfterClose = networkReads
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(readsAfterClose, runtimeReads to displayReads)
                assertTrue(networkReads > networkAfterClose)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            settle()
            previewPlayer.release()
        }
    }

    @Test
    fun bufferingKeepsItsStateIndicatorWithoutNetworkNumbers() {
        val visible = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    BufferingIndicator(visible.value)
                }
            }
        }
        settle()
        compose.onNodeWithContentDescription("正在缓冲").assertIsDisplayed()
        compose.onNodeWithText("KB/s", substring = true).assertDoesNotExist()
        compose.onNodeWithText("MB/s", substring = true).assertDoesNotExist()
        compose.runOnIdle { visible.value = false }
        settle()
        compose.onNodeWithContentDescription("正在缓冲").assertDoesNotExist()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(640)
        compose.waitForIdle()
    }

    private fun scrollTo(text: String) {
        compose.mainClock.autoAdvance = true
        try {
            compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = false
        }
    }

    private fun savePreview() {
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/player-osd-selected.png")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        // PlayerStage mounts AndroidView video/subtitle surfaces. The multi-window
        // screenshot fallback calls List.getFirst(), unavailable on this JDK 17
        // test runtime; draw the same local fixture view as the other stage tests.
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(bitmap))
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }
}
