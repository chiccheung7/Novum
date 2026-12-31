package com.novum.tv.ui.screen.home

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 首页 Compose UI 测试（Robolectric，无需真机/模拟器）。
 *
 * 直接渲染 [HomeContent]，覆盖顶部导航、推荐操作、继续观看和分库内容行。
 * 共享导航宿主的滚动行为另见 HomeHostedNavigationTest。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1920dp-h1080dp-xhdpi")
class HomeScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** 任意区块为空的首页数据。 */
    private val emptyFeed = HomeFeed(
        hero = emptyList(),
        resume = null,
        nextUp = null,
        latest = emptyList(),
    )

    @Test
    fun repeatedKeysResetRotationWithoutRecomposingTheHomeRoot() {
        var compositions = 0
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed = emptyFeed.copy(
                        hero = listOf(
                            HomeEntry(id = "m1", title = "作品一", type = "Movie"),
                            HomeEntry(id = "m2", title = "作品二", type = "Movie"),
                        ),
                    ),
                    heroRotateIdleMs = 60_000L,
                    onOpenDetail = {},
                    onPlay = {},
                    onOpenLibrary = { _, _ -> },
                    onHeroAvailabilityChanged = { compositions++ },
                )
            }
        }
        composeRule.waitForIdle()
        var before = 0
        composeRule.runOnIdle { before = compositions }

        repeat(5) { count ->
            composeRule.onNodeWithText("立即播放").performKeyPress(
                ComposeKeyEvent(
                    NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_VOLUME_UP, count),
                ),
            )
            composeRule.waitForIdle()
        }

        composeRule.runOnIdle { assertEquals("无导航副作用的按键 repeat 不应使整页重组", before, compositions) }
    }

    /** 实际顶栏宿主与独立首页内容。 */
    private fun mountWithNavigation(
        feed: HomeFeed,
        onNavigateTab: (NovumNavTab) -> Unit = {},
        nativeFeatures: Boolean = false,
    ) {
        composeRule.setContent {
            NovumTheme {
                HomeNavigationFixture(
                    initialTabFocus = feed.hero.isEmpty(),
                    nativeFeatures = nativeFeatures,
                    onNavigate = onNavigateTab,
                ) {
                    HomeContent(
                        feed = feed,
                        onOpenDetail = {},
                        onPlay = {},
                        onOpenLibrary = { _, _ -> },
                    )
                }
            }
        }
    }

    /** 只挂内容的测试挂载（Hero 用例聚焦沉浸列语义，不掺顶栏文案）。 */
    private fun mountContent(
        feed: HomeFeed,
        onOpenDetail: (String) -> Unit = {},
        onPlay: (String) -> Unit = {},
        onOpenLibrary: (String, String) -> Unit = { _, _ -> },
        heroRotateIdleMs: Long = 6_000L,
        withContentFocusTarget: Boolean = false,
    ) {
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed = if (withContentFocusTarget) feed.withContentFocusTarget() else feed,
                    onOpenDetail = onOpenDetail,
                    onPlay = { onPlay(it.id) },
                    onOpenLibrary = onOpenLibrary,
                    heroRotateIdleMs = heroRotateIdleMs,
                )
            }
        }
    }

    @Test
    fun headerShowsRootDestinations() {
        mountWithNavigation(emptyFeed)

        composeRule.onNodeWithText("Novum").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("首页").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("收藏").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("搜索").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("设置").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("同播").assertDoesNotExist()
    }

    @Test
    fun nativeHomeOffersWatchPartyNavigation() {
        val received = mutableListOf<NovumNavTab>()
        mountWithNavigation(emptyFeed, onNavigateTab = received::add, nativeFeatures = true)
        composeRule.runOnIdle { received.clear() }
        composeRule.onNodeWithContentDescription("同播").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.runOnIdle { assertEquals(listOf(NovumNavTab.WatchParty), received) }
    }

    @Test
    fun heroDisplaysEnrichedSeriesSynopsis() {
        mountContent(emptyFeed.copy(hero = listOf(HomeEntry(
            id = "series", title = "剧集", type = "Series", overview = "整部剧集的故事简介",
        ))))
        composeRule.onNodeWithText("整部剧集的故事简介").assertIsDisplayed()
    }

    @Test
    fun focusedTabsSelectTheirOwnPages() {
        val received = mutableListOf<NovumNavTab>()
        mountWithNavigation(emptyFeed, onNavigateTab = received::add)
        composeRule.runOnIdle { received.clear() }
        composeRule.onNodeWithContentDescription("搜索")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.onNodeWithContentDescription("收藏")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.runOnIdle { assertEquals(listOf(NovumNavTab.Search, NovumNavTab.Favorites), received) }
    }

    @Test
    fun downFromHomeTabEntersPlayback() {
        mountWithNavigation(emptyFeed.copy(hero = listOf(HomeEntry("m1", "顺流逆流", type = "Movie"))))
        composeRule.onNodeWithText("立即播放").assertIsFocused().performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP, 0)),
        )
        composeRule.onNodeWithContentDescription("首页").assertIsFocused().performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0)),
        )
        composeRule.onNodeWithText("立即播放").assertIsFocused()
    }

    @Test
    fun heroZoneRendersInfoBlockAndCards() {
        mountContent(
            emptyFeed.copy(
                hero = listOf(HomeEntry(id = "h1", title = "顺流逆流", type = "Movie", backdropUrl = null)),
            ),
        )

        // 信息块：无 ClearLogo 时回退文本标题；双 CTA 同时在场
        // 页面不显示额外眉题。
        composeRule.onNodeWithText("立即播放").assertIsDisplayed()
        composeRule.onNodeWithText("详情").assertIsDisplayed()
        val playBounds = composeRule.onNodeWithText("立即播放").fetchSemanticsNode().boundsInRoot
        val detailBounds = composeRule.onNodeWithText("详情").fetchSemanticsNode().boundsInRoot
        val playText = composeRule.onNodeWithText("立即播放", useUnmergedTree = true)
        val playTextBounds = playText.fetchSemanticsNode().boundsInRoot
        val layouts = mutableListOf<TextLayoutResult>()
        playText.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("应能获取播放文案的实际布局", layouts.isNotEmpty())
        val density = layouts.first().layoutInput.density.density
        assertEquals("播放按钮随文字及图标、间距、内边距取宽", playTextBounds.width + 62f * density, playBounds.width, 1f)
        assertFalse("播放按钮文案不能截断", layouts.any { it.hasVisualOverflow })
        assertEquals("Hero 按钮保持相同高度", detailBounds.height, playBounds.height, 1f)
        assertTrue("播放按钮应保留 40dp 的最小高度", playBounds.height >= 40f * density)
        assertTrue("两个 Hero 操作应保留间距", playBounds.right < detailBounds.left)
        // 片名只在信息块中显示一次。
        // （原 logo 位由放大标题补上）
        composeRule.onAllNodesWithText("顺流逆流").assertCountEquals(1)
    }

    @Test
    fun heroPlayCtaStartsPlayerForMovie() {
        var playedId: String? = null
        mountContent(
            emptyFeed.copy(
                hero = listOf(HomeEntry(id = "m1", title = "顺流逆流", type = "Movie")),
            ),
            onPlay = { playedId = it },
        )

        // Filled 播放 CTA：电影直接起播（无进度 → 从头播）
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("电影 Hero 的播放 CTA 应直接起播", "m1", playedId)
    }

    @Test
    fun heroPlayCtaRequestsPlaybackForSeriesWithoutOpeningDetail() {
        var detailId: String? = null
        var playedId: String? = null
        mountContent(
            emptyFeed.copy(
                hero = listOf(
                    HomeEntry(id = "series-1", title = "庆余年", type = "Series"),
                ),
            ),
            onOpenDetail = { detailId = it },
            onPlay = { playedId = it },
        )

        // 由页面 ViewModel 解析默认分集，不能把播放 CTA 转成详情导航。
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("剧集 Hero 的播放 CTA 应请求解析播放目标", "series-1", playedId)
        assertEquals("播放 CTA 不能触发详情回调", null, detailId)
    }

    @Test
    fun heroEpisodePlayUsesEpisodeIdWhileDetailUsesSeriesId() {
        var playedId: String? = null
        var detailId: String? = null
        mountContent(
            emptyFeed.copy(
                hero = listOf(HomeEntry(id = "ep-9", title = "庆余年", type = "Episode", seriesId = "series-1")),
            ),
            onPlay = { playedId = it },
            onOpenDetail = { detailId = it },
        )

        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("ep-9", playedId)
            assertEquals(null, detailId)
        }
        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("series-1", detailId) }
    }

    @Test
    fun heroDetailCtaOpensDetail() {
        var detailId: String? = null
        mountContent(
            emptyFeed.copy(
                hero = listOf(HomeEntry(id = "m1", title = "顺流逆流", type = "Movie")),
            ),
            onOpenDetail = { detailId = it },
        )

        composeRule.onNodeWithText("详情").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("Hero 详情 CTA 应进详情页", "m1", detailId)
    }

    @Test
    fun heroAutoplayRunsAfterIdleWhenFocusIsOutsideCtas() {
        composeRule.mainClock.autoAdvance = false
        mountContent(
            emptyFeed.copy(
                hero = listOf(
                    HomeEntry(id = "h1", title = "海报一", type = "Movie"),
                    HomeEntry(id = "h2", title = "海报二", type = "Movie"),
                ),
            ),
            heroRotateIdleMs = 1_000L,
            withContentFocusTarget = true,
        )
        // 用真实内容卡移出 CTA。
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET).assertIsFocused()
        composeRule.onNodeWithText("立即播放").assertIsNotFocused()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报一").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报二").assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("海报一").assertIsDisplayed()
    }

    @Test
    fun heroAutoplayRestartsIdleCountdownAfterRemoteInput() {
        composeRule.mainClock.autoAdvance = false
        mountContent(
            emptyFeed.copy(
                hero = listOf(
                    HomeEntry(id = "h1", title = "海报一", type = "Movie"),
                    HomeEntry(id = "h2", title = "海报二", type = "Movie"),
                ),
            ),
            heroRotateIdleMs = 1_000L,
            withContentFocusTarget = true,
        )
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET).performKeyPress(
            ComposeKeyEvent(
                NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT, 0),
            ),
        )
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        // 首次计时已满一秒，但按键之后尚未满一秒，不能提前换图。
        composeRule.onNodeWithText("海报一").assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报二").assertIsDisplayed()
    }

    @Test
    fun heroAutoplayPausesOffPageAndRestartsCountdownOnReturn() {
        composeRule.mainClock.autoAdvance = false
        val pageVisible = mutableStateOf(true)
        val feed = emptyFeed.copy(
            hero = listOf(
                HomeEntry(id = "h1", title = "海报一", type = "Movie"),
                HomeEntry(id = "h2", title = "海报二", type = "Movie"),
            ),
        )
        composeRule.setContent {
            NovumTheme {
                HomeContent(
                    feed = feed.withContentFocusTarget(),
                    onOpenDetail = {},
                    onPlay = {},
                    onOpenLibrary = { _, _ -> },
                    heroRotateIdleMs = 1_000L,
                    isPageVisible = pageVisible.value,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { pageVisible.value = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(3_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报一").assertIsDisplayed()

        composeRule.runOnIdle { pageVisible.value = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报一").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报二").assertIsDisplayed()
    }

    @Test
    fun focusedActionsExtendTheIntervalButStillRotateAndLeavingRestoresTheNormalInterval() {
        composeRule.mainClock.autoAdvance = false
        var playedId: String? = null
        mountContent(
            emptyFeed.copy(hero = listOf(
                HomeEntry(id = "h1", title = "海报一", type = "Movie"),
                HomeEntry(id = "h2", title = "海报二", type = "Movie"),
            )),
            heroRotateIdleMs = 1_000L,
            onPlay = { playedId = it },
            withContentFocusTarget = true,
        )
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.onNodeWithText("海报一").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("h1", playedId) }
        composeRule.mainClock.advanceTimeBy(2_600L)
        composeRule.onNodeWithText("海报二").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
        composeRule.onNodeWithContentDescription(HOME_CONTENT_FOCUS_TARGET)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.onNodeWithText("海报二").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(2_600L)
        composeRule.onNodeWithText("海报一").assertIsDisplayed()
    }

    @Test
    fun anyKeyWhileAnActionIsFocusedRestartsTheExtendedCountdown() {
        composeRule.mainClock.autoAdvance = false
        mountContent(
            emptyFeed.copy(hero = listOf(
                HomeEntry(id = "h1", title = "海报一", type = "Movie"),
                HomeEntry(id = "h2", title = "海报二", type = "Movie"),
            )),
            heroRotateIdleMs = 1_000L,
        )
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.onNodeWithText("立即播放").assertIsFocused().performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)),
        )
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_200L)
        composeRule.onNodeWithText("海报一").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(1_800L)
        // The new title and selected dot are committed together on the next lazy-layout frame.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("海报二").assertIsDisplayed()
        composeRule.onNodeWithText("立即播放").assertIsFocused()
    }

    @Test
    fun rendersResumeAndLatestRows() {
        mountContent(
            emptyFeed.copy(
                resume = HomeRow(HOME_ROW_RESUME, listOf(HomeEntry(id = "r1", title = "顺流逆流"))),
                latest = listOf(
                    HomeLatestRow(
                        libraryId = "lib-1",
                        libraryName = "华语电影",
                        items = listOf(HomeEntry(id = "l1", title = "爱情来了")),
                    ),
                ),
            ),
        )

        composeRule.onNodeWithText("继续观看").assertIsDisplayed()
        composeRule.onNodeWithText("顺流逆流").assertIsDisplayed()
        composeRule.onNodeWithText("华语电影").assertIsDisplayed()
        composeRule.onAllNodesWithText("爱情来了").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("查看全部").assertIsDisplayed()
    }

    @Test
    fun marksNextUpItemsInTheCombinedResumeRow() {
        mountContent(
            emptyFeed.copy(
                resume = HomeRow(
                    HOME_ROW_RESUME,
                    listOf(HomeEntry(id = "next-1", title = "庆余年", isNextUp = true)),
                ),
            ),
        )

        composeRule.onNodeWithText("下一集").assertIsDisplayed()
    }

    @Test
    fun opensDetailForResumeEntryWhenClicked() {
        var detailId: String? = null
        mountContent(
            emptyFeed.copy(
                resume = HomeRow(
                    HOME_ROW_RESUME,
                    listOf(HomeEntry(id = "ep-1", title = "红高粱", seriesId = "series-1")),
                ),
            ),
            onOpenDetail = { detailId = it },
        )

        // 官方标准卡：点击语义锚在图区 Card 节点（contentDescription = 片名）
        composeRule.onNodeWithContentDescription("红高粱").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("继续观看的分集应跳所属剧集详情", "series-1", detailId)
    }

    @Test
    fun opensDetailForLatestEntryWhenClicked() {
        var detailId: String? = null
        mountContent(
            emptyFeed.copy(
                latest = listOf(
                    HomeLatestRow(
                        libraryId = "lib-1",
                        libraryName = "华语电影",
                        items = listOf(HomeEntry(id = "l1", title = "爱情来了")),
                    ),
                ),
            ),
            onOpenDetail = { detailId = it },
        )

        // 官方标准卡：点击语义锚在图区 Card 节点（contentDescription = 片名）
        composeRule.onNodeWithContentDescription("爱情来了")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("分类库行应打开详情页", "l1", detailId)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun emptyRowsYieldToRetryThenTheFirstPopulatedLibrary() {
        val emptyLibrary = HomeLatestRow("empty", "空库", emptyList())
        val feed = mutableStateOf(emptyFeed.copy(
            resume = HomeRow(HOME_ROW_RESUME, emptyList()), latest = listOf(emptyLibrary),
        ))
        composeRule.setContent {
            NovumTheme {
                HomeContent(feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                    onRetry = {
                        feed.value = feed.value.copy(latest = listOf(emptyLibrary,
                            HomeLatestRow("movies", "电影", listOf(HomeEntry("movie", "作品")))))
                    })
            }
        }
        composeRule.onNodeWithText("重试").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("作品").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithText("空库").assertDoesNotExist()
        composeRule.onNodeWithText("继续观看").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun returningToARefreshedLibraryFollowsTheCardIdThenTheViewAllAction() {
        val home = mutableStateOf(true)
        val cards = List(14) { HomeEntry("item-$it", "电影 $it") }
        val feed = mutableStateOf(emptyFeed.copy(latest = listOf(HomeLatestRow("movies", "电影", cards))))
        composeRule.setContent {
            val saved = rememberSaveableStateHolder()
            NovumTheme {
                if (home.value) saved.SaveableStateProvider("home") {
                    HomeContent(feed.value, onOpenDetail = { home.value = false }, onPlay = {},
                        onOpenLibrary = { _, _ -> home.value = false })
                }
            }
        }
        val card = composeRule.onNodeWithContentDescription("电影 2")
        card.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        card.assertDoesNotExist()
        composeRule.runOnIdle {
            feed.value = feed.value.copy(latest = listOf(HomeLatestRow("movies", "电影", cards.reversed())))
            home.value = true
        }
        // Restoration can retry after the offscreen card is laid out. A restored
        // page no longer has a 500 ms entrance animation advancing the test clock.
        composeRule.waitUntil(3_000) {
            card.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true
        }
        card.assertIsDisplayed().assertIsFocused()
        val action = composeRule.onNodeWithText("查看全部")
        action.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        action.assertDoesNotExist()
        composeRule.runOnIdle { home.value = true }
        action.assertIsDisplayed().assertIsFocused()
        // The originating library may have been removed while its grid was open.
        action.performSemanticsAction(SemanticsActions.OnClick)
        action.assertDoesNotExist()
        composeRule.runOnIdle {
            feed.value = emptyFeed.copy(hero = listOf(HomeEntry("hero", "新推荐")))
            home.value = true
        }
        composeRule.onNodeWithText("立即播放").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun latestViewAllOpensItsLibraryAndDpadLinksActionWithFirstCard() {
        val opened = mutableListOf<Pair<String, String>>()
        mountContent(
            emptyFeed.copy(
                latest = listOf(
                    HomeLatestRow(
                        libraryId = "lib-1",
                        libraryName = "华语电影",
                        items = listOf(HomeEntry(id = "l1", title = "爱情来了")),
                    ),
                ),
            ),
            onOpenLibrary = { id, name -> opened += id to name },
        )

        val viewAll = composeRule.onNodeWithText("查看全部")
        viewAll.assertIsDisplayed()
        viewAll.performSemanticsAction(SemanticsActions.RequestFocus)
        viewAll.assertIsFocused()
        viewAll.performKeyPress(
            ComposeKeyEvent(
                NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN, 0),
            ),
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("爱情来了").assertIsFocused()
        composeRule.onNodeWithContentDescription("爱情来了").performKeyPress(
            ComposeKeyEvent(
                NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP, 0),
            ),
        )
        composeRule.waitForIdle()
        viewAll.assertIsFocused()

        viewAll.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf("lib-1" to "华语电影"), opened)
    }
}
