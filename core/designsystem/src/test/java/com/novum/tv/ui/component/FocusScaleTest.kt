package com.novum.tv.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumDimens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class FocusScaleTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun focusHandoffsDoNotRecomposeOrRemeasureTheModifierCaller() {
        val counts = List(3) { WorkCounts() }
        composeRule.setContent {
            Row(Modifier.padding(30.dp)) {
                repeat(3) { index -> CountedCard(index, counts[index]) }
            }
        }
        focus(0)
        val before = counts.map { it.compositions to it.measures }

        listOf(1, 2, 0, 2, 1, 0).forEach(::focus)

        assertEquals("Focus feedback should remain inside the modifier",
            before, counts.map { it.compositions to it.measures })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun descendantFocusScalesTheWholeContainerAndDrawsAboveItsLaterSibling() {
        composeRule.setContent {
            Row(Modifier.testTag("row").size(360.dp, 140.dp).background(Color.Black).padding(20.dp)) {
                repeat(3) { index ->
                    Box(Modifier.size(100.dp, 80.dp).tvFocusScale(1.2f).background(colors[index])) {
                        Box(Modifier.size(100.dp, 80.dp).testTag("card-$index").focusable())
                    }
                }
            }
        }
        focus(0)
        val bounds = composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot
        assertEquals(120f, bounds.width, .1f)
        assertEquals(96f, bounds.height, .1f)
        val bitmap = composeRule.onNodeWithTag("row").captureToImage().asAndroidBitmap()
        assertEquals("The first card grows outside its original left edge",
            android.graphics.Color.RED, bitmap.getPixel(12, 60))
        assertEquals("The focused first card covers its later sibling",
            android.graphics.Color.RED, bitmap.getPixel(125, 60))

        focus(1)
        assertEquals(100f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        val moved = composeRule.onNodeWithTag("row").captureToImage().asAndroidBitmap()
        assertEquals(android.graphics.Color.GREEN, moved.getPixel(115, 60))
    }

    @Test
    fun anInterruptedAnimationReturnsToTheLatestTargetWithoutChangingLayoutSize() {
        val counts = List(2) { WorkCounts() }
        composeRule.setContent {
            Row(Modifier.padding(30.dp)) {
                repeat(2) { index -> CountedCard(index, counts[index], scale = 1.2f) }
            }
        }
        focus(1)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("card-0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.mainClock.advanceTimeBy(NovumDimens.FocusAnimationMs / 2L)
        composeRule.waitForIdle()
        val during = composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Focus scaling should animate, width=$during", during > 100f && during < 120f)
        composeRule.onNodeWithTag("card-1")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        assertEquals("Reversing retains the current scale", during,
            composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val reversed = composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width
        assertTrue("The old animation must stop writing after reversal, width=$reversed",
            reversed > 100f && reversed <= during + .1f)
        composeRule.mainClock.advanceTimeBy(NovumDimens.FocusAnimationMs + 64L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("card-1").assertIsFocused()
        assertEquals(100f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        assertEquals(120f, composeRule.onNodeWithTag("card-1").fetchSemanticsNode().boundsInRoot.width, .1f)
    }

    @Test
    fun changingTheScaleParameterWhileFocusedUpdatesTheExistingTarget() {
        val scale = mutableFloatStateOf(1.2f)
        composeRule.setContent {
            Row(Modifier.padding(30.dp)) {
                Box(Modifier.size(100.dp, 80.dp).tvFocusScale(scale.floatValue)) {
                    Box(Modifier.size(100.dp, 80.dp).testTag("card-0").focusable())
                }
                CountedCard(1, WorkCounts())
            }
        }
        focus(0)
        composeRule.runOnIdle { scale.floatValue = 1.1f }
        composeRule.waitForIdle()
        assertEquals(110f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { scale.floatValue = 1.4f }
        // Apply the parameter change and dispatch the node coroutine before
        // measuring elapsed animation time with the paused test clock.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(NovumDimens.FocusAnimationMs / 2L)
        composeRule.waitForIdle()
        val during = composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Parameter changes should animate, width=$during", during > 110f && during < 140f)
        composeRule.runOnIdle { scale.floatValue = 1.2f }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(NovumDimens.FocusAnimationMs + 64L)
        composeRule.waitForIdle()
        assertEquals(120f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        composeRule.mainClock.autoAdvance = true
        focus(1)
        composeRule.runOnIdle { scale.floatValue = 1.3f }
        composeRule.waitForIdle()
        assertEquals(100f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        focus(0)
        assertEquals(130f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
    }

    @Test
    fun handingFocusBetweenDescendantsKeepsTheContainerScaled() {
        composeRule.setContent {
            Row(Modifier.padding(30.dp).tvFocusScale(1.2f)) {
                repeat(2) { index ->
                    Box(Modifier.size(100.dp, 80.dp).testTag("card-$index").focusable())
                }
            }
        }
        focus(0)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("card-1")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        repeat(5) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertEquals(120f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
            assertEquals(120f, composeRule.onNodeWithTag("card-1").fetchSemanticsNode().boundsInRoot.width, .1f)
        }
    }

    @Test
    fun removingAFocusedContainerDuringAnimationDoesNotLeaveAStaleScale() {
        val shown = mutableStateOf(true)
        composeRule.setContent {
            Row(Modifier.padding(30.dp)) {
                if (shown.value) CountedCard(0, WorkCounts(), scale = 1.2f)
                CountedCard(1, WorkCounts(), scale = 1.2f)
            }
        }
        focus(1)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("card-0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { shown.value = false }
        composeRule.mainClock.advanceTimeBy(NovumDimens.FocusAnimationMs + 64L)
        composeRule.runOnIdle { shown.value = true }
        composeRule.mainClock.autoAdvance = true
        focus(1)
        assertEquals(100f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
    }

    @Test
    fun reusingTheContainerResetsThePreviousItemsFocusAndScale() {
        val item = mutableStateOf("first")
        composeRule.setContent {
            Row(Modifier.padding(30.dp)) {
                ReusableContent(item.value) { CountedCard(0, WorkCounts(), scale = 1.2f) }
                CountedCard(1, WorkCounts(), scale = 1.2f)
            }
        }
        focus(0)
        composeRule.runOnIdle { item.value = "second" }
        composeRule.waitForIdle()
        assertEquals(100f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
        focus(0)
        assertEquals(120f, composeRule.onNodeWithTag("card-0").fetchSemanticsNode().boundsInRoot.width, .1f)
    }

    private fun focus(index: Int) {
        composeRule.onNodeWithTag("card-$index")
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeRule.waitForIdle()
    }

    @Composable
    private fun CountedCard(index: Int, counts: WorkCounts, scale: Float = 1.2f) {
        SideEffect { counts.compositions++ }
        Box(
            Modifier.layout { measurable, constraints ->
                counts.measures++
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }.size(100.dp, 80.dp).tvFocusScale(scale).background(colors[index]),
        ) {
            Box(Modifier.size(100.dp, 80.dp).testTag("card-$index").focusable())
        }
    }

    private class WorkCounts(var compositions: Int = 0, var measures: Int = 0)

    private val colors = listOf(Color.Red, Color.Green, Color.Blue)
}
