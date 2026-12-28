package com.novum.tv.ui.screen.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.ui.component.NovumFocusScrollTuning
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w640dp-h360dp-land-mdpi")
class DetailTrackControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun enlargedActionsStayReachableWithLeftAndRightAndDispatchOnlyTheChosenTool() {
        val actions = mutableListOf<String>()
        val available = mutableStateOf(false)
        val data = MediaDetail(
            id = "series", title = "测试", type = "Series", year = null, rating = null, officialRating = null,
            runtimeMinutes = 45, overview = null, genres = emptyList(), posterUrl = null, backdropUrl = null,
            isFavorite = false, played = false, resumePositionMs = 0L, childCount = null,
            premiereDate = null, status = null, cast = emptyList(), studios = emptyList(),
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                NovumTheme {
                    NovumFocusScrollTuning {
                        Box(Modifier.width(524.dp)) {
                            ActionRow(
                                data = data,
                                episode = Episode("ep", "测试", 1, 1, false, 1_000L, 45, null, overview = null),
                                playFocus = remember { FocusRequester() },
                                onPlay = { actions.add("播放") }, onPlayLongClick = null, onReplayLongClick = null,
                                onToggleFavorite = {}, onTogglePlayed = {}, onOpenOverview = {}, onMarkSeasonMenuOpen = {},
                                onChooseVersion = { actions.add("版本") },
                                onChooseSubtitle = if (available.value) ({ actions.add("字幕") }) else null,
                                onChooseAudio = if (available.value) ({ actions.add("音轨") }) else null,
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("选择音轨").assertDoesNotExist()
        compose.onNodeWithContentDescription("选择字幕").assertDoesNotExist()
        val play = compose.onNodeWithText("播放 S01E01")
        play.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { available.value = true }
        val icons = listOf("从头播放", "收藏", "标为已看", "展开简介", "选择版本", "选择字幕", "选择音轨")
        val buttons = listOf(play) + icons.map { compose.onNodeWithContentDescription(it) }
        buttons.forEachIndexed { index, button ->
            val bounds = button.assertIsFocused().assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("焦点按钮未完整显示 $bounds", bounds.left >= 0.dp && bounds.right <= 524.dp)
            if (index >= buttons.size - 3) button.performKeyInput { pressKey(Key.DirectionCenter) }
            if (index < buttons.lastIndex) button.performKeyInput { pressKey(Key.DirectionRight) }
        }
        assertEquals(listOf("版本", "字幕", "音轨"), actions)
        buttons.drop(1).asReversed().forEach { it.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) } }
        play.assertIsFocused().assertIsDisplayed()
    }

    @Test fun subtitleDialogFocusesTheResolvedTrackAndMapsRemoteChoicesPastOff() {
        val choices = mutableListOf<Int>()
        compose.setContent {
            NovumTheme {
                DetailTrackDialog(
                    isSubtitle = true,
                    tracks = listOf(MediaTrackOption("简体", "chi"), MediaTrackOption("繁体", "chi")),
                    selectedIndex = 1, onSelect = { choices.add(it) }, onDismiss = {},
                )
            }
        }
        focusDialog()
        compose.onNodeWithText("跟随设置").assertDoesNotExist()
        compose.onNodeWithText("繁体").assertIsSelected().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("简体").assertIsFocused()
        compose.runOnIdle { assertTrue(choices.isEmpty()) }
        compose.onNodeWithText("简体").performKeyInput {
            pressKey(Key.DirectionCenter)
            pressKey(Key.DirectionUp)
        }
        compose.onNodeWithText("关闭字幕").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(listOf(0, SUBTITLES_OFF), choices) }
    }

    @Test fun disabledSubtitlesFocusOffWithoutSavingAnyChoice() {
        compose.setContent {
            NovumTheme {
                DetailTrackDialog(
                    isSubtitle = true, tracks = listOf(MediaTrackOption("简体", "chi")),
                    selectedIndex = SUBTITLES_OFF, onSelect = { error("打开列表不应写入选择") }, onDismiss = {},
                )
            }
        }
        focusDialog()
        compose.onNodeWithText("关闭字幕").assertIsFocused().assertIsSelected()
    }

    @Test fun audioDialogUsesTheIndexForDuplicateLabelsAndOmitsSubtitleOff() {
        val choices = mutableListOf<Int>()
        compose.setContent {
            NovumTheme {
                DetailTrackDialog(
                    isSubtitle = false,
                    tracks = listOf(MediaTrackOption("英语", "eng"), MediaTrackOption("英语", "eng")),
                    selectedIndex = 1, onSelect = { choices.add(it) }, onDismiss = {},
                )
            }
        }
        focusDialog()
        compose.onNodeWithText("跟随设置").assertDoesNotExist()
        compose.onNodeWithText("关闭字幕").assertDoesNotExist()
        compose.onNode(hasText("英语") and isSelected()).assertIsFocused().assertIsSelected().performKeyInput {
            pressKey(Key.DirectionCenter)
            pressKey(Key.DirectionUp)
        }
        compose.onNode(hasText("英语") and !isSelected()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(listOf(1, 0), choices) }
    }

    private fun focusDialog() {
        compose.runOnUiThread { ShadowDialog.getLatestDialog().window!!.decorView.dispatchWindowFocusChanged(true) }
        compose.waitForIdle()
    }
}
