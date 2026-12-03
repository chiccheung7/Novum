package com.novum.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeMediaProxyTest {
    @Test fun rangeParserRejectsMultipartSuffixOverflowAndReverseRanges() {
        assertEquals(10L to 20L, parseNativeByteRange("bytes=10-20"))
        assertEquals(9L to null, parseNativeByteRange("bytes=9-"))
        for (bad in listOf("bytes=-10", "bytes=10-3", "bytes=0-1,5-7", "bytes=9223372036854775808-", "garbage")) {
            assertNull(bad, parseNativeByteRange(bad))
        }
    }

    @Test fun hlsRewritesRenditionsKeysMapsAndSegmentsThroughTheSameTransport() {
        val inputs = mutableListOf<String>()
        val source = """#EXTM3U
            |#EXT-X-KEY:METHOD=AES-128,URI="keys/key.bin"
            |#EXT-X-MAP:URI="/media/init.mp4"
            |#EXT-X-MEDIA:TYPE=SUBTITLES,URI="subs/index.m3u8",GROUP-ID="subs"
            |#EXTINF:6,
            |seg.ts?api_key=secret
        """.trimMargin()
        val output = rewriteNativeHls(source, "https://emby.invalid/live/master.m3u8") {
            inputs += it; "http://127.0.0.1:1/${inputs.size}"
        }
        assertEquals(listOf("https://emby.invalid/live/keys/key.bin", "https://emby.invalid/media/init.mp4",
            "https://emby.invalid/live/subs/index.m3u8", "https://emby.invalid/live/seg.ts?api_key=secret"), inputs)
        assertFalse(output.contains("api_key"))
        assertTrue(output.contains("URI=\"http://127.0.0.1:1/1\""))
        assertTrue(output.contains("http://127.0.0.1:1/4"))
        assertThrows(java.io.IOException::class.java) { rewriteNativeHls("file:///sdcard/token", "https://emby.invalid/a") { it } }
    }

    @Test fun nativeHttpRangeReturnsOriginalBytesAndNeverExposesUpstreamCredentials() {
        val requests = CopyOnWriteArrayList<DataSpec>()
        val bytes = "0123456789".toByteArray()
        val failures = CopyOnWriteArrayList<Exception>()
        NativeMediaProxy({ MemorySource(bytes, requests) }, failures::add).use { proxy ->
            val local = proxy.route(Uri.parse("https://emby.invalid/video.mkv?api_key=secret")).toString()
            assertFalse(local.contains("secret"))
            val connection = URL(local).openConnection() as HttpURLConnection
            connection.setRequestProperty("Range", "bytes=3-6")
            try {
                assertEquals(206, connection.responseCode)
                assertEquals("bytes 3-6/10", connection.getHeaderField("Content-Range"))
                assertEquals("3456", connection.inputStream.bufferedReader().readText())
            } finally { connection.disconnect() }
            assertEquals(3, requests.single().position)
            assertEquals(4, requests.single().length)
            assertTrue(failures.isEmpty())
        }
    }

    private class MemorySource(private val bytes: ByteArray, private val requests: MutableList<DataSpec>) : BaseDataSource(false) {
        private var offset = 0
        private var end = 0
        private var uri: Uri? = null
        override fun open(dataSpec: DataSpec): Long {
            requests += dataSpec
            uri = dataSpec.uri
            offset = dataSpec.position.toInt()
            end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size else (offset + dataSpec.length.toInt()).coerceAtMost(bytes.size)
            return (end - offset).toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (this.offset == end) return C.RESULT_END_OF_INPUT
            val count = length.coerceAtMost(end - this.offset)
            bytes.copyInto(buffer, offset, this.offset, this.offset + count)
            this.offset += count
            return count
        }
        override fun getUri() = uri
        override fun getResponseHeaders() = mapOf("Content-Range" to listOf("bytes 3-6/10"), "Content-Type" to listOf("video/mp4"))
        override fun close() = Unit
    }
}
