package com.novum.tv.ui.component

import android.view.KeyEvent as NativeKeyEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.activity.ComponentActivity
import com.novum.tv.model.MediaItem
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class PosterGridRepeatNavigationTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun headerControlsKeepTheirOwnRepeatsAndCanBeReachedWithRepeatedUp() {
        composeRule.setContent {
            NovumTheme {
                PosterGrid(
                    items = mediaItems(60),
                    onOpenDetail = {},
                    onLoadMore = {},
                    header = {
                        androidx.compose.foundation.layout.Row {
                            listOf("片名", "年份", "评分").forEach { label ->
                                NovumChip(label, selected = false, onClick = {})
                            }
                        }
                    },
                )
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.onNodeWithText("年份").performSemanticsAction(SemanticsActions.RequestFocus)
        press(NativeKeyEvent.KEYCODE_DPAD_RIGHT, repeatCount = 1)
        composeRule.onNodeWithText("评分").assertIsFocused()
        composeRule.onNodeWithContentDescription("条目 0").performSemanticsAction(SemanticsActions.RequestFocus)
        press(NativeKeyEvent.KEYCODE_DPAD_UP, repeatCount = 1)
        composeRule.onNode(isFocused() and (hasText("片名") or hasText("年份") or hasText("评分")))
            .assertIsFocused()
    }

    @Test
    fun horizontalRepeatDoesNotScrollAnAlreadyVisibleRow() {
        composeRule.setContent {
            NovumTheme {
                PosterGrid(
                    items = mediaItems(60),
                    onOpenDetail = {},
                    onLoadMore = {},
                    header = { androidx.tv.material3.Text("网格标题") },
                )
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        val headerTop = composeRule.onNodeWithText("网格标题").fetchSemanticsNode().boundsInRoot.top
        press(NativeKeyEvent.KEYCODE_DPAD_RIGHT, repeatCount = 1)
        composeRule.onNodeWithContentDescription("条目 1").assertIsFocused().assertIsDisplayed()
        assertEquals(
            headerTop,
            composeRule.onNodeWithText("网格标题").fetchSemanticsNode().boundsInRoot.top,
            0.5f,
        )
    }

    @Test
    fun repeatsReceivedBeforeTheNextFrameAdvanceEveryLogicalStep() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(items = mediaItems(60), onOpenDetail = {}, onLoadMore = {})
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnUiThread {
            repeat(3) { repeat ->
                view.dispatchKeyEvent(NativeKeyEvent(0L, 100L + repeat, NativeKeyEvent.ACTION_DOWN,
                    NativeKeyEvent.KEYCODE_DPAD_DOWN, repeat + 1))
            }
            view.dispatchKeyEvent(NativeKeyEvent(0L, 104L, NativeKeyEvent.ACTION_UP,
                NativeKeyEvent.KEYCODE_DPAD_DOWN, 0))
        }
        composeRule.onNodeWithContentDescription("条目 18").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun releasingAndTappingTheOppositeDirectionBeforeLayoutKeepsTheQueuedSteps() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            NovumTheme { PosterGrid(items = mediaItems(90), onOpenDetail = {}, onLoadMore = {}) }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnUiThread {
            dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_DOWN, 5)
            view.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_UP))
            view.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_DPAD_UP))
        }
        composeRule.onNodeWithContentDescription("条目 24").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun aBurstCanReachTheRetryButtonAndReturnToTheLastRow() {
        lateinit var view: View
        var retries = 0
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(items = mediaItems(60), onOpenDetail = {}, onLoadMore = {}, onRetryLoadMore = { retries++ })
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnUiThread { dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_DOWN, 10) }
        composeRule.onNodeWithText("下一页加载失败，按确定重试").assertIsFocused().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("条目 54").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun reversingBeforeTheRetryButtonIsMountedReturnsToTheEdgeCard() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(items = mediaItems(60), onOpenDetail = {}, onLoadMore = {},
                    onRetryLoadMore = { error("移焦不能自动重试") })
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnUiThread {
            dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_DOWN, 12)
            dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_UP, 1)
        }
        composeRule.onNodeWithContentDescription("条目 54").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun aBurstCanReachTheHeaderFromSeveralRowsAway() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(items = mediaItems(60), onOpenDetail = {}, onLoadMore = {},
                    header = { NovumChip("年份", selected = false, onClick = {}) })
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnUiThread { dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_DOWN, 5) }
        composeRule.onNodeWithContentDescription("条目 30").assertIsFocused()
        composeRule.runOnUiThread { dispatchBurst(view, NativeKeyEvent.KEYCODE_DPAD_UP, 6) }
        composeRule.onNodeWithText("年份").assertIsFocused().assertIsDisplayed()
    }

    private fun dispatchBurst(view: View, key: Int, count: Int) {
        repeat(count) { index ->
            view.dispatchKeyEvent(NativeKeyEvent(0L, 100L + index, NativeKeyEvent.ACTION_DOWN, key, index + 1))
        }
        view.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, key))
    }

    @Test
    fun reversingBeforeTheNextFrameDoesNotScrollThroughIntermediateRows() {
        lateinit var view: View
        val targets = mutableListOf<Int>()
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(items = mediaItems(90), onOpenDetail = {}, onLoadMore = {},
                    onCardTargeted = { targets += it }, header = { androidx.tv.material3.Text("网格标题") })
            }
        }
        val first = composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        val top = first.fetchSemanticsNode().boundsInRoot.top
        composeRule.runOnUiThread {
            targets.clear()
            repeat(10) { index ->
                val key = if (index < 5) NativeKeyEvent.KEYCODE_DPAD_DOWN else NativeKeyEvent.KEYCODE_DPAD_UP
                view.dispatchKeyEvent(NativeKeyEvent(0L, 100L + index, NativeKeyEvent.ACTION_DOWN, key, index + 1))
            }
            view.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_DPAD_UP))
        }
        first.assertIsFocused().assertIsDisplayed()
        assertEquals(top, first.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(listOf(6, 12, 18, 24, 30, 24, 18, 12, 6, 0), targets.take(10))
    }

    @Test
    fun nativeVerticalRepeatsMoveFocusByRowsAndKeepTheTargetVisible() {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.fillMaxSize()) {
                    PosterGrid(
                        items = List(60) { MediaItem("$it", "条目 $it", "Movie", null, null, null, null) },
                        onOpenDetail = {},
                        onLoadMore = {},
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        // 960dp 画布可用宽 844dp，共六列；包含跨越已组合视口的目标行。
        repeat(4) { row ->
            press(NativeKeyEvent.KEYCODE_DPAD_DOWN, repeatCount = row)
            composeRule.onNodeWithContentDescription("条目 ${(row + 1) * 6}")
                .assertIsFocused().assertIsDisplayed()
        }
        repeat(4) { row ->
            press(NativeKeyEvent.KEYCODE_DPAD_UP, repeatCount = row)
            composeRule.onNodeWithContentDescription("条目 ${(3 - row) * 6}")
                .assertIsFocused().assertIsDisplayed()
        }
    }

    @Test
    fun heldDownReachesTheShortFinalRowWithoutWalkingSidewaysAtTheBottom() {
        composeRule.setContent {
            NovumTheme {
                PosterGrid(items = mediaItems(14), onOpenDetail = {}, onLoadMore = {})
            }
        }
        composeRule.onNodeWithContentDescription("条目 5").performSemanticsAction(SemanticsActions.RequestFocus)
        press(NativeKeyEvent.KEYCODE_DPAD_DOWN, repeatCount = 1)
        composeRule.onNodeWithContentDescription("条目 11").assertIsFocused()
        press(NativeKeyEvent.KEYCODE_DPAD_DOWN, repeatCount = 2)
        composeRule.onNodeWithContentDescription("条目 13").assertIsFocused().assertIsDisplayed()
        press(NativeKeyEvent.KEYCODE_DPAD_LEFT, repeatCount = 1)
        press(NativeKeyEvent.KEYCODE_DPAD_DOWN, repeatCount = 1)
        composeRule.onNodeWithContentDescription("条目 12").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun continuousRepeatsKeepFocusWhenMoreResultsAreAppended() {
        lateinit var view: View
        var items by mutableStateOf(mediaItems(36))
        var loadedPages = 1
        composeRule.setContent {
            view = LocalView.current
            NovumTheme {
                PosterGrid(
                    items = items,
                    onOpenDetail = {},
                    onLoadMore = {
                        if (items.size < 144) {
                            loadedPages++
                            items = mediaItems(items.size + 36)
                        }
                    },
                )
            }
        }
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        hold(view, NativeKeyEvent.KEYCODE_DPAD_DOWN, 70)
        composeRule.onNodeWithContentDescription("条目 138").assertIsFocused().assertIsDisplayed()
        hold(view, NativeKeyEvent.KEYCODE_DPAD_UP, 70)
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertTrue("Must cross a server pagination boundary", loadedPages > 1) }
    }

    @Test
    fun firstBackReturnsToTopAndRestoresFocusThenSecondBackExits() {
        var exited = false
        composeRule.setContent {
            NovumTheme {
                PosterGrid(
                    items = mediaItems(120),
                    onOpenDetail = {},
                    onLoadMore = {},
                    onBack = { exited = true },
                    header = { androidx.tv.material3.Text("网格标题") },
                )
            }
        }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(36)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("条目 0").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithText("网格标题").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(false, exited) }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(true, exited) }
    }

    @Test
    fun secondBackExitsAfterFirstCardFocusRevealsOnlyPartOfTheHeader() {
        var exited = false
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.requiredSize(800.dp, 450.dp)) {
                    PosterGrid(
                        items = mediaItems(120),
                        onOpenDetail = {},
                        onLoadMore = {},
                        onBack = { exited = true },
                        header = {
                            Box(Modifier.requiredSize(664.dp, 180.dp)) {
                                androidx.tv.material3.Text("网格标题")
                            }
                        },
                    )
                }
            }
        }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(36)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("条目 0").assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(true, exited) }
    }

    private fun mediaItems(count: Int) =
        List(count) { MediaItem("$it", "条目 $it", "Movie", null, null, null, null) }

    private fun hold(view: View, keyCode: Int, count: Int) {
        composeRule.mainClock.autoAdvance = false
        repeat(count) { repeat ->
            composeRule.runOnUiThread {
                view.dispatchKeyEvent(NativeKeyEvent(0L, repeat * 32L, NativeKeyEvent.ACTION_DOWN, keyCode, repeat))
            }
            composeRule.mainClock.advanceTimeBy(32)
            composeRule.waitForIdle()
            composeRule.onNode(isFocused()).assertIsDisplayed()
        }
        composeRule.runOnUiThread {
            view.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, keyCode))
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    private fun press(keyCode: Int, repeatCount: Int) {
        composeRule.onNode(isFocused()).performKeyPress(
            ComposeKeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, keyCode, repeatCount)),
        )
        composeRule.waitForIdle()
    }
}
