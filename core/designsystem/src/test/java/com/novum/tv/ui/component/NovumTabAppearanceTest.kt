package com.novum.tv.ui.component

import android.view.KeyEvent as NativeKeyEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumTabAppearanceTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun focusChangesSurfaceAndTextTogetherWithoutAFadingTrail() {
        composeRule.setContent {
            NovumTheme {
                Column(Modifier.requiredSize(960.dp, 540.dp).background(NovumPalette.Ink).padding(28.dp)) {
                    NovumTopBar(current = NovumNavTab.Home, onNavigateTab = {})
                    NovumButton(onClick = {}) { Text("内容") }
                }
            }
        }
        focus("内容", content = true)
        composeRule.mainClock.autoAdvance = false
        focus("媒体库")
        composeRule.mainClock.advanceTimeByFrame()
        assertAppearance("媒体库", NovumPalette.Paper, NovumPalette.ControlInk)
        assertAppearance("首页", NovumPalette.RowSelected, NovumPalette.ControlLabel)

        // Reverse while a normal focus animation would still be running.
        composeRule.mainClock.advanceTimeBy(32)
        focus("搜索")
        composeRule.mainClock.advanceTimeByFrame()
        for (delay in listOf(0L, 48L, 160L)) {
            composeRule.mainClock.advanceTimeBy(delay)
            assertAppearance("搜索", NovumPalette.Paper, NovumPalette.ControlInk)
            assertAppearance("媒体库", NovumPalette.Ink, NovumPalette.ControlLabel)
        }
        focus("内容", content = true)
        composeRule.mainClock.advanceTimeByFrame()
        assertAppearance("搜索", NovumPalette.Ink, NovumPalette.ControlLabel)
        assertAppearance("首页", NovumPalette.RowSelected, NovumPalette.ControlLabel)
    }

    @Test
    fun nativeRepeatBeforeRecompositionLeavesOnlyTheFinalFocusedCapsule() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            var selected by remember { mutableStateOf(NovumNavTab.Home) }
            NovumTheme {
                Column(Modifier.requiredSize(960.dp, 540.dp).background(NovumPalette.Ink).padding(28.dp)) {
                    NovumTopBar(
                        current = selected, onNavigateTab = { selected = it },
                        showCalendar = true, showWatchParty = true,
                    )
                }
            }
        }
        focus("首页")
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            repeat(12) { index ->
                view.dispatchKeyEvent(NativeKeyEvent(0L, index * 32L, NativeKeyEvent.ACTION_DOWN,
                    NativeKeyEvent.KEYCODE_DPAD_RIGHT, index))
            }
            view.dispatchKeyEvent(NativeKeyEvent(0L, 400L, NativeKeyEvent.ACTION_UP,
                NativeKeyEvent.KEYCODE_DPAD_RIGHT, 0))
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithContentDescription("设置").assertIsFocused()
        assertAppearance("设置", NovumPalette.Paper, NovumPalette.ControlInk)
        listOf("首页", "媒体库", "搜索", "收藏", "日历", "同播").forEach { label ->
            assertAppearance(label, NovumPalette.Ink, NovumPalette.ControlLabel)
        }
    }

    private fun focus(label: String, content: Boolean = false) {
        val node = if (content) composeRule.onNodeWithText(label)
            else composeRule.onNodeWithContentDescription(label)
        node.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
    }

    private fun assertAppearance(label: String, background: Color, foreground: Color) {
        val image = composeRule.onNodeWithContentDescription(label).captureToImage().asAndroidBitmap()
        // Sample the top centre of the actual capsule, clear of its glyphs and rounded corners.
        assertEquals("$label surface", background.toArgb(), image.getPixel(image.width / 2, 4))
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("$label text", foreground, layouts.single().layoutInput.style.color)
    }
}
