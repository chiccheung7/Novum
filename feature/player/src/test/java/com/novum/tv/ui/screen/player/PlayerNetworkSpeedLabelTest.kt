package com.novum.tv.ui.screen.player

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerNetworkSpeedLabelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun mainSpeedUsesByteUnitsWithoutAPrefix() {
        compose.setContent { NovumTheme { NetworkSpeedLabel(remember { mutableLongStateOf(100_000_000) }, null) } }
        compose.onNodeWithText("12.5 MB/s").assertIsDisplayed()
        compose.onNodeWithText("接收", substring = true).assertDoesNotExist()
    }

    @Test fun idlePrefetchShowsBufferedTimeInsteadOfAZeroSpeed() {
        val stats = PlayerLiveStats().apply { bufferedAheadSeconds = 42 }
        compose.setContent { NovumTheme { NetworkSpeedLabel(remember { mutableLongStateOf(0) }, stats) } }
        compose.onNodeWithText("已缓冲 42 秒").assertIsDisplayed()
        compose.onNodeWithText("0 KB/s").assertDoesNotExist()
    }
}
