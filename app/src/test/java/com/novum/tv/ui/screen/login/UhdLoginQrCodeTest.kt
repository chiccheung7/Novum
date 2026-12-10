package com.novum.tv.ui.screen.login

import android.app.Application
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UhdLoginQrCodeTest {
    @Test
    fun bitmapDecodesToOnlyTheConfiguredPublicWebUrl() {
        val url = "https://web.example:9443/account/login"
        val bitmap = UhdQrCode.encode(url)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val decoded = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(
            RGBLuminanceSource(bitmap.width, bitmap.height, pixels),
        )))

        assertEquals(url, decoded.text)
        bitmap.recycle()
    }

    @Test
    fun webPageValidationKeepsTheExplicitPathAndRejectsCredentialsOrQueryTokens() {
        assertEquals("https://web.example:9443/account/login", normalizeLoginWebBase(" HTTPS://WEB.EXAMPLE:9443/account/login/ "))
        listOf(
            "http://web.example", "web.example", "https://name:private-password@web.example",
            "https://web.example?token=private-token", "https://web.example#private-token", "https://web.example/a b",
        ).forEach { assertNull(it, normalizeLoginWebBase(it)) }
    }
}
