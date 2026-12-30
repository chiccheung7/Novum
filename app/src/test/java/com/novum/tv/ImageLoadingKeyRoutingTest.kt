package com.novum.tv

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageLoadingKeyRoutingTest {
    @Test
    fun navigationConfirmationAndBackKeyDownsDeferImageWork() {
        listOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        ).forEach { key ->
            assertTrue(shouldDeferImageLoading(KeyEvent.ACTION_DOWN, key))
            assertFalse(shouldDeferImageLoading(KeyEvent.ACTION_UP, key))
            assertFalse(shouldDeferImageLoading(KeyEvent.ACTION_MULTIPLE, key))
        }
    }

    @Test
    fun textVolumeAndMediaKeysKeepTheirExistingDispatchPath() {
        listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE).forEach { key ->
            assertFalse(shouldDeferImageLoading(KeyEvent.ACTION_DOWN, key))
        }
    }
}
