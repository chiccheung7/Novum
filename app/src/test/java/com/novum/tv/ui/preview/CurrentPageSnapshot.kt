package com.novum.tv.ui.preview

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.ComposeTestRule
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** Capture real application windows together with click bounds from the same semantics tree. */
internal fun ComposeTestRule.saveCurrentPagePreview(
    activity: Activity,
    output: File,
    expectedWidth: Int? = null,
    expectedHeight: Int? = null,
) {
    mainClock.advanceTimeBy(800L)
    waitForIdle()
    shadowOf(Looper.getMainLooper()).idleFor(32L, TimeUnit.MILLISECONDS)
    val nodes = onAllNodes(hasClickAction()).fetchSemanticsNodes()
    assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
    runOnIdle {
        val activityDecor = activity.window.decorView
        expectedWidth?.let { assertEquals("Preview uses the real window width", it, activityDecor.width) }
        expectedHeight?.let { assertEquals("Preview uses the real window height", it, activityDecor.height) }
        val width = activityDecor.width
        val height = activityDecor.height
        val activityLocation = IntArray(2).also(activityDecor::getLocationOnScreen)
        val dialogWindow = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window
        val dialogDecor = dialogWindow?.decorView
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            activityDecor.invalidatePreviewTree()
            activityDecor.draw(canvas)
            if (dialogWindow != null && dialogDecor != null) {
                // View.draw does not include the Android window compositor or a separate Dialog.
                if (dialogWindow.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                    canvas.drawARGB((255 * dialogWindow.attributes.dimAmount).toInt().coerceIn(0, 255), 0, 0, 0)
                }
                val location = IntArray(2).also(dialogDecor::getLocationOnScreen)
                canvas.save()
                canvas.translate((location[0] - activityLocation[0]).toFloat(), (location[1] - activityLocation[1]).toFloat())
                dialogDecor.invalidatePreviewTree()
                dialogDecor.draw(canvas)
                canvas.restore()
            }
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }

        val hotspots = JSONArray()
        nodes.forEach { node ->
            val rootView = (node.root as? ViewRootForTest)?.view ?: return@forEach
            // The modal blocks all activity controls even while their semantics remain registered.
            if (dialogDecor != null && rootView.rootView !== dialogDecor.rootView) return@forEach
            if (node.config.getOrNull(SemanticsProperties.Disabled) != null) return@forEach
            val bounds = node.boundsInRoot
            val location = IntArray(2).also(rootView::getLocationOnScreen)
            val offsetX = location[0] - activityLocation[0]
            val offsetY = location[1] - activityLocation[1]
            val left = (bounds.left + offsetX).coerceIn(0f, width.toFloat())
            val top = (bounds.top + offsetY).coerceIn(0f, height.toFloat())
            val right = (bounds.right + offsetX).coerceIn(0f, width.toFloat())
            val bottom = (bounds.bottom + offsetY).coerceIn(0f, height.toFloat())
            if (right <= left || bottom <= top) return@forEach
            val labels = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val label = labels.filter { it.isNotBlank() }.distinct().joinToString(" · ")
            if (label.isBlank()) return@forEach
            hotspots.put(JSONObject().put("label", label).put("x", left).put("y", top)
                .put("width", right - left).put("height", bottom - top))
        }
        output.resolveSibling("${output.nameWithoutExtension}.hotspots.json").writeText(
            JSONObject().put("width", width).put("height", height).put("hotspots", hotspots).toString(),
        )
    }
    assertTrue("Preview contains image data", output.length() > 0L)
    println("UI_PREVIEW ${output.absolutePath}")
}

private fun View.invalidatePreviewTree() {
    invalidate()
    if (this is ViewRootForTest) invalidateDescendants()
    if (this is ViewGroup) repeat(childCount) { getChildAt(it).invalidatePreviewTree() }
}
