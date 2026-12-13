package com.novum.tv.ui.screen.player

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import java.util.Locale

/** Read the system's current mode for diagnostics without requesting a mode. */
internal fun currentDisplayModeText(activity: Activity): String? {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.display
    } else {
        activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    }
    val mode = display?.mode ?: return null
    return String.format(Locale.ROOT, "%d×%d @ %.2f Hz", mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
}
