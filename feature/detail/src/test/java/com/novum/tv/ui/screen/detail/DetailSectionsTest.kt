package com.novum.tv.ui.screen.detail

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.model.Episode
import com.novum.tv.model.CastMember
import com.novum.tv.model.Season
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import com.novum.tv.ui.component.NovumButton
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
class DetailSectionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun repeatedPeopleWithDifferentCreditsRemainVisibleAndOpenTheSamePerson() {
        val opened = mutableListOf<Pair<String, String>>()
        composeRule.setContent {
            NovumTheme {
                CastRow(
                    cast = listOf(
                        CastMember("同一人物", "演员", null, id = "person-1"),
                        CastMember("同一人物", "导演", null, id = "person-1"),
                        CastMember("同一人物", "导演", null, id = "person-1"),
                    ),
                    onOpenPerson = { id, name -> opened += id to name },
                )
            }
        }

        composeRule.onAllNodesWithText("同一人物").assertCountEquals(3)
        composeRule.onNodeWithText("演员").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("detail-cast:1").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("detail-cast:2").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(List(3) { "person-1" to "同一人物" }, opened)
        }
    }

    @Test
    fun repeatedCreditsWithoutPersonIdsDoNotCrashTheDetailRow() {
        composeRule.setContent {
            NovumTheme {
                CastRow(
                    cast = List(2) { CastMember("未提供人物编号", "群众演员", null) },
                    onOpenPerson = { _, _ -> error("没有人物编号的演职员不能打开人物页") },
                )
            }
        }

        composeRule.onAllNodesWithText("未提供人物编号").assertCountEquals(2)
        composeRule.onAllNodesWithText("群众演员").assertCountEquals(2)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactCastCardsKeepPortraitsAndBothCreditsAligned() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(960.dp, 540.dp).background(NovumPalette.Ink)) {
                        CastRow(
                            cast = listOf(
                                CastMember("张三", "主角", null, "person-1"),
                                CastMember("李四", "导演", null, "person-2"),
                                CastMember("王五", "配角", null, "person-3"),
                            ),
                            onOpenPerson = { _, _ -> },
                        )
                    }
                }
            }
        }
        // The 120dp list slot includes 16dp after the compact 104dp card.
        val card = composeRule.onNodeWithTag("detail-cast:0")
            .assertWidthIsEqualTo(104.dp).assertHeightIsEqualTo(187.2.dp)
        card.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        val image = composeRule.onNodeWithTag("detail-cast-image:person-1", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val name = composeRule.onNodeWithText("张三", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val role = composeRule.onNodeWithText("主角", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("Portrait artwork fills the card width", 104f, (image.right - image.left).value, 1f)
        assertEquals("The image retains 72.5% of the card height", 187.2f * .725f,
            (image.bottom - image.top).value, 1f)
        assertEquals("Name and role share the 10dp text inset", image.left.value + 10f, name.left.value, 1f)
        assertEquals(name.left.value, role.left.value, 1f)
        assertTrue("Name and role remain below the portrait", name.top > image.bottom && role.top >= name.bottom)
        val nextImage = composeRule.onNodeWithTag("detail-cast-image:person-2", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertTrue("Cards keep a 16dp layout gap with the focused card's scale bleed",
            (nextImage.left - image.right).value in 16f..20f)
        mapOf("张三" to NovumType.Caption, "主角" to NovumType.Label).forEach { (label, style) ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("Compact credits use the shared text scale", style.fontSize, layouts.single().layoutInput.style.fontSize)
            assertFalse("Both credit lines remain complete", layouts.single().hasVisualOverflow)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextCastFitsTheShortViewportWithoutClippingItsCredit() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(600.dp, 337.dp).testTag("cast-short-host")) {
                        CastRow(
                            cast = listOf(CastMember("张三", "主角", null, "person-1")),
                            onOpenPerson = { _, _ -> },
                            availableHeight = 337.dp,
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("detail-cast:0")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused().assertIsDisplayed()
        val host = composeRule.onNodeWithTag("cast-short-host").getUnclippedBoundsInRoot()
        listOf("张三", "主角").forEach { label ->
            val layouts = mutableListOf<TextLayoutResult>()
            val text = composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse("Large credit text $label must have its full line height: size=${layout.size}, " +
                "lineHeight=${layout.layoutInput.style.lineHeight}, bottom=${layout.getLineBottom(0)}, " +
                "widthOverflow=${layout.didOverflowWidth}, heightOverflow=${layout.didOverflowHeight}", layout.hasVisualOverflow)
            assertTrue("The full credit stays inside the content viewport", text.getUnclippedBoundsInRoot().bottom <= host.bottom)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextKeepsTheEpisodeHeadingAndLongSeasonSelectorReadable() {
        var opened = false
        val labels = listOf("选集", "第 2147483647 季", "2147483647 集未看")
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                NovumTheme {
                    Box(Modifier.width(640.dp).testTag("episode-header-host")) {
                        EpisodeStrip(
                            episodes = emptyList(), episodesEmpty = false, episodesFailed = false,
                            firstUnplayedId = null, anchorEpisodeId = null, selectedEpisodeId = null,
                            selectedSeason = Season("season", "长季号", Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE),
                            onOpenSeasonMenu = { opened = true }, logoUrl = null,
                            episodeFocus = remember { FocusRequester() }, contextFocus = remember { FocusRequester() },
                            onCardClick = {}, onRetry = {},
                        )
                    }
                }
            }
        }
        val host = composeRule.onNodeWithTag("episode-header-host").fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            val layouts = mutableListOf<TextLayoutResult>()
            val node = composeRule.onNodeWithText(label, useUnmergedTree = true)
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val bounds = node.fetchSemanticsNode().boundsInRoot
            node.assertIsDisplayed()
            assertTrue("$label 必须留在可用宽度内", bounds.left >= host.left && bounds.right <= host.right)
            assertTrue(layouts.isNotEmpty())
            assertFalse("$label 不能被前面的季名挤掉或截断", layouts.any { it.hasVisualOverflow })
        }
        composeRule.onNode(hasText(labels[1]) and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertTrue("换行后的选季入口仍可操作", opened) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowLargeTextEpisodeErrorKeepsTheRetryLabelComplete() {
        var retries = 0
        val retrying = mutableStateOf(false)
        val recovered = mutableStateOf(false)
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                NovumTheme {
                    Box(Modifier.width(400.dp)) {
                        EpisodeStrip(
                            episodes = if (recovered.value) listOf(Episode("e1", "第一集", 1, 1, false, 0L, 45, null, overview = null)) else emptyList(),
                            episodesEmpty = false, episodesFailed = !retrying.value && !recovered.value,
                            episodesLoading = retrying.value, requestContextFocus = retrying.value || recovered.value,
                            firstUnplayedId = null, anchorEpisodeId = null, selectedEpisodeId = if (recovered.value) "e1" else null,
                            logoUrl = null, episodeFocus = remember { FocusRequester() },
                            contextFocus = remember { FocusRequester() }, onCardClick = {},
                            onRetry = {
                                retries++
                                retrying.value = true
                            },
                        )
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("重试", useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty())
        assertFalse("错误提示不能把重试按钮文字挤到零宽度", layouts.any { it.hasVisualOverflow })
        composeRule.onNode(hasText("重试") and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("重试").assertIsDisplayed().assertIsNotEnabled().assertIsFocused()
        composeRule.onNodeWithText("正在加载分集…").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, retries)
            retrying.value = false
            recovered.value = true
        }
        composeRule.onNodeWithContentDescription("S01E01 · 第一集").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun seasonSwitchScrollsAndFocusesAnUnplayedEpisodeOutsideTheInitialViewport() {
        var handled = false
        composeRule.setContent {
            NovumTheme {
                EpisodeStrip(
                    episodes = (1..30).map { index ->
                        Episode("ep-$index", "测试分集$index", 2, index, index < 25, 0L, 45, null, overview = null)
                    },
                    episodesEmpty = false,
                    episodesFailed = false,
                    firstUnplayedId = "ep-25",
                    anchorEpisodeId = null,
                    selectedEpisodeId = null,
                    logoUrl = null,
                    episodeFocus = remember { FocusRequester() },
                    contextFocus = remember { FocusRequester() },
                    requestFirstUnplayedFocus = true,
                    onFirstUnplayedFocused = { handled = true },
                    onCardClick = {},
                    onRetry = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("S02E25 · 测试分集25").assertIsDisplayed().assertIsFocused()
        composeRule.runOnIdle { assertTrue("焦点挂载成功后才能消费切季请求", handled) }
    }

    @Test
    fun loadingEpisodesDoesNotShowTheEmptySeasonMessage() {
        val loading = mutableStateOf(true)
        composeRule.setContent {
            NovumTheme {
                EpisodeStrip(
                    episodes = emptyList(),
                    episodesEmpty = true,
                    episodesFailed = false,
                    episodesLoading = loading.value,
                    firstUnplayedId = null,
                    anchorEpisodeId = null,
                    selectedEpisodeId = null,
                    logoUrl = null,
                    episodeFocus = remember { FocusRequester() },
                    contextFocus = remember { FocusRequester() },
                    onCardClick = {},
                    onRetry = {},
                )
            }
        }

        composeRule.onNodeWithText("暂无分集").assertDoesNotExist()
        composeRule.onNodeWithText("加载失败", substring = true).assertDoesNotExist()
        composeRule.runOnIdle { loading.value = false }
        composeRule.onNodeWithText("暂无分集").assertIsDisplayed()
        composeRule.onNodeWithText("重试").assertDoesNotExist()
    }

    @Test
    fun refreshingEpisodeProgressDoesNotScrollBackToTheEntryAnchor() {
        val episodes = mutableStateOf(
            (1..12).map { index ->
                Episode("ep-$index", "测试分集$index", 1, index, false, 0L, 45, null, overview = null)
            },
        )
        composeRule.setContent {
            NovumTheme {
                EpisodeStrip(
                    episodes = episodes.value,
                    episodesEmpty = false,
                    episodesFailed = false,
                    firstUnplayedId = "ep-1",
                    anchorEpisodeId = "ep-1",
                    selectedEpisodeId = "ep-10",
                    logoUrl = null,
                    episodeFocus = remember { FocusRequester() },
                    contextFocus = remember { FocusRequester() },
                    onCardClick = {},
                    onRetry = {},
                )
            }
        }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        composeRule.onNodeWithContentDescription("S01E10 · 测试分集10")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            episodes.value = episodes.value.map { it.copy(progressMs = if (it.id == "ep-10") 90_000L else 0L) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("S01E10 · 测试分集10").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun horizontalEpisodeFocusMovesDoNotRepeatTheWholeSectionVisibilityRequest() {
        val requests = mutableListOf<Rect>()
        showEpisodeVisibilityFixture(requests)
        composeRule.onNodeWithContentDescription("S01E01 · 测试分集1")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.waitForIdle()
        val initialRequests = wholeEpisodeSectionRequests(requests)
        assertEquals("Entering the cards reveals the complete section once", 1, initialRequests)

        (2..4).forEach { index ->
            composeRule.onNodeWithContentDescription("S01E0${index - 1} · 测试分集${index - 1}")
                .performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
            composeRule.onNodeWithContentDescription("S01E0$index · 测试分集$index")
                .assertIsFocused().assertIsDisplayed()
            assertEpisodeSectionInsideHost()
            assertEquals("Horizontal focus keeps the same section geometry", initialRequests,
                wholeEpisodeSectionRequests(requests))
        }

        composeRule.onNodeWithTag("detail-season-selector")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        assertEquals(initialRequests + 1, wholeEpisodeSectionRequests(requests))
        composeRule.onNodeWithTag("detail-season-selector")
            .performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
        composeRule.onNodeWithContentDescription("S01E04 · 测试分集4").assertIsFocused().assertIsDisplayed()
        assertEpisodeSectionInsideHost()
        assertEquals("The selector-to-card handoff still reveals the card section", initialRequests + 2,
            wholeEpisodeSectionRequests(requests))

        composeRule.onNodeWithText("区外操作")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.onNodeWithContentDescription("S01E04 · 测试分集4")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        assertEquals("Re-entering the section must still reveal it", initialRequests + 3,
            wholeEpisodeSectionRequests(requests))
    }

    @Test
    fun focusedEpisodeSectionIsRevealedAgainWhenItsCardGeometryChanges() {
        val requests = mutableListOf<Rect>()
        val availableHeight = mutableStateOf(360.dp)
        showEpisodeVisibilityFixture(requests, availableHeight = { availableHeight.value })
        composeRule.onNodeWithContentDescription("S01E01 · 测试分集1")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.waitForIdle()
        val originalHeight = composeRule.onNodeWithTag("episode-strip").fetchSemanticsNode().boundsInRoot.height
        requests.clear()
        composeRule.runOnIdle { availableHeight.value = 220.dp }
        composeRule.waitForIdle()
        val updatedHeight = composeRule.onNodeWithTag("episode-strip").fetchSemanticsNode().boundsInRoot.height
        assertTrue("The changed preview budget must resize the episode cards", updatedHeight < originalHeight)
        composeRule.onNodeWithContentDescription("S01E01 · 测试分集1").assertIsFocused().assertIsDisplayed()
        assertEpisodeSectionInsideHost()
        assertEquals("Changed card geometry requests the complete section once", 1,
            wholeEpisodeSectionRequests(requests))
    }

    @Suppress("DEPRECATION")
    @OptIn(ExperimentalFoundationApi::class)
    private fun showEpisodeVisibilityFixture(
        requests: MutableList<Rect>,
        availableHeight: () -> Dp = { 300.dp },
    ) {
        val responder = object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect) = localRect
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {
                localRect()?.let(requests::add)
            }
        }
        composeRule.setContent {
            NovumTheme {
                val selected = remember { mutableStateOf("ep-1") }
                Column(Modifier.requiredSize(960.dp, 540.dp).testTag("episode-visibility-host")
                    .bringIntoViewResponder(responder)) {
                    NovumButton(onClick = {}) { androidx.tv.material3.Text("区外操作") }
                    EpisodeStrip(
                        episodes = (1..8).map { index ->
                            Episode("ep-$index", "测试分集$index", 1, index, false, 0L, 45, null, overview = null)
                        },
                        episodesEmpty = false, episodesFailed = false,
                        firstUnplayedId = "ep-1", anchorEpisodeId = null, selectedEpisodeId = selected.value,
                        selectedSeason = Season("season-1", "第一季", 1, 8, 8),
                        seasonFocus = remember { FocusRequester() }, logoUrl = null,
                        episodeFocus = remember { FocusRequester() }, contextFocus = remember { FocusRequester() },
                        onCardClick = {}, onFocusSelect = { selected.value = it }, onRetry = {},
                        availableHeight = availableHeight(),
                    )
                }
            }
        }
    }

    private fun wholeEpisodeSectionRequests(requests: List<Rect>): Int {
        composeRule.waitForIdle()
        val height = composeRule.onNodeWithTag("episode-strip").fetchSemanticsNode().boundsInRoot.height
        // Native card focus requests its image bounds. The explicit requester asks
        // for the complete section, including its heading and two title lines.
        return requests.count { kotlin.math.abs(it.height - height) < 1f }
    }

    private fun assertEpisodeSectionInsideHost() {
        val host = composeRule.onNodeWithTag("episode-visibility-host").getUnclippedBoundsInRoot()
        val strip = composeRule.onNodeWithTag("episode-strip").getUnclippedBoundsInRoot()
        assertTrue("The heading remains visible", strip.top >= host.top)
        assertTrue("The complete focused card remains visible", strip.bottom <= host.bottom)
    }

    @Test
    fun episodeCardsPreserveNumbersAbove99() {
        composeRule.setContent {
            NovumTheme {
                EpisodeStrip(
                    episodes = listOf(
                        Episode(
                            id = "ep-101",
                            title = "测试分集",
                            seasonIndex = 1,
                            index = 101,
                            played = false,
                            progressMs = 0L,
                            runtimeMinutes = 45,
                            imageUrl = null,
                            overview = null,
                        ),
                    ),
                    episodesEmpty = false,
                    episodesFailed = false,
                    firstUnplayedId = "ep-101",
                    anchorEpisodeId = null,
                    selectedEpisodeId = null,
                    logoUrl = null,
                    episodeFocus = remember { FocusRequester() },
                    contextFocus = remember { FocusRequester() },
                    onCardClick = {},
                    onRetry = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("S01E101 · 测试分集").assertIsDisplayed()
    }

    @Test
    fun episodeStripOmitsTheCardOverviewAndKeepsTheSeasonSelectorBesideTheHeading() {
        var seasonMenuOpened = false
        composeRule.setContent {
            NovumTheme {
                EpisodeStrip(
                    episodes = listOf(
                        Episode(
                            id = "ep-1",
                            title = "分集标题",
                            seasonIndex = 1,
                            index = 1,
                            played = false,
                            progressMs = 90_000L,
                            runtimeMinutes = 45,
                            imageUrl = null,
                            overview = "这是完整的分集简介，不应受卡片两行省略限制。",
                        ),
                    ),
                    episodesEmpty = false,
                    episodesFailed = false,
                    firstUnplayedId = "ep-1",
                    anchorEpisodeId = null,
                    selectedEpisodeId = "ep-1",
                    selectedSeason = Season("season-1", "第一季", 1, 10, 3),
                    onOpenSeasonMenu = { seasonMenuOpened = true },
                    logoUrl = null,
                    episodeFocus = remember { FocusRequester() },
                    contextFocus = remember { FocusRequester() },
                    onCardClick = {},
                    onRetry = {},
                )
            }
        }

        composeRule.onAllNodesWithText("这是完整的分集简介，不应受卡片两行省略限制。")
            .assertCountEquals(0)
        composeRule.onNodeWithText("当前集").assertDoesNotExist()
        composeRule.onNodeWithText("3%", substring = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("未看", useUnmergedTree = true).assertExists()
        // TV 按钮由遥控器语义动作触发，不走触摸注入。
        composeRule.onNode(hasText("第 1 季") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assert(seasonMenuOpened) }
    }
}
