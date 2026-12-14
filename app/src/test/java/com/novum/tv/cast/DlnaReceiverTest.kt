package com.novum.tv.cast

import android.app.Application
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.player.buildMediaItem
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/** Exercise the SOAP handlers and real session controller without opening LAN sockets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DlnaReceiverTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val controller = DlnaCastController(context)
    private val receiver = DlnaReceiver(context, controller)
    private val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    private val transport by lazy { parse(receiver.avTransportScpd()) }
    private val connections by lazy { parse(receiver.connectionManagerScpd()) }

    @After
    fun close() = receiver.close()

    @Test
    fun receivingDefaultsOnAndRemembersExplicitChangesAcrossContexts() {
        assertTrue(context.dlnaReceivingEnabled)
        context.dlnaReceivingEnabled = false
        val recreated = context.createConfigurationContext(context.resources.configuration)
        assertFalse(recreated.dlnaReceivingEnabled)
        recreated.dlnaReceivingEnabled = true
        assertTrue(context.dlnaReceivingEnabled)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun realMediaFactoryUsesThePhonePlaylistTypeOnlyForExtensionlessUrls() {
        val factory = DefaultMediaSourceFactory(context)
        fun sourceFor(url: String, type: String): String {
            val metadata = """<DIDL-Lite><item><res protocolInfo="http-get:*:$type:*"/></item></DIDL-Lite>"""
            call("SetAVTransportURI", "<CurrentURI>${url.escapeXml()}</CurrentURI>" +
                "<CurrentURIMetaData>${metadata.escapeXml()}</CurrentURIMetaData>")
            val session = requireNotNull(controller.session.value)
            val plan = PlaybackPlan(
                url = session.url, method = PlayMethod.DirectPlay, audioTracks = emptyList(),
                subtitleTracks = emptyList(), subtitles = emptyList(), durationMs = null,
                startPositionMs = 0L, sourceMimeType = session.mimeType,
            )
            val item = buildMediaItem(plan, subtitlesEnabled = false)
            assertEquals(url, item.localConfiguration?.uri?.toString())
            return factory.createMediaSource(item).javaClass.simpleName
        }
        assertEquals("HlsMediaSource", sourceFor(MEDIA, "application/vnd.apple.mpegurl"))
        assertEquals("HlsMediaSource", sourceFor(MEDIA, "Application/X-MPEGURL"))
        assertEquals("DashMediaSource", sourceFor(MEDIA, "application/dash+xml"))
        assertEquals("ProgressiveMediaSource", sourceFor(MEDIA, "application/octet-stream"))
        assertEquals("ProgressiveMediaSource", sourceFor("https://media.example/movie.mp4?sig=1", "application/dash+xml"))
        assertEquals("HlsMediaSource", sourceFor("https://media.example/master.m3u8?sig=1", "application/dash+xml"))
        assertEquals("DashMediaSource", sourceFor("https://media.example/index.mpd", "application/vnd.apple.mpegurl"))
    }

    @Test
    fun cdataPreservesSignedUrlsAndNestedMetadataWhileAbsoluteSeekWorksBeforePlay() {
        val metadata = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/"><item>
            <dc:title>第一集 &amp; 第二集 &#x1F3AC;</dc:title><res protocolInfo="http-get:*:video/mp4:*"/>
            </item></DIDL-Lite>"""
        val url = "$MEDIA&amp;literal"
        call("SetAVTransportURI", "<CurrentURI><![CDATA[$url]]></CurrentURI>" +
            "<CurrentURIMetaData><![CDATA[$metadata]]></CurrentURIMetaData>")
        val staged = requireNotNull(controller.session.value)
        assertEquals(url, staged.url)
        assertEquals("第一集 & 第二集 🎬", staged.title)
        assertEquals("video/mp4", staged.mimeType)
        val modes = transport.child("serviceStateTable").elements().single { it.value("name") == "A_ARG_TYPE_SeekMode" }
            .child("allowedValueList").elements().map { it.textContent }.toSet()
        assertEquals(setOf("REL_TIME", "ABS_TIME"), modes)
        call("Seek", "<Unit>ABS_TIME</Unit><Target>00:12:05.200</Target>")
        assertFalse(requireNotNull(controller.session.value).started)
        call("Play", "<Speed>1</Speed>")
        assertEquals(725_200L, controller.session.value?.positionMs)
        assertEquals("00:12:05", call("GetPositionInfo").value("AbsTime"))
    }

    @Test
    fun disabledReceiverCannotRestartOrControlTheReplacementSession() {
        receiver.close()
        call("SetAVTransportURI", "<CurrentURI>${MEDIA.escapeXml()}</CurrentURI><CurrentURIMetaData/>", fault = 701)
        assertNull(controller.session.value)
        controller.setMedia("https://media.example/new.mp4", "New", "video/mp4")
        controller.play()
        val next = requireNotNull(controller.session.value)
        call("Pause", fault = 701)
        call("Play", "<Speed>1</Speed>", fault = 701)
        call("Seek", "<Unit>REL_TIME</Unit><Target>00:00:01</Target>", fault = 701)
        call("Stop", fault = 701)
        assertEquals(next, controller.session.value)
    }

    @Test
    fun pauseIsUnavailableBeforePlayAndFailedPlaybackKeepsItsRetryPosition() {
        call("SetAVTransportURI", "<CurrentURI>${MEDIA.escapeXml()}</CurrentURI><CurrentURIMetaData/>")
        assertEquals("Play,Stop", call("GetCurrentTransportActions").value("Actions"))
        call("Pause", fault = 701)
        call("Play", "<Speed>1</Speed>")
        val source = requireNotNull(controller.session.value)
        controller.updatePlayer(source, 3_000L, 9_000L, true)
        controller.playbackFailed(source.id, 4_000L)
        assertEquals("Play,Stop", call("GetCurrentTransportActions").value("Actions"))
        call("Pause", fault = 701)
        call("Seek", "<Unit>REL_TIME</Unit><Target>00:00:01</Target>", fault = 701)
        call("Play", "<Speed>1</Speed>")
        assertEquals(4_000L, controller.session.value?.positionMs)
    }

    @Test
    fun quotedSoapActionsDrivePlaybackAndExposeActualPositionToTheSender() {
        assertEquals("NO_MEDIA_PRESENT", call("GetTransportInfo").value("CurrentTransportState"))
        val metadata = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/"><item>
            <dc:title>电影 &amp; 音乐</dc:title><res protocolInfo="http-get:*:video/mp4:*"/>
            </item></DIDL-Lite>"""
        call("SetAVTransportURI", "<CurrentURI>${MEDIA.escapeXml()}</CurrentURI>" +
            "<CurrentURIMetaData>${metadata.escapeXml()}</CurrentURIMetaData>")
        val staged = requireNotNull(controller.session.value)
        assertFalse(staged.started)
        assertEquals("电影 & 音乐", staged.title)
        assertEquals("video/mp4", staged.mimeType)
        assertEquals("STOPPED", call("GetTransportInfo").value("CurrentTransportState"))
        call("Play", "<Speed>1</Speed>")
        assertEquals("PLAYING", call("GetTransportInfo").value("CurrentTransportState"))
        val playing = requireNotNull(controller.session.value)
        controller.updatePlayer(playing, 65_999L, 7_205_000L, true)
        val media = call("GetMediaInfo")
        assertEquals(MEDIA, media.value("CurrentURI"))
        assertEquals("02:00:05", media.value("MediaDuration"))
        assertEquals("00:01:05", call("GetPositionInfo").value("RelTime"))
        assertTrue("Seek" in call("GetCurrentTransportActions").value("Actions").split(','))
        call("Pause")
        call("Seek", "<Unit>REL_TIME</Unit><Target>01:02:03.500</Target>")
        controller.updatePlayer(playing, 66_000L, 7_205_000L, true)
        assertEquals(3_723_500L, controller.session.value?.positionMs)
        assertEquals("PAUSED_PLAYBACK", call("GetTransportInfo").value("CurrentTransportState"))
        val position = call("GetPositionInfo")
        assertEquals(MEDIA, position.value("TrackURI"))
        assertEquals("02:00:05", position.value("TrackDuration"))
        assertEquals("01:02:03", position.value("RelTime"))
        assertEquals("01:02:03", position.value("AbsTime"))
        repeat(2) { call("Stop") }
        assertNull(controller.session.value)
        assertEquals("NO_MEDIA_PRESENT", call("GetTransportInfo").value("CurrentTransportState"))
        assertEquals("0", call("GetPositionInfo").value("Track"))
        assertEquals("", call("GetMediaInfo").value("CurrentURI"))
    }

    @Test
    fun invalidRequestsReturnUpnpFaultsWithoutChangingPlaybackAndPlayerErrorsCanBeRetried() {
        call("Play", "<Speed>1</Speed>", fault = 701)
        call("Pause", fault = 701)
        call("Seek", "<Unit>REL_TIME</Unit><Target>00:00:01</Target>", fault = 701)
        call("SetAVTransportURI", "<CurrentURI>${MEDIA.escapeXml()}</CurrentURI><CurrentURIMetaData/>")
        call("Play", "<Speed>1</Speed>")
        val playing = requireNotNull(controller.session.value)
        call("Skip", fault = 401)
        call("Stop", instance = 1, fault = 718)
        call("Play", "<Speed>2</Speed>", fault = 717)
        call("SetAVTransportURI", "<CurrentURI>file:///movie.mp4</CurrentURI><CurrentURIMetaData/>", fault = 402)
        call("Seek", "<Unit>TRACK_NR</Unit><Target>2</Target>", fault = 710)
        call("Seek", "<Unit>REL_TIME</Unit><Target>00:60:00</Target>", fault = 402)
        assertEquals(playing, controller.session.value)
        controller.playbackFailed(playing.id, 13_000L)
        assertEquals("ERROR_OCCURRED", call("GetTransportInfo").value("CurrentTransportStatus"))
        call("Play", "<Speed>1</Speed>")
        assertEquals("OK", call("GetTransportInfo").value("CurrentTransportStatus"))
        assertEquals("00:00:13", call("GetPositionInfo").value("RelTime"))
    }

    @Test
    fun connectionManagerDescribesTheInputAndRejectsUnknownActions() {
        val protocols = call("GetProtocolInfo", service = CM)
        assertEquals("", protocols.value("Source"))
        assertTrue(protocols.value("Sink").contains("http-get:"))
        val id = call("GetCurrentConnectionIDs", service = CM).value("ConnectionIDs")
        assertEquals("0", id)
        val info = call("GetCurrentConnectionInfo", "<ConnectionID>$id</ConnectionID>", service = CM)
        assertEquals("0", info.value("AVTransportID"))
        assertEquals("Input", info.value("Direction"))
        assertEquals("OK", info.value("Status"))
        call("Play", service = CM, fault = 401)
    }

    @Test
    fun everyAdvertisedArgumentRefersToItsDeclaredStateVariable() {
        val expected = mapOf(
            "InstanceID" to "A_ARG_TYPE_InstanceID", "CurrentURI" to "AVTransportURI",
            "CurrentURIMetaData" to "AVTransportURIMetaData", "Speed" to "TransportPlaySpeed",
            "Unit" to "A_ARG_TYPE_SeekMode", "Target" to "A_ARG_TYPE_SeekTarget",
            "CurrentTransportState" to "TransportState", "CurrentTransportStatus" to "TransportStatus",
            "CurrentSpeed" to "TransportPlaySpeed", "Track" to "CurrentTrack",
            "TrackDuration" to "CurrentTrackDuration", "TrackMetaData" to "CurrentTrackMetaData",
            "TrackURI" to "CurrentTrackURI", "RelTime" to "RelativeTimePosition",
            "AbsTime" to "AbsoluteTimePosition", "RelCount" to "RelativeCounterPosition",
            "AbsCount" to "AbsoluteCounterPosition", "NrTracks" to "NumberOfTracks",
            "MediaDuration" to "CurrentMediaDuration", "NextURI" to "NextAVTransportURI",
            "NextURIMetaData" to "NextAVTransportURIMetaData", "PlayMedium" to "PlaybackStorageMedium",
            "RecordMedium" to "RecordStorageMedium", "WriteStatus" to "RecordMediumWriteStatus",
            "Actions" to "CurrentTransportActions", "Source" to "SourceProtocolInfo",
            "Sink" to "SinkProtocolInfo", "ConnectionIDs" to "CurrentConnectionIDs",
            "ConnectionID" to "A_ARG_TYPE_ConnectionID", "RcsID" to "A_ARG_TYPE_RcsID",
            "AVTransportID" to "A_ARG_TYPE_AVTransportID", "ProtocolInfo" to "A_ARG_TYPE_ProtocolInfo",
            "PeerConnectionManager" to "A_ARG_TYPE_ConnectionManager", "PeerConnectionID" to "A_ARG_TYPE_ConnectionID",
            "Direction" to "A_ARG_TYPE_Direction", "Status" to "A_ARG_TYPE_ConnectionStatus",
        )
        val seen = mutableSetOf<String>()
        for (scpd in listOf(transport, connections)) {
            assertEquals("urn:schemas-upnp-org:service-1-0", scpd.namespaceURI)
            val variables = scpd.child("serviceStateTable").elements().associateBy { it.value("name") }
            val events = variables.filterValues { it.getAttribute("sendEvents") == "yes" }.keys
            assertEquals(if (scpd === transport) setOf("LastChange") else
                setOf("SourceProtocolInfo", "SinkProtocolInfo", "CurrentConnectionIDs"), events)
            for (action in scpd.child("actionList").elements()) {
                for (arg in action.child("argumentList").elements()) {
                    val name = arg.value("name")
                    val related = arg.value("relatedStateVariable")
                    assertEquals(name, expected.getValue(name), related)
                    assertTrue("Undeclared state variable $related", related in variables)
                    seen += name
                }
            }
        }
        assertEquals(expected.keys, seen)
    }

    /** Check the documented argument order and direction against each real request and response. */
    private fun call(action: String, args: String = "", service: String = AVT, instance: Int = 0, fault: Int? = null): Element {
        val inputs = if (service == AVT) "<InstanceID>$instance</InstanceID>$args" else args
        val body = """<s:Envelope xmlns:s="$SOAP"><s:Body><u:$action xmlns:u="$service">$inputs</u:$action></s:Body></s:Envelope>"""
        val headers = mapOf("soapaction" to "\"$service#$action\"")
        val result = if (service == AVT) receiver.avTransportSoap(headers, body.toByteArray())
            else receiver.connectionManagerSoap(headers, body.toByteArray())
        assertEquals(result.xml, fault != null, result.isFault)
        val envelope = parse(result.xml)
        assertEquals(SOAP, envelope.namespaceURI)
        val response = envelope.child("Body").elements().single()
        if (fault != null) {
            assertEquals("Fault", response.localName)
            val error = response.child("detail").child("UPnPError")
            assertEquals("urn:schemas-upnp-org:control-1-0", error.namespaceURI)
            assertEquals(fault.toString(), error.value("errorCode"))
            assertTrue(error.value("errorDescription").isNotBlank())
        } else {
            assertEquals("${action}Response", response.localName)
            assertEquals(service, response.namespaceURI)
            val scpd = if (service == AVT) transport else connections
            val declaration = scpd.child("actionList").elements().single { it.value("name") == action }
            val declared = declaration.child("argumentList").elements().map { it.value("direction") to it.value("name") }
            val sent = parse(body).child("Body").child(action).elements().map { "in" to it.localName }
            val returned = response.elements().map { "out" to it.localName }
            assertEquals(action, sent + returned, declared)
        }
        return response
    }

    private fun parse(text: String): Element = xml.parse(text.byteInputStream()).documentElement
    private fun Element.elements() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.child(name: String) = elements().single { it.localName == name }
    private fun Element.value(name: String) = child(name).textContent
    private fun String.escapeXml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private companion object {
        const val SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
        const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
        const val MEDIA = "http://192.168.1.12:9000/stream?part=1&sig=a%2Fb"
    }
}
