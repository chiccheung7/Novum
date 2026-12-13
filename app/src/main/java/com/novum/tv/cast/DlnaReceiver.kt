package com.novum.tv.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import androidx.core.content.edit
import com.novum.tv.core.cast.CastSession
import com.novum.tv.core.cast.CastTransportState
import java.net.Proxy
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** UPnP AV MediaRenderer for DLNA senders that push a reachable media URL. */
internal class DlnaReceiver(
    private val context: Context,
    private val controller: DlnaCastController,
) : AutoCloseable {
    private val pool = ThreadPoolExecutor(6, 6, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(12))
    private val eventPool = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(32),
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val eventClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
        .callTimeout(2, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val subscribers = ConcurrentHashMap<String, EventSubscriber>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val commandLock = Any()
    private var closed = false
    private lateinit var udn: String
    @Volatile private var running = false
    @Volatile private var http: ServerSocket? = null
    @Volatile private var ssdp: MulticastSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null

    fun start(onReady: (Boolean) -> Unit) {
        running = true
        pool.execute {
            try {
                val preferences = context.getSharedPreferences("dlna", Context.MODE_PRIVATE)
                udn = preferences.getString("udn", null) ?: ("uuid:" + UUID.randomUUID()).also { id ->
                    preferences.edit { putString("udn", id) }
                }
                val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
                runCatching {
                    wifi?.createMulticastLock("NovumDlna")?.run {
                        setReferenceCounted(false)
                        acquire()
                        multicastLock = this
                    }
                }
                http = ServerSocket(0)
                val socket = MulticastSocket(null)
                ssdp = socket
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(SSDP_PORT))
                val group = InetSocketAddress(SSDP_GROUP, SSDP_PORT)
                val joined = NetworkInterface.getNetworkInterfaces().toList()
                    .filter { runCatching { it.isUp && !it.isLoopback && it.supportsMulticast() }.getOrDefault(false) }
                    .count { runCatching { socket.joinGroup(group, it) }.isSuccess }
                check(joined > 0 && running)
                pool.execute(::httpLoop)
                serviceScope.launch {
                    // Position is queried via GetPositionInfo. Do not enqueue a NOTIFY every second.
                    controller.session.distinctUntilChangedBy { Triple(it?.id, it?.transportState, it?.durationMs) }
                        .collect { session ->
                            pruneSubscribers()
                            subscribers.values.forEach { subscriber -> eventPool.execute { sendEvent(subscriber, session) } }
                        }
                }
                onReady(true)
                ssdpLoop(socket)
            } catch (_: Exception) {
                if (running) onReady(false)
            } finally {
                close()
            }
        }
    }

    override fun close() {
        synchronized(commandLock) {
            closed = true
            running = false
        }
        serviceScope.cancel()
        subscribers.clear()
        eventClient.dispatcher.cancelAll()
        runCatching { http?.close() }
        runCatching { ssdp?.close() }
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        pool.shutdownNow()
        eventPool.shutdownNow()
    }

    // A request can finish parsing after the activity has disabled this receiver or started
    // its replacement. Never let that old request write to the shared playback controller.
    private inline fun applyCommand(command: () -> Boolean): Boolean = synchronized(commandLock) {
        !closed && command()
    }

    private fun httpLoop() {
        while (running) {
            val socket = try { http?.accept() ?: return } catch (_: Exception) { return }
            if (!socket.inetAddress.isSiteLocalAddress && !socket.inetAddress.isLinkLocalAddress) {
                socket.close()
                continue
            }
            clients.add(socket)
            try {
                pool.execute {
                    try { handle(socket) } finally { clients.remove(socket) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                clients.remove(socket)
                socket.close()
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = 5_000
                val input = BufferedInputStream(client.getInputStream())
                val request = readLine(input)?.split(' ', limit = 3) ?: return
                if (request.size < 2) return
                val headers = mutableMapOf<String, String>()
                var headerBytes = 0
                while (true) {
                    val line = readLine(input, MAX_HEADER_LINE) ?: break
                    headerBytes += line.length
                    if (headerBytes > MAX_HEADERS) {
                        writeHttpResponse(client, 431, "Request Header Fields Too Large")
                        return
                    }
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) headers[line.substring(0, separator).lowercase()] = line.substring(separator + 1).trim()
                }
                val sizeHeader = headers["content-length"]
                val bodySize = sizeHeader?.toIntOrNull() ?: 0
                if (bodySize !in 0..MAX_BODY) {
                    writeHttpResponse(client, 413, "Payload Too Large")
                    return
                }
                val body = ByteArray(bodySize)
                var offset = 0
                while (offset < bodySize) {
                    val count = input.read(body, offset, bodySize - offset)
                    if (count < 0) {
                        writeHttpResponse(client, 400, "Incomplete Request Body")
                        return
                    }
                    offset += count
                }

                if (!running) return
                val path = request[1].substringBefore('?')
                val method = request[0].uppercase()
                when {
                    method == "GET" && path == DEVICE_PATH -> writeHttpResponse(client, 200, deviceDescription(client.inetAddress))
                    method == "GET" && path == AVT_SCPD_PATH -> writeHttpResponse(client, 200, avTransportScpd())
                    method == "GET" && path == CM_SCPD_PATH -> writeHttpResponse(client, 200, connectionManagerScpd())
                    method == "POST" && path == AVT_CONTROL_PATH -> {
                        val result = avTransportSoap(headers, body)
                        writeHttpResponse(client, if (result.isFault) 500 else 200, result.xml)
                    }
                    method == "POST" && path == CM_CONTROL_PATH -> {
                        val result = connectionManagerSoap(headers, body)
                        writeHttpResponse(client, if (result.isFault) 500 else 200, result.xml)
                    }
                    method == "SUBSCRIBE" && path == AVT_EVENT_PATH -> subscribe(client, headers, AVT_SERVICE)
                    method == "SUBSCRIBE" && path == CM_EVENT_PATH -> subscribe(client, headers, CM_SERVICE)
                    method == "UNSUBSCRIBE" && path in setOf(AVT_EVENT_PATH, CM_EVENT_PATH) -> unsubscribe(client, headers)
                    else -> writeHttpResponse(client, 404, "Not Found")
                }
            } catch (_: Exception) {
                runCatching { writeHttpResponse(client, 500, "Internal Server Error") }
            }
        }
    }

    /** Reads one line byte by byte so buffering cannot consume the following SOAP body. */
    private fun readLine(input: java.io.InputStream, maxBytes: Int = MAX_HEADER_LINE): String? {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() <= maxBytes) {
            val next = input.read()
            if (next < 0) return if (bytes.size() == 0) null else bytes.toString(StandardCharsets.ISO_8859_1.name())
            if (next == '\n'.code) break
            if (next != '\r'.code) bytes.write(next)
        }
        if (bytes.size() > maxBytes) throw IllegalArgumentException("HTTP line too long")
        return bytes.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun writeHttpResponse(socket: Socket, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            412 -> "Precondition Failed"
            413 -> "Payload Too Large"
            431 -> "Request Header Fields Too Large"
            else -> "Internal Server Error"
        }
        val header = "HTTP/1.1 " + status + " " + reason + "\r\n" +
            "Content-Type: " + (if (body.startsWith("<?xml")) "text/xml; charset=utf-8" else "text/plain; charset=utf-8") + "\r\n" +
            "Content-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(StandardCharsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }

    internal fun avTransportSoap(headers: Map<String, String>, bytes: ByteArray): SoapResult {
        val body = String(bytes, StandardCharsets.UTF_8)
        val action = DlnaSoapCodec.action(headers["soapaction"]) ?:
            DlnaSoapCodec.bodyAction(body)
            ?: return fault(401, "Invalid Action")
        val supported = setOf(
            "SetAVTransportURI", "Play", "Pause", "Stop", "Seek", "GetTransportInfo",
            "GetPositionInfo", "GetMediaInfo", "GetCurrentTransportActions",
        )
        if (action !in supported) return fault(401, "Invalid Action")
        val id = DlnaSoapCodec.tag(body, "InstanceID")
        if (id != null && id != "0") return fault(718, "Invalid InstanceID")
        fun value(name: String) = DlnaSoapCodec.tag(body, name).orEmpty()
        val session = controller.session.value
        val inner = when (action) {
            "SetAVTransportURI" -> {
                val url = DlnaSoapCodec.mediaUrl(value("CurrentURI")) ?: return fault(402, "Invalid Args")
                val metadata = value("CurrentURIMetaData")
                val title = DlnaSoapCodec.tag(metadata, "title").orEmpty()
                val mimeType = mimeType(url, metadata)
                if (!applyCommand { controller.setMedia(url, title, mimeType); true }) {
                    return fault(701, "Transition not available")
                }
                ""
            }
            "Play" -> {
                if (session == null) return fault(701, "Transition not available")
                val speed = value("Speed")
                if (speed.isNotBlank() && speed != "1") return fault(717, "Play speed not supported")
                if (!applyCommand { controller.requestPlay(session.id) }) return fault(701, "Transition not available")
                ""
            }
            "Pause" -> {
                if (session == null || !applyCommand { controller.pause(session.id) }) {
                    return fault(701, "Transition not available")
                }
                ""
            }
            "Stop" -> {
                if (!applyCommand { session?.let { controller.stopPlayer(it.id) }; true }) {
                    return fault(701, "Transition not available")
                }
                ""
            }
            "Seek" -> {
                if (session == null) return fault(701, "Transition not available")
                // There is exactly one track, so media and track time share the same origin.
                if (value("Unit") !in SEEK_MODES) return fault(710, "Seek mode not supported")
                val positionMs = DlnaSoapCodec.seekMillis(value("Target")) ?: return fault(402, "Invalid Args")
                if (!applyCommand { controller.seek(positionMs, session.id) }) return fault(701, "Transition not available")
                ""
            }
            "GetTransportInfo" -> {
                val state = session?.let { transportState(it.transportState) } ?: "NO_MEDIA_PRESENT"
                val status = if (session?.transportState == CastTransportState.ERROR) "ERROR_OCCURRED" else "OK"
                "<CurrentTransportState>" + state + "</CurrentTransportState>" +
                    "<CurrentTransportStatus>" + status + "</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
            }
            "GetPositionInfo" -> {
                "<Track>" + (if (session == null) 0 else 1) + "</Track><TrackDuration>" + formatTime(session?.durationMs) + "</TrackDuration>" +
                    "<TrackMetaData>NOT_IMPLEMENTED</TrackMetaData><TrackURI>" + xml(session?.url.orEmpty()) + "</TrackURI>" +
                    "<RelTime>" + DlnaSoapCodec.formatTime(session?.positionMs ?: 0L) + "</RelTime>" +
                    "<AbsTime>" + DlnaSoapCodec.formatTime(session?.positionMs ?: 0L) + "</AbsTime><RelCount>0</RelCount><AbsCount>0</AbsCount>"
            }
            "GetMediaInfo" -> {
                "<NrTracks>" + (if (session == null) 0 else 1) + "</NrTracks><MediaDuration>" + formatTime(session?.durationMs) + "</MediaDuration>" +
                    "<CurrentURI>" + xml(session?.url.orEmpty()) + "</CurrentURI><CurrentURIMetaData>NOT_IMPLEMENTED</CurrentURIMetaData>" +
                    "<NextURI></NextURI><NextURIMetaData></NextURIMetaData><PlayMedium>NETWORK</PlayMedium>" +
                    "<RecordMedium>NOT_IMPLEMENTED</RecordMedium><WriteStatus>NOT_WRITABLE</WriteStatus>"
            }
            "GetCurrentTransportActions" -> {
                "<Actions>" + transportActions(session) + "</Actions>"
            }
            else -> return fault(401, "Invalid Action")
        }
        return SoapResult(response(AVT_SERVICE, action, inner), false)
    }

    internal fun connectionManagerSoap(headers: Map<String, String>, bytes: ByteArray): SoapResult {
        val action = DlnaSoapCodec.action(headers["soapaction"]) ?: DlnaSoapCodec.bodyAction(String(bytes, StandardCharsets.UTF_8))
            ?: return fault(401, "Invalid Action")
        val inner = when (action) {
            "GetProtocolInfo" -> "<Source></Source><Sink>http-get:*:*:*</Sink>"
            "GetCurrentConnectionIDs" -> "<ConnectionIDs>0</ConnectionIDs>"
            "GetCurrentConnectionInfo" -> """<RcsID>-1</RcsID><AVTransportID>0</AVTransportID><ProtocolInfo>http-get:*:*:*</ProtocolInfo><PeerConnectionManager></PeerConnectionManager><PeerConnectionID>-1</PeerConnectionID><Direction>Input</Direction><Status>OK</Status>"""
            else -> return fault(401, "Invalid Action")
        }
        return SoapResult(response(CM_SERVICE, action, inner), false)
    }

    private fun response(service: String, action: String, inner: String) =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + "Response xmlns:u=\"" + service + "\">" + inner + "</u:" + action + "Response></s:Body></s:Envelope>"

    private fun fault(code: Int, description: String): SoapResult {
        val xml = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>" + code + "</errorCode><errorDescription>" + xml(description) + "</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"
        return SoapResult(xml, true)
    }

    private fun ssdpLoop(socket: MulticastSocket) {
        while (running) {
            try {
                val data = ByteArray(4096)
                val packet = DatagramPacket(data, data.size)
                socket.receive(packet)
                val query = String(packet.data, packet.offset, packet.length, StandardCharsets.ISO_8859_1)
                if (!query.startsWith("M-SEARCH", ignoreCase = true)) continue
                if (!packet.address.isSiteLocalAddress && !packet.address.isLinkLocalAddress) continue
                val requested = Regex("(?im)^ST:\\s*(.+?)\\s*$").find(query)?.groupValues?.get(1)?.trim() ?: continue
                val matches = searchTargets(requested)
                val local = DatagramSocket().use { it.connect(packet.address, 9); it.localAddress }
                val location = "http://" + addressForUrl(local) + ":" + http?.localPort + DEVICE_PATH
                matches.forEach { target ->
                    val suffix = if (target == udn) "" else "::$target"
                    val answer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: " + location +
                        "\r\nSERVER: Android/1.0 UPnP/1.1 Novum/1.0\r\nST: " + target + "\r\nUSN: " + udn + suffix + "\r\n\r\n"
                    socket.send(DatagramPacket(answer.toByteArray(StandardCharsets.ISO_8859_1), answer.length, packet.address, packet.port))
                }
            } catch (_: Exception) {
                if (!running) return
            }
        }
    }

    private fun searchTargets(requested: String): List<String> {
        val targets = listOf(
            udn, "upnp:rootdevice",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            AVT_SERVICE,
            CM_SERVICE,
        )
        if (requested.equals("ssdp:all", ignoreCase = true)) return targets
        return targets.filter { it.equals(requested, ignoreCase = true) }
    }

    private fun deviceDescription(remote: InetAddress): String {
        val socketAddress = DatagramSocket().use { it.connect(remote, 9); addressForUrl(it.localAddress) }
        val base = "http://" + socketAddress + ":" + http?.localPort
        return """<?xml version="1.0" encoding="utf-8"?><root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>1</minor></specVersion><URLBase>""" + base + "/</URLBase>" +
            "<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Novum TV</friendlyName><manufacturer>Novum</manufacturer><modelName>Novum TV</modelName><UDN>" + udn + "</UDN><serviceList>" +
            serviceDescription(AVT_SERVICE, "urn:upnp-org:serviceId:AVTransport", AVT_CONTROL_PATH, AVT_EVENT_PATH, AVT_SCPD_PATH) +
            serviceDescription(CM_SERVICE, "urn:upnp-org:serviceId:ConnectionManager", CM_CONTROL_PATH, CM_EVENT_PATH, CM_SCPD_PATH) +
            "</serviceList></device></root>"
    }

    private fun serviceDescription(type: String, id: String, control: String, event: String, scpd: String) =
        "<service><serviceType>" + type + "</serviceType><serviceId>" + id + "</serviceId><controlURL>" + control +
            "</controlURL><eventSubURL>" + event + "</eventSubURL><SCPDURL>" + scpd + "</SCPDURL></service>"

    internal fun avTransportScpd(): String {
        val actions = listOf(
            actionScpd("SetAVTransportURI", "InstanceID,CurrentURI,CurrentURIMetaData"),
            actionScpd("Play", "InstanceID,Speed"), actionScpd("Pause", "InstanceID"),
            actionScpd("Stop", "InstanceID"), actionScpd("Seek", "InstanceID,Unit,Target"),
            actionScpd("GetTransportInfo", "InstanceID,CurrentTransportState,CurrentTransportStatus,CurrentSpeed"),
            actionScpd("GetPositionInfo", "InstanceID,Track,TrackDuration,TrackMetaData,TrackURI,RelTime,AbsTime,RelCount,AbsCount"),
            actionScpd("GetMediaInfo", "InstanceID,NrTracks,MediaDuration,CurrentURI,CurrentURIMetaData,NextURI,NextURIMetaData,PlayMedium,RecordMedium,WriteStatus"),
            actionScpd("GetCurrentTransportActions", "InstanceID,Actions"),
        ).joinToString("")
        val stateVariables = listOf(
            stateScpd("TransportState", "string", "STOPPED,PLAYING,PAUSED_PLAYBACK,TRANSITIONING,NO_MEDIA_PRESENT"),
            stateScpd("TransportStatus", "string", "OK,ERROR_OCCURRED"), stateScpd("TransportPlaySpeed", "string", "1"), stateScpd("CurrentMediaDuration", "string"),
            stateScpd("AVTransportURI", "uri"), stateScpd("AVTransportURIMetaData", "string"),
            stateScpd("CurrentTrack", "ui4"), stateScpd("NumberOfTracks", "ui4"), stateScpd("CurrentTrackDuration", "string"),
            stateScpd("CurrentTrackMetaData", "string"), stateScpd("CurrentTrackURI", "uri"),
            stateScpd("RelativeTimePosition", "string"), stateScpd("AbsoluteTimePosition", "string"),
            stateScpd("RelativeCounterPosition", "i4"), stateScpd("AbsoluteCounterPosition", "i4"),
            stateScpd("CurrentPlayMode", "string", "NORMAL"), stateScpd("CurrentTransportActions", "string"),
            stateScpd("LastChange", "string", sendEvents = true),
            stateScpd("NextAVTransportURI", "uri"), stateScpd("NextAVTransportURIMetaData", "string"),
            stateScpd("PlaybackStorageMedium", "string"), stateScpd("RecordStorageMedium", "string"),
            stateScpd("RecordMediumWriteStatus", "string"),
            stateScpd("A_ARG_TYPE_InstanceID", "ui4"), stateScpd("A_ARG_TYPE_SeekMode", "string", SEEK_MODES.joinToString(",")),
            stateScpd("A_ARG_TYPE_SeekTarget", "string"), stateScpd("A_ARG_TYPE_PlaySpeed", "string", "1"),
            stateScpd("A_ARG_TYPE_Channel", "string", "Master"), stateScpd("A_ARG_TYPE_GenericOK", "ui4"),
            stateScpd("A_ARG_TYPE_TransportStatus", "string"),
        ).joinToString("")
        return scpd(actions, stateVariables)
    }

    internal fun connectionManagerScpd(): String {
        val actions = listOf(
            actionScpd("GetProtocolInfo", "Source,Sink"),
            actionScpd("GetCurrentConnectionIDs", "ConnectionIDs"),
            actionScpd("GetCurrentConnectionInfo", "ConnectionID,RcsID,AVTransportID,ProtocolInfo,PeerConnectionManager,PeerConnectionID,Direction,Status"),
        ).joinToString("")
        val stateVariables = listOf(
            stateScpd("SourceProtocolInfo", "string", sendEvents = true), stateScpd("SinkProtocolInfo", "string", sendEvents = true),
            stateScpd("CurrentConnectionIDs", "string", sendEvents = true), stateScpd("A_ARG_TYPE_ConnectionID", "i4"),
            stateScpd("A_ARG_TYPE_RcsID", "i4"), stateScpd("A_ARG_TYPE_AVTransportID", "i4"),
            stateScpd("A_ARG_TYPE_ProtocolInfo", "string"), stateScpd("A_ARG_TYPE_ConnectionManager", "string"),
            stateScpd("A_ARG_TYPE_Direction", "string", "Input,Output"), stateScpd("A_ARG_TYPE_ConnectionStatus", "string", "OK,ContentFormatMismatch,InsufficientBandwidth,UnreliableChannel,Unknown"),
        ).joinToString("")
        return scpd(actions, stateVariables)
    }

    private fun scpd(actions: String, stateVariables: String) =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>" + actions + "</actionList><serviceStateTable>" + stateVariables + "</serviceStateTable></scpd>"

    private fun actionScpd(name: String, arguments: String): String {
        val names = arguments.split(',')
        val outputs = when (name) {
            "GetTransportInfo" -> setOf("CurrentTransportState", "CurrentTransportStatus", "CurrentSpeed")
            "GetPositionInfo" -> names.drop(1).toSet()
            "GetMediaInfo" -> names.drop(1).toSet()
            "GetCurrentTransportActions" -> setOf("Actions")
            "GetProtocolInfo" -> setOf("Source", "Sink")
            "GetCurrentConnectionIDs" -> setOf("ConnectionIDs")
            "GetCurrentConnectionInfo" -> names.drop(1).toSet()
            else -> emptySet()
        }
        val xml = names.joinToString("") { arg ->
            val isOutput = arg in outputs
            val related = when (arg) {
                "InstanceID" -> "A_ARG_TYPE_InstanceID"
                "CurrentURI" -> "AVTransportURI"
                "CurrentTransportState" -> "TransportState"
                "CurrentTransportStatus" -> "TransportStatus"
                "Track" -> "CurrentTrack"
                "TrackURI" -> "CurrentTrackURI"
                "CurrentURIMetaData" -> "AVTransportURIMetaData"
                "TrackDuration" -> "CurrentTrackDuration"
                "MediaDuration" -> "CurrentMediaDuration"
                "TrackMetaData" -> "CurrentTrackMetaData"
                "RelTime" -> "RelativeTimePosition"
                "AbsTime" -> "AbsoluteTimePosition"
                "RelCount" -> "RelativeCounterPosition"
                "AbsCount" -> "AbsoluteCounterPosition"
                "Actions" -> "CurrentTransportActions"
                "NrTracks" -> "NumberOfTracks"
                "NextURI" -> "NextAVTransportURI"
                "NextURIMetaData" -> "NextAVTransportURIMetaData"
                "PlayMedium" -> "PlaybackStorageMedium"
                "RecordMedium" -> "RecordStorageMedium"
                "WriteStatus" -> "RecordMediumWriteStatus"
                "Speed", "CurrentSpeed" -> "TransportPlaySpeed"
                "Unit" -> "A_ARG_TYPE_SeekMode"
                "Target" -> "A_ARG_TYPE_SeekTarget"
                "Source" -> "SourceProtocolInfo"
                "Sink" -> "SinkProtocolInfo"
                "ConnectionIDs" -> "CurrentConnectionIDs"
                "ConnectionID" -> "A_ARG_TYPE_ConnectionID"
                "RcsID" -> "A_ARG_TYPE_RcsID"
                "AVTransportID" -> "A_ARG_TYPE_AVTransportID"
                "ProtocolInfo" -> "A_ARG_TYPE_ProtocolInfo"
                "PeerConnectionManager" -> "A_ARG_TYPE_ConnectionManager"
                "PeerConnectionID" -> "A_ARG_TYPE_ConnectionID"
                "Direction" -> "A_ARG_TYPE_Direction"
                "Status" -> "A_ARG_TYPE_ConnectionStatus"
                else -> arg
            }
            "<argument><name>" + arg + "</name><direction>" + (if (isOutput) "out" else "in") + "</direction>" +
                "<relatedStateVariable>" + related + "</relatedStateVariable></argument>"
        }
        return "<action><name>" + name + "</name><argumentList>" + xml + "</argumentList></action>"
    }

    private fun stateScpd(name: String, type: String, allowed: String? = null, sendEvents: Boolean = false): String =
        "<stateVariable sendEvents=\"" + (if (sendEvents) "yes" else "no") + "\"><name>" + name + "</name><dataType>" + type + "</dataType>" +
            (allowed?.let { values -> "<allowedValueList>" + values.split(',').joinToString("") { "<allowedValue>" + it.trim() + "</allowedValue>" } + "</allowedValueList>" } ?: "") +
            "</stateVariable>"

    private fun pruneSubscribers() {
        val now = SystemClock.elapsedRealtime()
        subscribers.values.forEach { if (it.expiry <= now) subscribers.remove(it.sid, it) }
    }

    private fun subscribe(socket: Socket, headers: Map<String, String>, service: String) {
        pruneSubscribers()
        val sid = headers["sid"]
        val peer = socket.inetAddress
        val subscriber = if (sid != null) {
            val previous = subscribers[sid]
            if (previous == null || previous.service != service || previous.peer != peer ||
                "callback" in headers || "nt" in headers) {
                return writeHttpResponse(socket, 412, "Invalid SID")
            }
            previous.expiry = SystemClock.elapsedRealtime() + SUBSCRIPTION_MS
            previous
        } else {
            val callback = headers["callback"]?.removeSurrounding("<", ">")
            val uri = callback?.let { runCatching { URI(it) }.getOrNull() }
            // Only send to the numeric address that opened this connection. No DNS or redirects.
            if (uri == null || uri.scheme != "http" || uri.host?.removeSurrounding("[", "]") != peer.hostAddress ||
                uri.userInfo != null || uri.port == 0 || uri.port > 65535 || headers["nt"] != "upnp:event" ||
                subscribers.size >= 16) return writeHttpResponse(socket, 412, "Invalid Subscription")
            EventSubscriber("uuid:" + UUID.randomUUID(), uri.toASCIIString(), peer, service).also {
                subscribers[it.sid] = it
            }
        }
        socket.getOutputStream().apply {
            write(("HTTP/1.1 200 OK\r\nSID: " + subscriber.sid + "\r\nTIMEOUT: Second-1800\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(StandardCharsets.ISO_8859_1))
            flush()
        }
        if (sid == null) eventPool.execute { sendEvent(subscriber, controller.session.value) }
    }

    private fun unsubscribe(socket: Socket, headers: Map<String, String>) {
        val current = headers["sid"]?.let(subscribers::get)
        if (current == null || current.peer != socket.inetAddress || !subscribers.remove(current.sid, current)) {
            writeHttpResponse(socket, 412, "Invalid SID")
        } else writeHttpResponse(socket, 200, "")
    }

    private fun sendEvent(subscriber: EventSubscriber, session: CastSession?) {
        if (subscribers[subscriber.sid] !== subscriber || subscriber.expiry <= SystemClock.elapsedRealtime()) return
        runCatching {
            val properties = if (subscriber.service == AVT_SERVICE) {
                val state = session?.let { transportState(it.transportState) } ?: "NO_MEDIA_PRESENT"
                val status = if (session?.transportState == CastTransportState.ERROR) "ERROR_OCCURRED" else "OK"
                val duration = formatTime(session?.durationMs)
                val actions = transportActions(session)
                val lastChange = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/"><InstanceID val="0"><TransportState val="$state"/><TransportStatus val="$status"/><CurrentTrackDuration val="$duration"/><CurrentTransportActions val="$actions"/></InstanceID></Event>"""
                "<e:property><LastChange>" + xml(lastChange) + "</LastChange></e:property>"
            } else {
                "<e:property><SourceProtocolInfo></SourceProtocolInfo></e:property><e:property><SinkProtocolInfo>http-get:*:*:*</SinkProtocolInfo></e:property><e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property>"
            }
            val eventXml = """<?xml version="1.0"?><e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">$properties</e:propertyset>"""
            val request = Request.Builder().url(subscriber.callback)
                .method("NOTIFY", eventXml.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                .header("NT", "upnp:event").header("NTS", "upnp:propchange")
                .header("SID", subscriber.sid).header("SEQ", subscriber.nextSequence().toString()).build()
            eventClient.newCall(request).execute().use { check(it.isSuccessful) }
        }.onFailure { subscribers.remove(subscriber.sid) }
    }

    private fun mimeType(url: String, metadata: String): String {
        DlnaSoapCodec.resourceType(metadata)?.let { return it }
        return when (url.substringBefore('?').substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            "m4a" -> "audio/mp4"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mpd" -> "application/dash+xml"
            else -> "video/*"
        }
    }

    private fun transportActions(session: CastSession?): String = when {
        session == null -> ""
        !session.started || session.transportState == CastTransportState.ERROR -> "Play,Stop"
        session.durationMs == null -> "Play,Pause,Stop"
        else -> "Play,Pause,Stop,Seek"
    }

    private fun transportState(state: CastTransportState): String = when (state) {
        CastTransportState.PLAYING -> "PLAYING"
        CastTransportState.PAUSED -> "PAUSED_PLAYBACK"
        CastTransportState.TRANSITIONING -> "TRANSITIONING"
        CastTransportState.STOPPED -> "STOPPED"
        CastTransportState.ERROR -> "STOPPED"
    }

    private fun formatTime(positionMs: Long?) = positionMs?.let(DlnaSoapCodec::formatTime) ?: "00:00:00"

    private fun addressForUrl(address: InetAddress): String =
        if (address is Inet4Address) address.hostAddress else "[" + address.hostAddress + "]"

    private fun xml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    internal data class SoapResult(val xml: String, val isFault: Boolean)
    private class EventSubscriber(val sid: String, val callback: String, val peer: InetAddress, val service: String) {
        @Volatile var expiry = SystemClock.elapsedRealtime() + SUBSCRIPTION_MS
        private var sequence = 0L
        @Synchronized fun nextSequence(): Long = sequence++
    }

    private companion object {
        val SEEK_MODES = listOf("REL_TIME", "ABS_TIME")
        const val SUBSCRIPTION_MS = 1_800_000L
        const val SSDP_GROUP = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val MAX_HEADER_LINE = 8 * 1024
        const val MAX_HEADERS = 32 * 1024
        const val MAX_BODY = 64 * 1024
        const val DEVICE_PATH = "/device.xml"
        const val AVT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
        const val CM_SERVICE = "urn:schemas-upnp-org:service:ConnectionManager:1"
        const val AVT_CONTROL_PATH = "/AVTransport/control"
        const val AVT_EVENT_PATH = "/AVTransport/event"
        const val AVT_SCPD_PATH = "/AVTransport.xml"
        const val CM_CONTROL_PATH = "/ConnectionManager/control"
        const val CM_EVENT_PATH = "/ConnectionManager/event"
        const val CM_SCPD_PATH = "/ConnectionManager.xml"
    }
}
