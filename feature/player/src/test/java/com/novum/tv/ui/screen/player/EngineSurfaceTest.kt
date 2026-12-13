package com.novum.tv.ui.screen.player

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EngineSurfaceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun surfaceMountAndPlayerReplacementKeepMedia3FrameRateRequestsOff() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = ExoPlayer.Builder(context).build()
        val second = ExoPlayer.Builder(context).build()
        val current = mutableStateOf<Player>(first)
        val mounted = mutableStateOf(true)
        try {
            first.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            second.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            compose.setContent {
                if (mounted.value) EngineVideoSurface(current.value, Modifier.fillMaxSize())
            }
            compose.runOnIdle {
                assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, first.videoChangeFrameRateStrategy)
                first.setPlaybackSpeed(2f)
            }
            compose.runOnIdle {
                assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, first.videoChangeFrameRateStrategy)
                current.value = second
            }
            compose.runOnIdle {
                assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, second.videoChangeFrameRateStrategy)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            compose.runOnIdle { first.release(); second.release() }
        }
    }
}
