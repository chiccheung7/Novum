package com.novum.tv.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import android.graphics.Color
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/** Idle controls have a continuous silver fill, with no bright rim outside the rounded shape. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumPillOutlineTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun idleIconAndDrawerTabMatchTheHeroCtaCurve() = assertSharedCurve(density = 1f)

    @Test
    fun idleCurvesRemainConsistentAtFractionalDensity() = assertSharedCurve(density = 1.5f)

    private fun assertSharedCurve(density: Float) {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                NovumTheme {
                    Row(
                        modifier = Modifier.requiredSize(600.dp, 120.dp)
                            .background(NovumPalette.Ink).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        NovumIconButton(
                            icon = NovumIcons.Play, contentDescription = "icon", onClick = {},
                            modifier = Modifier.size(64.dp).testTag("icon"),
                        )
                        NovumChip(
                            label = "tab", selected = false, onClick = {},
                            modifier = Modifier.size(128.dp, 64.dp).testTag("tab"),
                        )
                        NovumButton(
                            onClick = {}, centerContent = true,
                            modifier = Modifier.size(128.dp, 64.dp).testTag("hero"),
                        ) { Text("Hero") }
                    }
                }
            }
        }
        listOf("icon", "tab", "hero").forEach {
            composeRule.onNodeWithTag(it).assertIsNotFocused()
        }
        val reference = bounds("hero")
        val controls = listOf("icon", "tab").associateWith(::bounds)
        composeRule.runOnIdle {
            val view = composeRule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val fill = Color.red(NovumPalette.Glass.compositeOver(NovumPalette.Ink).toArgb())
                val cornerSize = (32f * density).roundToInt()
                val innerRadius = 28f * density
                (controls + ("hero" to reference)).forEach { (name, bounds) ->
                    var checked = 0
                    for (y in 0 until cornerSize) {
                        for (x in 0 until cornerSize) {
                            val dx = cornerSize - x - 0.5f
                            val dy = cornerSize - y - 0.5f
                            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                            if (distance < innerRadius) continue
                            val pixel = bitmap.getPixel(bounds.left.roundToInt() + x, bounds.top.roundToInt() + y)
                            val red = Color.red(pixel)
                            assertTrue("$name has an idle outline at $x,$y", red <= fill + 1)
                            if (distance > cornerSize + 2f * density) {
                                assertTrue("$name must not paint outside its rounded corner", red < 10)
                            } else if (distance < cornerSize - 1f * density) {
                                assertTrue("$name must retain its silver fill at $x,$y (red=$red)", red >= fill - 1)
                                checked++
                            }
                        }
                    }
                    assertTrue("$name must retain its idle curve at density $density", checked > cornerSize)
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun bounds(tag: String): Rect =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
}
