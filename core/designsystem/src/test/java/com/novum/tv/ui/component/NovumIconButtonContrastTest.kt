package com.novum.tv.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.novum.tv.ui.theme.NovumPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class NovumIconButtonContrastTest {
    @Test
    fun semanticIconsRetainContrastOnTheFocusedWhiteContainer() {
        listOf(NovumPalette.Danger, NovumPalette.Success).forEach { semanticColor ->
            val icon = iconButtonTint(focused = true, enabled = true, tintOverride = semanticColor)
            assertTrue("Focused semantic icons need at least 3:1 contrast", contrast(icon, NovumPalette.Paper) >= 3f)
            assertEquals(semanticColor, iconButtonTint(false, true, semanticColor))
        }
    }

    @Test
    fun disabledSemanticIconsUseTheSameStateColorAsOtherIcons() {
        assertEquals(
            iconButtonTint(false, false, null),
            iconButtonTint(false, false, NovumPalette.Success),
        )
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
