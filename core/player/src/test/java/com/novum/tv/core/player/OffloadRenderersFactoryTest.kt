package com.novum.tv.core.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OffloadRenderersFactoryTest {
    @Test
    fun disablingPassthroughRejectsCompressedBypassEvenWhenTheDeviceSupportsIt() {
        val sink = PcmOnlyAudioSink(deviceSink())
        for (mime in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_AAC)) {
            val format = Format.Builder().setSampleMimeType(mime).build()
            assertFalse(sink.supportsFormat(format))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format))
            assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
        }
    }

    @Test
    fun decodedPcmRetainsThePlatformsSupportAndLifecycle() {
        var releases = 0
        val sink = PcmOnlyAudioSink(deviceSink { releases++ })
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(6).setSampleRate(48_000).build()
        assertTrue(sink.supportsFormat(format))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(format))
        assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
        sink.release()
        assertEquals(1, releases)
    }

    @Test
    fun factoryAppliesPcmGateWhenPassthroughIsOffEvenOnAnOffloadCapableDevice() {
        val context = RuntimeEnvironment.getApplication()
        val method = OffloadRenderersFactory::class.java.getDeclaredMethod(
            "buildAudioSink", Context::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        for (passthrough in listOf(false, true)) {
            val factory = OffloadRenderersFactory(context, offloadCapable = true, passthrough = passthrough)
            val sink = method.invoke(factory, context, false, false) as AudioSink
            try {
                assertEquals(!passthrough, sink is PcmOnlyAudioSink)
                if (!passthrough) {
                    val compressed = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
                    assertFalse(sink.supportsFormat(compressed))
                    assertFalse(sink.getFormatOffloadSupport(compressed).isFormatSupported)
                }
            } finally {
                sink.release()
            }
        }
    }

    private fun deviceSink(onRelease: () -> Unit = {}): AudioSink = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "supportsFormat" -> true
            "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
            "getFormatOffloadSupport" -> AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
            "release" -> { onRelease(); null }
            else -> error("Unexpected AudioSink call: ${method.name}")
        }
    } as AudioSink
}
