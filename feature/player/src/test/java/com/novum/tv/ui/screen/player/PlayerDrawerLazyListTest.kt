package com.novum.tv.ui.screen.player

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.novum.tv.model.Episode
import com.novum.tv.model.DanmuConfig
import com.novum.tv.model.DanmuAnime
import com.novum.tv.model.DanmuEpisode
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class PlayerDrawerLazyListTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downFromEpisodesTargetsThePlayingFinaleAndUpStillReachesItsNeighbour() {
        val episodes = season(1, 1_000)
        compose.setContent { EpisodeDrawer(episodes, episodes.last().id) }
        press("选集", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(label(1_000)).assertIsDisplayed().assertIsFocused().assertIsSelected()
        press(label(1_000), NativeKeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(label(999)).assertIsFocused()
    }

    @Test fun quickReopenAfterBrowsingResetsTheListToThePlayingEpisode() {
        val visible = mutableStateOf(true)
        val episodes = season(1, 1_000)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EpisodeDrawer(episodes, "ep-900", visible.value, onClose = { visible.value = false })
        }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("player-drawer-list").performScrollToKey("ep-50")
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText(label(50)).assertIsDisplayed()
        compose.onNodeWithText(label(900)).assertDoesNotExist()
        press("选集", NativeKeyEvent.KEYCODE_BACK)
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithTag("closing").assertExists()
        compose.onNodeWithTag("player-drawer-list").assertExists()
        compose.runOnIdle { visible.value = true }
        compose.mainClock.advanceTimeBy(400)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(label(900)).assertIsDisplayed()
        press("选集", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(label(900)).assertIsFocused().assertIsDisplayed()
    }

    @Test fun lateSeasonRowsResolveThePlayingEpisodeWithoutStealingFocusFromTheTab() {
        val rows = mutableStateOf(season(1, 50))
        val playing = mutableStateOf("ep-40")
        compose.setContent { EpisodeDrawer(rows.value, playing.value) }
        compose.onNodeWithText(label(40)).assertIsDisplayed()
        compose.runOnIdle {
            rows.value = emptyList()
            playing.value = "season-2-ep-98"
        }
        compose.onNodeWithText("选集").assertIsFocused()
        compose.runOnIdle { rows.value = season(2, 100) }
        press("选集", NativeKeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(drawerEpisodeLabel(2, 98, "Bulk 98")).assertIsDisplayed().assertIsFocused()
    }

    private fun press(label: String, key: Int) {
        compose.onNodeWithText(label).assertIsFocused().performKeyPress(
            KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, key, 0)),
        )
        compose.waitForIdle()
    }

    private fun season(number: Int, size: Int) = (1..size).map { index ->
        val id = if (number == 1) "ep-$index" else "season-$number-ep-$index"
        Episode(id, "Bulk $index", number, index, false, 0L, 24, null, overview = null)
    }

    @Composable
    private fun EpisodeDrawer(
        episodes: List<Episode>,
        playing: String,
        visible: Boolean = true,
        onClose: () -> Unit = {},
    ) {
        NovumTheme {
            Box(Modifier.fillMaxSize().testTag(if (visible) "open" else "closing")) {
                PlayerSettingsDrawer(
                    visible = visible, initialTab = DrawerTab.Episodes, onTabsFocusChanged = {},
                    onClose = onClose,
                    audioTracks = emptyList(), textTracks = emptyList(), passthrough = false,
                    plan = PlaybackPlan("https://example.test/video", PlayMethod.DirectPlay,
                        emptyList(), emptyList(), emptyList(), null, 0L),
                    subtitle = "", audioLabel = "", subtitleLabel = "", onSelectAudio = {},
                    onSelectText = {}, onTogglePassthrough = {}, episodes = episodes, currentEpisodeId = playing,
                )
            }
        }
    }

    @Test fun aThousandEpisodesComposeOnlyVisibleRowsAndDpadTraversesPastTheViewport() {
        val episodes = season(1, 1_000)
        compose.setContent { EpisodeDrawer(episodes, "ep-900") }
        compose.waitForIdle()
        compose.onNodeWithText(label(900)).assertExists().performSemanticsAction(SemanticsActions.RequestFocus)
        for (index in 900 until 915) {
            compose.onNodeWithText(label(index)).performKeyPress(KeyEvent(NativeKeyEvent(
                0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0)))
            compose.waitForIdle()
            compose.onNodeWithText(label(index + 1)).assertIsFocused()
        }
        assertTrue(compose.onAllNodes(hasText("Bulk", substring = true)).fetchSemanticsNodes().size < 40)
        for (index in listOf(1_000, 1)) {
            compose.onNodeWithTag("player-drawer-list").performScrollToKey("ep-$index")
            val option = compose.onNodeWithText(label(index))
            option.performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            val node = option.assertIsFocused().fetchSemanticsNode()
            val viewport = compose.onNodeWithTag("player-drawer-list").fetchSemanticsNode().boundsInRoot
            assertTrue(node.boundsInRoot.height >= node.size.height - 1f)
            assertTrue(node.boundsInRoot.top > viewport.top && node.boundsInRoot.bottom < viewport.bottom)
        }
    }

    private fun label(index: Int) = drawerEpisodeLabel(1, index, "Bulk $index")

    @Test fun aThousandDanmuMatchesStayLazyAndTheLastMatchRemainsReachable() {
        val danmu = DanmuSession(config = DanmuConfig(enabled = true),
            search = DanmuSearch.Episodes(DanmuAnime("anime", "Anime"),
                (1..1_000).map { DanmuEpisode("match-$it", "Match $it") }, initialIndex = 987))
        compose.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    PlayerSettingsDrawer(
                        visible = true, initialTab = DrawerTab.Danmaku, onTabsFocusChanged = {},
                        audioTracks = emptyList(), textTracks = emptyList(), passthrough = false,
                        plan = PlaybackPlan("https://example.test/video", PlayMethod.DirectPlay,
                            emptyList(), emptyList(), emptyList(), null, 0L),
                        subtitle = "", audioLabel = "", subtitleLabel = "", onSelectAudio = {},
                        onSelectText = {}, onTogglePassthrough = {}, danmu = danmu,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("手动搜索").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Match 988").assertIsDisplayed().assertIsFocused()
        press("Match 988", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        press("Match 998", NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        press("Match 1000", NativeKeyEvent.KEYCODE_DPAD_LEFT)
        press("Match 990", NativeKeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Match 989").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithTag("player-drawer-list").performScrollToKey("danmu:match-1000")
        compose.onNodeWithText("Match 1000").assertExists()
        assertTrue(compose.onAllNodes(hasText("Match", substring = true)).fetchSemanticsNodes().size < 40)
    }
}
