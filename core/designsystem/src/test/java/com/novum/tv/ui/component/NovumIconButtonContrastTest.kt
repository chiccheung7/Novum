package com.novum.tv.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.novum.tv.ui.theme.NovumPalette
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class NovumIconButtonContrastTest {
    @Test
    fun silverControlsKeepTheirContrastAcrossSelectionAndFocusStates() = with(NovumPalette) {
        for (selected in listOf(false, true)) for (focused in listOf(false, true)) {
            val icon = controlContent(focused, pressed = false, selected = selected)
            val surface = controlBackground(focused, pressed = false, selected = selected)
            for (background in listOf(Ink, Surface, LoginSurface)) {
                assertTrue("focused=$focused selected=$selected", contrast(icon, surface.compositeOver(background)) >= 4.5f)
            }
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
