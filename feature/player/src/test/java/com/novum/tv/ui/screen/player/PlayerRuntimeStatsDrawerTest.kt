package com.novum.tv.ui.screen.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.novum.tv.core.player.EngineRuntimeStats
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerRuntimeStatsDrawerTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var rootView: android.view.View
    private var densityPx = 1f

    @Test fun unknownIsNotReportedAsZeroAndMeasuredZeroIsVisibleAtLargeFontSize() {
        val stats = PlayerLiveStats().apply { engineType = PlayerEngineType.MdkExperimental }
        compose.setContent {
            rootView = LocalView.current.rootView
            val density = LocalDensity.current
            densityPx = density.density
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                NovumTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlayerSettingsDrawer(
                            visible = true, initialTab = DrawerTab.Quality, onTabsFocusChanged = {},
                            modifier = Modifier.align(Alignment.CenterEnd), audioTracks = emptyList(), textTracks = emptyList(),
                            passthrough = false,
                            plan = PlaybackPlan(url = "https://private.invalid/movie?api_key=never-visible", method = PlayMethod.DirectPlay,
                                audioTracks = emptyList(), subtitleTracks = emptyList(), subtitles = emptyList(), durationMs = null, startPositionMs = 0),
                            subtitle = "", audioLabel = "", subtitleLabel = "", onSelectAudio = {}, onSelectText = {}, onTogglePassthrough = {},
                            liveStats = stats,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(4, compose.onAllNodesWithText("未知").fetchSemanticsNodes().size)
        compose.onNodeWithText("0 帧").assertDoesNotExist()
        compose.onNodeWithText("0 秒").assertDoesNotExist()
        compose.onNodeWithText("never-visible", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            stats.runtime = EngineRuntimeStats(videoCodec = "hevc", droppedFrames = 0, decoderDroppedFrames = 2, cacheAheadMs = 0)
        }
        compose.waitForIdle()
        assertEquals(2, compose.onAllNodesWithText("未知").fetchSemanticsNodes().size)
        compose.onNodeWithText("0 帧").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2 帧").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0 秒").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("信息").assertIsFocused()
        // Exercise the TV page-scroll path, including the final padding beyond ScrollTo's
        // minimum partially-visible position, before checking clearance from the fade.
        compose.onNodeWithText("信息").performKeyPress(ComposeKeyEvent(NativeKeyEvent(
            0, 0, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0,
        )))
        compose.waitForIdle()
        val valueBounds = compose.onNodeWithText("0 秒").fetchSemanticsNode().boundsInRoot
        val viewportBounds = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("0 秒")))
            .fetchSemanticsNode().boundsInRoot
        assertTrue("The final cache value must fully clear the 18dp bottom fade",
            valueBounds.bottom <= viewportBounds.bottom - 18f * densityPx)
        savePreview()
    }

    private fun savePreview() {
        compose.mainClock.advanceTimeBy(800L)
        compose.waitForIdle()
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/drawer-runtime-stats.png")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(bitmap))
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }
}
