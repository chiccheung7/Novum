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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/** 白描边的圆弧应与 Hero CTA 一致，不能再被外层圆角裁剪削掉抗锯齿像素。 */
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
                // Compare the outer arc only; the inner quarter can contain text/icons.
                // All three pills have a 32dp radius and the same 1dp outline.
                val cornerSize = (32f * density).roundToInt()
                val innerRadius = 28f * density
                controls.forEach { (name, bounds) ->
                    for (y in 0 until cornerSize) {
                        for (x in 0 until cornerSize) {
                            val dx = cornerSize - x - 0.5f
                            val dy = cornerSize - y - 0.5f
                            if (dx * dx + dy * dy < innerRadius * innerRadius) continue
                            assertEquals(
                                "$name corner ($x, $y) at density $density must match Hero CTA",
                                bitmap.getPixel(reference.left.roundToInt() + x, reference.top.roundToInt() + y),
                                bitmap.getPixel(bounds.left.roundToInt() + x, bounds.top.roundToInt() + y),
                            )
                        }
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun bounds(tag: String): Rect =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
}
