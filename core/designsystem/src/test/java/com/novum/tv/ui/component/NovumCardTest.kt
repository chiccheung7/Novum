package com.novum.tv.ui.component

import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 卡片组件测试：标题渲染、点击回调、可聚焦性。
 *
 * 使用 1920×1080dp 的 TV 画布，避免默认手机尺寸裁掉卡片。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class NovumCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsTitleAndSubtitle() {
        composeRule.setContent {
            NovumTheme {
                NovumCard(title = "星际穿越", subtitle = "2014 · 169 分钟", onClick = {})
            }
        }

        composeRule.onNodeWithText("星际穿越").assertIsDisplayed()
        composeRule.onNodeWithText("2014 · 169 分钟").assertIsDisplayed()
    }

    @Test
    fun clickInvokesCallback() {
        var clicked = false
        composeRule.setContent {
            NovumTheme {
                NovumCard(title = "沙丘 2", onClick = { clicked = true })
            }
        }

        // 官方标准卡：点击/索焦语义锚在图区 Card 节点（contentDescription = 片名）。
        // tv-material Surface 无 pointer input（TV 靠 D-pad Enter），点击必须走语义动作
        composeRule.onNodeWithContentDescription("沙丘 2")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue("卡片点击回调未触发", clicked)
    }

    @Test
    fun canTakeFocus() {
        composeRule.setContent {
            NovumTheme {
                NovumCard(title = "焦点测试", onClick = {})
            }
        }

        // 官方卡基座的语义树自带 RequestFocus 动作（官方 focusTarget 合并上来）
        composeRule.onNodeWithContentDescription("焦点测试")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("焦点测试").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun movingFocusDoesNotRemeasureCaptionedCards() {
        val measures = IntArray(3)
        composeRule.setContent {
            NovumTheme {
                Row(Modifier.padding(28.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    repeat(3) { index ->
                        NovumCard("卡片$index", subtitle = "分集资料", width = 160.dp,
                            modifier = Modifier.layout { measurable, constraints ->
                                measures[index]++
                                val placeable = measurable.measure(constraints)
                                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                            })
                    }
                }
            }
        }
        fun focus(index: Int) {
            composeRule.onNodeWithContentDescription("卡片$index")
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
        }
        focus(0)
        val before = measures.toList()
        listOf(1, 2, 0, 2, 1, 0).forEach(::focus)
        assertEquals("Focus feedback should leave the card layout unchanged", before, measures.toList())
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun resumeAndEpisodeLogosStaySmallAndInsideTheArtworkWhenFocused() {
        composeRule.setContent {
            NovumTheme {
                Row(Modifier.padding(28.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    NovumCard("继续观看", width = 199.dp, logoUrl = "fixture://resume-logo")
                    NovumCard("选集", width = 280.dp, logoUrl = "fixture://episode-logo")
                }
            }
        }
        for (title in listOf("继续观看", "选集")) {
            composeRule.onNodeWithContentDescription(title)
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
            val card = composeRule.onNodeWithContentDescription(title).fetchSemanticsNode().boundsInRoot
            val logo = composeRule.onAllNodesWithTag("card-clearlogo", useUnmergedTree = true)
                .fetchSemanticsNodes().map { it.boundsInRoot }
                .single { it.center.x > card.left && it.center.x < card.right }
            assertTrue("$title 字标不占满卡片上沿 card=$card logo=$logo", logo.width < card.width * .5f)
            assertTrue("$title 聚焦放大后字标仍保持紧凑 card=$card logo=$logo", logo.height <= 31f)
            assertTrue("$title 字标四周保留图内留白",
                logo.left > card.left && logo.top > card.top && logo.right < card.right && logo.bottom < card.bottom)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [29, 35], qualifiers = "w960dp-h540dp-land-mdpi")
    fun glowAndOutlineMoveFromCaptionedToImageOnlyCard() {
        composeRule.setContent {
            NovumTheme {
                Row(
                    Modifier.testTag("cards").background(NovumPalette.Ink).padding(28.dp),
                    horizontalArrangement = Arrangement.spacedBy(72.dp),
                ) {
                    NovumCard("图文", width = 160.dp)
                    NovumCard("纯图", width = 160.dp, showText = false)
                }
            }
        }
        for ((title, left) in listOf("图文" to 28, "纯图" to 260)) {
            composeRule.onNodeWithContentDescription(title)
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
            val image = composeRule.onNodeWithTag("cards").captureToImage().asAndroidBitmap()
            // At mdpi, a focused 160dp card expands by 4px per side. Sample beyond
            // the outer stroke too, so a plain outline cannot pass the glow check.
            fun edge(x: Int) = (1..24).map { Color.red(image.getPixel(x - it, 70)) }
            val active = edge(left)
            assertTrue("$title outline $active", active.count { it > 150 } in 1..3)
            assertTrue("$title glow $active", active[10] > active.last() + 2)
            // Keep the 24px idle probe clear of the neighboring card’s outer shadow.
            val idle = edge(if (left == 28) 260 else 28)
            assertTrue("idle card should lose its glow $idle", idle.all { it < 4 })
        }
    }

    @Test
    fun forwardsModifierFocusRequesterToTextCard() {
        lateinit var requester: FocusRequester
        composeRule.setContent {
            NovumTheme {
                requester = remember { FocusRequester() }
                NovumCard(
                    title = "修饰符焦点测试",
                    modifier = Modifier.focusRequester(requester),
                    onClick = {},
                )
                LaunchedEffect(requester) { requester.requestFocus() }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("修饰符焦点测试").assertIsFocused()
    }

    @Test
    fun forwardsModifierFocusRequesterToImageOnlyCard() {
        lateinit var requester: FocusRequester
        composeRule.setContent {
            NovumTheme {
                requester = remember { FocusRequester() }
                NovumCard(
                    title = "纯图焦点测试",
                    showText = false,
                    modifier = Modifier.focusRequester(requester),
                    onClick = {},
                )
                LaunchedEffect(requester) { requester.requestFocus() }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("纯图焦点测试").assertIsFocused()
    }
}
