package com.novum.tv.ui.screen.login

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.VectorDrawable
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.R
import com.novum.tv.testing.RepoPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Rasterize the production vectors at TV control and high-density display sizes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServiceLogoRenderingTest {
    @Test
    fun serviceMarksKeepSmoothEdgesAndRecognizableShapesAcrossDisplayDensities() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = mapOf(
            "emby" to R.drawable.emby_service_logo,
            "jellyfin" to R.drawable.jellyfin_service_logo,
            "uhdnow" to R.drawable.uhdnow_service_logo,
        )
        resources.forEach { (name, resource) ->
            for (size in listOf(32, 64, 128)) {
                val drawable = requireNotNull(context.getDrawable(resource))
                assertTrue("$name must render from vector geometry", drawable is VectorDrawable)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(Canvas(bitmap))
                var antialiasedEdges = 0
                for (y in 0 until size) for (x in 0 until size) {
                    if (Color.alpha(bitmap.getPixel(x, y)) in 1..254) antialiasedEdges++
                }
                assertTrue("$name at $size px must retain antialiased contours", antialiasedEdges > 8)
                assertEquals("$name corners remain transparent", 0, Color.alpha(bitmap.getPixel(0, 0)))
                when (name) {
                    "emby" -> {
                        val play = bitmap.getPixel(size / 2, size / 2)
                        assertTrue("The play triangle remains white", Color.red(play) > 245 && Color.green(play) > 245 && Color.blue(play) > 245)
                        val field = bitmap.getPixel(size / 4, size / 2)
                        assertTrue("The Emby field remains green", Color.green(field) > Color.red(field) + 60)
                    }
                    "jellyfin" -> {
                        assertEquals("The outer mark keeps its open center", 0, Color.alpha(bitmap.getPixel(size / 2, size / 3)))
                        val inner = bitmap.getPixel(size / 2, size * 3 / 5)
                        assertTrue("The inner mark retains its blue-purple gradient", Color.blue(inner) > Color.red(inner) && Color.alpha(inner) == 255)
                    }
                    "uhdnow" -> {
                        val letter = bitmap.getPixel(size / 2, size * 11 / 16)
                        assertTrue("The U remains distinct from its dark tile", Color.red(letter) > 220 && Color.green(letter) > 220 && Color.blue(letter) > 220)
                        val play = bitmap.getPixel(size * 19 / 32, size * 11 / 32)
                        assertTrue("The play mark retains its cyan-blue color", Color.blue(play) > Color.red(play) + 40)
                    }
                }
                val output = RepoPaths.root.resolve("app/build/reports/ui-preview/service-logo-$name-$size.png")
                output.parentFile!!.mkdirs()
                output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
