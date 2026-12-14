package com.novum.tv.ui.screen.player

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.core.player.EngineRuntimeStats
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.VideoSpec
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Current production components with offline example data, for the interactive preview gallery. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerCurrentPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun episodes() = showDrawer(DrawerTab.Episodes, "player-current-episodes")
    @Test fun versions() = showDrawer(DrawerTab.Versions, "player-current-versions")
    @Test fun overview() = showDrawer(DrawerTab.Overview, "player-current-overview")
    @Test fun audio() = showDrawer(DrawerTab.Audio, "player-current-audio")
    @Test fun subtitles() = showDrawer(DrawerTab.Subtitle, "player-current-subtitles")
    @Test fun danmaku() = showDrawer(DrawerTab.Danmaku, "player-current-danmaku")
    @Test fun information() = showDrawer(DrawerTab.Quality, "player-current-information")
    @Test fun playback() = showDrawer(DrawerTab.Playback, "player-current-playback")

    private fun showDrawer(tab: DrawerTab, name: String) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            var audio by androidx.compose.runtime.remember { mutableStateOf(AUDIO) }
            var subtitles by androidx.compose.runtime.remember { mutableStateOf(SUBTITLES) }
            var settings by androidx.compose.runtime.remember { mutableStateOf(AppSettings()) }
            var danmu by androidx.compose.runtime.remember {
                mutableStateOf(DanmuSession(
                    config = DanmuConfig(enabled = true),
                    load = DanmuLoad.Loaded("sample-episode-2", 128, "第二集", manual = false),
                ))
            }
            NovumTheme {
                Box(Modifier.fillMaxSize().background(NovumPalette.Ink)) {
                    PlayerSettingsDrawer(
                        visible = true, initialTab = tab, onTabsFocusChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                        audioTracks = audio, textTracks = subtitles, passthrough = false,
                        plan = PLAN, title = "示例剧集", subtitle = "直接播放",
                        audioLabel = "AAC", subtitleLabel = "简体中文",
                        onSelectAudio = { selected -> audio = audio.map { it.copy(selected = it.id == selected.id) } },
                        onSelectText = { selected -> subtitles = subtitles.map { it.copy(selected = it.id == selected.id) } },
                        onTogglePassthrough = {},
                        episodes = EPISODES, currentEpisodeId = "episode-2",
                        versions = VERSIONS, versionTitlePrefix = "示例剧集 · S01E02", selectedVersionId = "source-1080",
                        overview = "这是用于离线界面预览的示例简介。实际播放时，这里显示媒体库返回的作品或分集简介。",
                        playbackSettings = settings, onPlaybackSettingsChanged = { settings = it },
                        onSeekForwardStepSecondsChanged = { settings = settings.copy(seekForwardStepSeconds = it) },
                        onSeekBackStepSecondsChanged = { settings = settings.copy(seekBackStepSeconds = it) },
                        danmu = danmu, danmuSearchPrefill = "示例剧集",
                        danmuActions = DanmuActions(
                            setEnabled = { danmu = danmu.copy(config = danmu.config.copy(enabled = it)) },
                            updateConfig = { danmu = danmu.copy(config = it(danmu.config)) },
                            adjustOffset = { danmu = danmu.copy(offsetMs = danmu.offsetMs + it) },
                            resetOffset = { danmu = danmu.copy(offsetMs = 0L) },
                            retry = {}, searchAnime = {}, openAnime = {}, selectEpisode = {}, closeSearch = {}, useAutoMatch = {},
                        ),
                        liveStats = androidx.compose.runtime.remember {
                            PlayerLiveStats().apply { runtime = EngineRuntimeStats.EMPTY }
                        },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        assertTrue(compose.onNodeWithTag("player-settings-drawer").fetchSemanticsNode().boundsInRoot.width > 0f)
        savePreview(name)
    }

    private fun savePreview(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val output = RepoPaths.root.resolve("feature/player/build/reports/ui-preview/$name.png")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        // Bounds come from the same real semantics tree as the captured component, in pixels.
        val hotspots = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().mapNotNull { node ->
            val bounds = node.boundsInRoot
            if (bounds.width <= 0f || bounds.height <= 0f || bounds.right <= 0f || bounds.bottom <= 0f ||
                bounds.left >= bitmap.width || bounds.top >= bitmap.height) return@mapNotNull null
            val text = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString(" ") { it.text }
            val description = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
            JSONObject()
                .put("label", text.ifBlank { description })
                .put("left", bounds.left)
                .put("top", bounds.top)
                .put("right", bounds.right)
                .put("bottom", bounds.bottom)
        }
        output.resolveSibling("$name.hotspots.json").writeText(
            JSONObject().put("width", bitmap.width).put("height", bitmap.height)
                .put("state", name).put("hotspots", JSONArray(hotspots))
                .put("data", "offline-example").toString(),
        )
    }

    private companion object {
        val AUDIO = listOf(
            TrackOption("audio-zh", "普通话 · 2 声道", true, language = "zh", codec = "AAC", channels = 2),
            TrackOption("audio-en", "英语 · 6 声道", false, language = "en", codec = "AC-3", channels = 6),
        )
        val SUBTITLES = listOf(
            TrackOption(TEXT_OFF_ID, "关闭字幕", false),
            TrackOption("subtitle-zh", "简体中文", true, language = "zh", sampleMimeType = "application/x-subrip"),
            TrackOption("subtitle-en", "English", false, language = "en", sampleMimeType = "text/vtt"),
        )
        val VERSIONS = listOf(
            MediaVersionOption("source-1080", resolution = "1080p", dynamicRange = "SDR", bitrate = "8 Mbps"),
            MediaVersionOption("source-4k", resolution = "4K", dynamicRange = "HDR10", bitrate = "24 Mbps"),
        )
        val EPISODES = (1..6).map { number ->
            Episode("episode-$number", "第${number}集", 1, number, played = number == 1,
                progressMs = if (number == 2) 360_000L else 0L, runtimeMinutes = 24, imageUrl = null,
                overview = "第${number}集的离线示例简介。实际内容由当前媒体库提供。")
        }
        val PLAN = PlaybackPlan("https://offline-preview.invalid/video", PlayMethod.DirectPlay,
            emptyList(), emptyList(), emptyList(), 1_440_000L, 360_000L,
            videoSpec = VideoSpec(1920, 1080, "h264", 8_000_000L, 24f, container = "mkv",
                audioCodec = "aac", audioChannels = 2))
    }
}
