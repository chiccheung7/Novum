package com.novum.tv.ui.screen.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.tv.material3.Text
import java.lang.reflect.Proxy
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerPlaybackSpeedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun externalRoomSpeedDrivesCadenceAndRetiredPlayerCannotOverwriteIt() {
        val first = FakePlayer(1f)
        val second = FakePlayer(1.5f)
        val current = mutableStateOf(first.instance)
        compose.setContent {
            val speed = rememberPlaybackSpeed(current.value)
            Text("speed=$speed cadence=${matchingFrameRate(true, 24f, speed)}")
        }
        compose.onNodeWithText("speed=1.0 cadence=24.0").assertExists()
        compose.runOnIdle { first.changeSpeed(1.25f) }
        compose.onNodeWithText("speed=1.25 cadence=30.0").assertExists()
        compose.runOnIdle { current.value = second.instance }
        compose.onNodeWithText("speed=1.5 cadence=36.0").assertExists()
        compose.runOnIdle {
            assertTrue(first.listeners.isEmpty())
            first.changeSpeed(2f)
        }
        compose.onNodeWithText("speed=1.5 cadence=36.0").assertExists()
    }

    private class FakePlayer(speed: Float) {
        var parameters = PlaybackParameters(speed)
        val listeners = mutableListOf<Player.Listener>()
        val instance = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, arguments ->
            when (method.name) {
                "getPlaybackParameters" -> parameters
                "addListener" -> { listeners += arguments!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= arguments!![0] as Player.Listener; null }
                "equals" -> proxy === arguments!![0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakePlayer"
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player
        fun changeSpeed(speed: Float) {
            parameters = PlaybackParameters(speed)
            listeners.toList().forEach { it.onPlaybackParametersChanged(parameters) }
        }
    }
}
