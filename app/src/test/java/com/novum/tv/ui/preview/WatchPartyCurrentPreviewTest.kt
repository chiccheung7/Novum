@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.novum.tv.ui.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.data.repository.uhd.WatchPartyMedia
import com.novum.tv.data.repository.uhd.WatchPartyMember
import com.novum.tv.data.repository.uhd.WatchPartyRoom
import com.novum.tv.data.repository.uhd.WatchPartyState
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumNavigationDrawer
import com.novum.tv.ui.component.NovumNavigationRailWidth
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.component.novumTabScrollBottomInset
import com.novum.tv.ui.screen.player.WatchPartyPageContent
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Full current app wrapper and production page content, supplied only with offline room state. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchPartyCurrentPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun renderLobby() = render(Scene.Lobby)
    @Test fun renderRoom() = render(Scene.Room)
    @Test fun renderHost() = render(Scene.Host)

    private fun render(scene: Scene) {
        val state = when (scene) {
            Scene.Lobby -> WatchPartyState()
            Scene.Room -> WatchPartyState(room = room, connected = true)
            Scene.Host -> WatchPartyState(room = room, connected = true, isHost = true)
        }
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(1280.dp, 720.dp).background(NovumPalette.Ink)) {
                        CurrentWatchPartyScreen(state)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
        compose.onNodeWithContentDescription("同播").assertIsDisplayed()
        when (scene) {
            Scene.Lobby -> {
                compose.onNodeWithText("与朋友同步观看").assertIsDisplayed()
                compose.onNodeWithText("加入朋友的房间").assertIsDisplayed()
            }
            Scene.Room, Scene.Host -> {
                compose.onNodeWithText("48261503").assertIsDisplayed()
                compose.onNodeWithText("进入同播播放").assertIsDisplayed()
                compose.onNodeWithText("林远 · 在线").assertIsDisplayed()
            }
        }
        if (scene == Scene.Host) compose.onNodeWithText("移交房主给 小满").assertIsDisplayed()
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview").apply { mkdirs() }
        var screenshot: Bitmap? = null
        compose.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertEquals(1280, view.width)
            assertEquals(720, view.height)
            screenshot = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).also {
                view.invalidate()
                view.draw(Canvas(it))
            }
        }
        val image = output.resolve("current-watchparty-${scene.id}.png")
        image.outputStream().use {
            assertTrue(requireNotNull(screenshot).compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        assertTrue(image.length() > 0)
        val hotspots = compose.onAllNodes(hasClickAction() or hasSetTextAction()).fetchSemanticsNodes().mapNotNull { node ->
            val bounds = node.boundsInRoot
            if (bounds.width <= 0 || bounds.height <= 0 || bounds.right <= 0 || bounds.bottom <= 0 ||
                bounds.left >= 1280 || bounds.top >= 720) return@mapNotNull null
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val label = (description + text).distinct().joinToString(" · ")
            buildJsonObject {
                put("label", label)
                put("target", hotspotTarget(label))
                put("x", bounds.left.coerceAtLeast(0f))
                put("y", bounds.top.coerceAtLeast(0f))
                put("width", bounds.right.coerceAtMost(1280f) - bounds.left.coerceAtLeast(0f))
                put("height", bounds.bottom.coerceAtMost(720f) - bounds.top.coerceAtLeast(0f))
                put("enabled", node.config.getOrNull(SemanticsProperties.Disabled) == null)
            }
        }
        val metadata = buildJsonObject {
            put("page", "watchparty-${scene.id}")
            put("image", image.name)
            put("width", 1280)
            put("height", 720)
            put("source", "WatchPartyPageContent + exact WatchPartyScreen scaffold/scroll/padding + NovumNavigationDrawer")
            put("state", if (scene == Scene.Lobby) "lobby" else if (scene == Scene.Host) "connected-host" else "connected-member")
            put("dataNote", "离线虚构房间/成员/邀请码；不构造仓储，不执行HTTP或WebSocket，不使用外部图片。")
            put("navigation", "production closed 80dp navigation rail")
            put("backTarget", "home")
            put("scrollNote", "生产纵向滚动首屏；超出视口的管理按钮不伪造可见热点。")
            put("hotspots", buildJsonArray { hotspots.forEach { add(it) } })
        }
        output.resolve("current-watchparty-${scene.id}.hotspots.json").writeText(metadata.toString())
        println("UI_PREVIEW ${image.absolutePath}")
    }

    @Composable
    private fun CurrentWatchPartyScreen(state: WatchPartyState) {
        val navigation = remember {
            NovumTabNavigationState().apply {
                modalDrawer = true
                active = true
                headerAvailable = true
            }
        }
        CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
            NovumNavigationDrawer(
                current = NovumNavTab.WatchParty, enabled = true, navigation = navigation,
                onNavigate = {}, showCalendar = true, showWatchParty = true,
            ) {
                val scroll = rememberScrollState()
                NovumTabScrollBinding(scroll)
                NovumContentScaffold(Modifier.fillMaxSize().padding(start = NovumNavigationRailWidth)
                    .novumTabContentFocus()) {
                    NovumNoScrollDeadZone {
                        Column(Modifier.fillMaxSize().verticalScroll(scroll)
                            .padding(bottom = novumTabScrollBottomInset()),
                            verticalArrangement = Arrangement.spacedBy(24.dp)) {
                            WatchPartyPageContent(
                                state = state, onOpenMedia = { _, _, _ -> }, onJoin = {}, onLeave = {},
                                onLock = {}, onTransfer = {}, onKick = {},
                                modifier = Modifier.padding(top = 12.dp, bottom = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun hotspotTarget(label: String): String = when (label) {
        "首页" -> "home"
        "媒体库" -> "libraries"
        "收藏" -> "favorites"
        "日历" -> "calendar"
        "同播" -> "watchparty-lobby"
        "搜索" -> "search"
        "设置" -> "settings"
        "进入同播播放" -> "player"
        "加入房间" -> "watchparty-room"
        "退出同播房间", "结束所有人的同播" -> "watchparty-lobby"
        else -> "watchparty-action"
    }

    private enum class Scene(val id: String) { Lobby("lobby"), Room("room"), Host("host") }
    private val room = WatchPartyRoom(
        id = "preview-room-2026", invite = "48261503", hostId = "preview-host",
        media = WatchPartyMedia("movie", "preview-movie", "preview-asset"),
        members = listOf(
            WatchPartyMember("preview-host", "林远", online = true, status = "ready"),
            WatchPartyMember("preview-member", "小满", online = true, status = "ready"),
        ),
        phase = "paused", positionMs = 1_320_000, serverMs = 0, rate = 1f, intent = false,
        epoch = 1, term = 1, revision = 1, locked = false, maxMembers = 10,
    )
}
