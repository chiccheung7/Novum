package com.novum.tv.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaSoapCodecTest {
    @Test
    fun parsesQuotedSoapActionAndNamespacedArguments() {
        assertEquals("SetAVTransportURI", DlnaSoapCodec.action("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\""))
        assertEquals("Play", DlnaSoapCodec.action("urn:schemas-upnp-org:service:AVTransport:1#Play"))
        assertNull(DlnaSoapCodec.action("not an action"))

        val body = "<s:Envelope><s:Body><u:SetAVTransportURI><CurrentURI>http://192.168.1.12/movie.mp4?x=1&amp;y=2</CurrentURI></u:SetAVTransportURI></s:Body></s:Envelope>"
        assertEquals("SetAVTransportURI", DlnaSoapCodec.bodyAction(body))
        assertEquals("video/mp4", DlnaSoapCodec.resourceType("""<res protocolInfo="http-get:*:video/mp4:*">http://example.org/movie</res>"""))
        assertEquals("http://192.168.1.12/movie.mp4?x=1&y=2", DlnaSoapCodec.tag(body, "CurrentURI"))
    }

    @Test
    fun acceptsLanUrlsAndRejectsCredentialsOrLocalOnlyHosts() {
        assertEquals("http://192.168.1.24:8096/media/movie.mp4?token=a%2Fb", DlnaSoapCodec.mediaUrl("http://192.168.1.24:8096/media/movie.mp4?token=a%2Fb"))
        assertEquals("https://media.example/movie.mp4", DlnaSoapCodec.mediaUrl("https://media.example/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("http://user:secret@192.168.1.24/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("http://localhost/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("http://127.0.0.1/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("http://2130706433/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("http://239.1.2.3/movie.mp4"))
        assertNull(DlnaSoapCodec.mediaUrl("file:///sdcard/movie.mp4"))
    }

    @Test
    fun parsesAndFormatsRelativeSeekTimes() {
        assertEquals(3_661_500L, DlnaSoapCodec.seekMillis("01:01:01.5"))
        assertEquals(50L, DlnaSoapCodec.seekMillis("00:00:00.05"))
        assertEquals(1_234L, DlnaSoapCodec.seekMillis("00:00:01,234"))
        assertNull(DlnaSoapCodec.seekMillis("00:61:00"))
        assertNull(DlnaSoapCodec.seekMillis("999999999999999999999:00:00"))
        assertEquals("01:01:01", DlnaSoapCodec.formatTime(3_661_999L))
        assertEquals("00:00:00", DlnaSoapCodec.formatTime(-10L))
        assertTrue(DlnaSoapCodec.formatTime(100L).matches(Regex("\\d{2}:\\d{2}:\\d{2}")))
    }
}
