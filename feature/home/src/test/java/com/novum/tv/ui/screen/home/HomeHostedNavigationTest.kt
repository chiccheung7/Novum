package com.novum.tv.ui.screen.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.component.novumTabScrollOffset
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real home scroller and the same shared navigation overlay used by the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHostedNavigationTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun initialHeroFocusKeepsTabsVisibleThenBrowsingDownScrollsThemAway() = verifyHomeNavigation("首页推荐作品")

    @Test
    fun aTwoLineHeroTitleDoesNotScrollTheTabsAwayBeforeBrowsing() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称")

    @Test
    fun aTwoLineTitleAtLargerInterfaceSizeKeepsTheHeaderVisible() =
        verifyHomeNavigation("一部具有很长标题的推荐作品与一段足够换行的电影名称", uiScale = 1.2f)

    @Test
    fun theMaximumAllowedInterfaceSizeDoesNotHideTheTabsOnEntry() =
        verifyHomeNavigation(
            "一部具有很长标题的推荐作品与一段足够换行的电影名称",
            uiScale = 1.6f,
            initialTabFocus = true,
        )

    private fun verifyHomeNavigation(title: String, uiScale: Float = 1f, initialTabFocus: Boolean = false) {
        val listState = LazyListState()
        composeRule.setContent {
            val navigation = remember {
                NovumTabNavigationState().apply {
                    active = true
                    retainHeaderFocus = initialTabFocus
                }
            }
            // Match the app host's JetStream entry hand-off. At maximum UI size,
            // the complete Hero is taller than the viewport; its action should
            // only scroll into view after the user enters the page with Down.
            LaunchedEffect(Unit) {
                if (initialTabFocus) {
                    withFrameNanos { }
                    navigation.selectedTabFocus.requestFocus()
                }
            }
            val density = LocalDensity.current
            NovumTheme {
                CompositionLocalProvider(
                    LocalNovumTabNavigation provides navigation,
                    LocalDensity provides Density(density.density * uiScale, density.fontScale),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        HomeContent(
                            feed = fixture(title),
                            onOpenDetail = {},
                            onPlay = {},
                            onOpenLibrary = { _, _ -> },
                            listState = listState,
                            isPageVisible = false,
                        )
                        Box(
                            Modifier.fillMaxWidth().height(novumTabContentInset())
                                .novumTabScrollOffset().testTag("shared-tabs"),
                        ) {
                            NovumTopBar(
                                current = NovumNavTab.Home,
                                onNavigateTab = {},
                                selectedTabFocus = navigation.selectedTabFocus,
                                modifier = Modifier.padding(
                                    horizontal = NovumDimens.SafeHorizontal,
                                    vertical = NovumDimens.SafeVertical,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (title.length > 20) {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(title, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("The regression fixture must exercise a two-line heading", 2, layouts.single().lineCount)
        }
        if (initialTabFocus) {
            composeRule.onNodeWithContentDescription("首页").assertIsFocused()
        } else {
            composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("首页").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("Initial hero focus must not scroll the home page", 0, listState.firstVisibleItemIndex)
            assertEquals("Initial hero focus must not hide the shared tabs", 0, listState.firstVisibleItemScrollOffset)
        }
        assertEquals(0.dp, composeRule.onNodeWithTag("shared-tabs").getUnclippedBoundsInRoot().top)

        if (initialTabFocus) {
            composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
            composeRule.runOnIdle {
                assertTrue(
                    "The enlarged Hero must scroll only after the user enters its action area",
                    listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
                )
            }
            assertTrue(
                "At maximum UI size the tabs can leave with content after the user's Down action",
                composeRule.onNodeWithTag("shared-tabs").getUnclippedBoundsInRoot().top < 0.dp,
            )
        }
        composeRule.onNodeWithText("立即播放").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue(
                "Browsing down to a content row should scroll the page",
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
            )
        }
        assertTrue(
            "The shared tabs should move up with the scrolled content",
            composeRule.onNodeWithTag("shared-tabs").getUnclippedBoundsInRoot().top < 0.dp,
        )

        // Returning focus to the persistent tabs restores both the page and the header.
        composeRule.onNodeWithContentDescription("首页")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }
        assertEquals(0.dp, composeRule.onNodeWithTag("shared-tabs").getUnclippedBoundsInRoot().top)

        composeRule.onNodeWithContentDescription("首页").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("立即播放").assertIsFocused().assertIsDisplayed()
        if (!initialTabFocus) {
            composeRule.runOnIdle {
                assertEquals("Entering the hero from its tab must keep the page at the top", 0, listState.firstVisibleItemIndex)
                assertEquals("Entering the hero from its tab must keep the shared tabs visible", 0, listState.firstVisibleItemScrollOffset)
            }
            assertEquals(0.dp, composeRule.onNodeWithTag("shared-tabs").getUnclippedBoundsInRoot().top)
        }
    }

    private fun fixture(title: String) = HomeFeed(
        hero = listOf(
            HomeEntry(
                id = "hero", title = title, type = "Movie", year = 2026,
                genres = listOf("剧情", "科幻"), runtimeMinutes = 125,
                overview = "完整的作品简介，包含两行内容并保留播放与详情操作的位置。".repeat(6),
            ),
        ),
        resume = HomeRow(
            id = HOME_ROW_RESUME,
            items = listOf(HomeEntry("resume", "继续观看作品", type = "Movie", subtitle = "2026")),
        ),
        nextUp = null,
        latest = listOf(
            HomeLatestRow("library", "电影", listOf(HomeEntry("movie", "媒体库作品", type = "Movie"))),
        ),
    )
}
