package app.luoping.drop

import android.content.Context
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DlnaHttpServer(
    private val appContext: Context,
    val port: Int,
    private val udn: String,
    private val friendlyName: String,
) {
    data class HttpResponse(
        val statusCode: Int,
        val statusText: String,
        val contentType: String = "text/xml; charset=\"utf-8\"",
        val body: String = "",
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        serverSocket = ss
        val exec = Executors.newCachedThreadPool()
        pool = exec
        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    exec.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "luoping-dlna-http").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(false, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        pool?.shutdownNow()
        pool = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 10_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.trim().split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val rawPath = parts[1]
                val path = rawPath.substringBefore('?')

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim().lowercase(Locale.US)
                        val v = line.substring(idx + 1).trim()
                        headers[k] = v
                    }
                }

                val body = readBody(input, headers)
                val resp = dispatch(method, path, headers, body)
                writeResponse(sock.getOutputStream(), method == "HEAD", resp)
            } catch (_: Exception) {
            }
        }
    }

    internal fun dispatch(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: String,
    ): HttpResponse {
        return when {
            (method == "GET" || method == "HEAD") && path == "/dlna/device.xml" ->
                HttpResponse(200, "OK", body = DlnaXml.deviceXml(udn, friendlyName))

            (method == "GET" || method == "HEAD") && path == "/dlna/avt_scpd.xml" ->
                HttpResponse(200, "OK", body = DlnaXml.avtScpdXml())

            (method == "GET" || method == "HEAD") && path == "/dlna/rc_scpd.xml" ->
                HttpResponse(200, "OK", body = DlnaXml.rcScpdXml())

            (method == "GET" || method == "HEAD") && path == "/dlna/cm_scpd.xml" ->
                HttpResponse(200, "OK", body = DlnaXml.cmScpdXml())

            method == "POST" && path == "/dlna/avt/control" ->
                handleAvtSoap(headers["soapaction"], body)

            method == "POST" && path == "/dlna/rc/control" ->
                handleRcSoap(headers["soapaction"], body)

            method == "POST" && path == "/dlna/cm/control" ->
                handleCmSoap(headers["soapaction"], body)

            method == "SUBSCRIBE" && path.startsWith("/dlna/") ->
                handleSubscribe(path, headers)

            method == "UNSUBSCRIBE" && path.startsWith("/dlna/") ->
                HttpResponse(200, "OK", contentType = "text/plain", body = "")

            method == "OPTIONS" ->
                HttpResponse(200, "OK", contentType = "text/plain", body = "")

            else ->
                HttpResponse(404, "Not Found", contentType = "text/plain", body = "Not Found")
        }
    }

    private fun parseAction(soapActionHeader: String?, body: String): String {
        val headerAction = soapActionHeader
            ?.trim()
            ?.trim('"')
            ?.substringAfter('#', "")
            ?.trim()
        if (!headerAction.isNullOrBlank()) return headerAction
        return DlnaXml.extractActionFromSoapBody(body).orEmpty()
    }

    private fun handleAvtSoap(soapAction: String?, body: String): HttpResponse {
        val action = parseAction(soapAction, body)
        val snap = CastController.snapshot()
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = DlnaXml.extractTag(body, "CurrentURI").orEmpty()
                val meta = DlnaXml.extractTag(body, "CurrentURIMetaData").orEmpty()
                CastController.setAvTransportUri(uri, meta)
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "SetNextAVTransportURI" -> {
                val uri = DlnaXml.extractTag(body, "NextURI").orEmpty()
                val meta = DlnaXml.extractTag(body, "NextURIMetaData").orEmpty()
                CastController.setNextAvTransportUri(uri, meta)
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "Play" -> {
                CastController.play()
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "Pause" -> {
                CastController.pause()
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "Stop" -> {
                CastController.stop()
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "Seek" -> {
                val target = DlnaXml.extractTag(body, "Target")
                val targetMs = DlnaXml.parseTimeMs(target)
                if (targetMs != null) {
                    CastController.seek(targetMs)
                }
                okSoap(DlnaXml.AVT_SERVICE, action, "")
            }

            "GetTransportInfo" -> okSoap(
                DlnaXml.AVT_SERVICE,
                action,
                "<CurrentTransportState>${DlnaXml.escapeXml(snap.transportState)}</CurrentTransportState>" +
                    "<CurrentTransportStatus>OK</CurrentTransportStatus>" +
                    "<CurrentSpeed>1</CurrentSpeed>",
            )

            "GetPositionInfo" -> {
                val dur = DlnaXml.formatTime(snap.durationMs)
                val pos = DlnaXml.formatTime(snap.positionMs)
                okSoap(
                    DlnaXml.AVT_SERVICE,
                    action,
                    "<Track>${if (snap.uri.isBlank()) 0 else 1}</Track>" +
                        "<TrackDuration>$dur</TrackDuration>" +
                        "<TrackMetaData>${DlnaXml.escapeXml(snap.meta)}</TrackMetaData>" +
                        "<TrackURI>${DlnaXml.escapeXml(snap.uri)}</TrackURI>" +
                        "<RelTime>$pos</RelTime>" +
                        "<AbsTime>$pos</AbsTime>" +
                        "<RelCount>2147483647</RelCount>" +
                        "<AbsCount>2147483647</AbsCount>",
                )
            }

            "GetMediaInfo" -> {
                val dur = DlnaXml.formatTime(snap.durationMs)
                okSoap(
                    DlnaXml.AVT_SERVICE,
                    action,
                    "<NrTracks>${if (snap.uri.isBlank()) 0 else 1}</NrTracks>" +
                        "<MediaDuration>$dur</MediaDuration>" +
                        "<CurrentURI>${DlnaXml.escapeXml(snap.uri)}</CurrentURI>" +
                        "<CurrentURIMetaData>${DlnaXml.escapeXml(snap.meta)}</CurrentURIMetaData>" +
                        "<NextURI>${DlnaXml.escapeXml(snap.nextUri)}</NextURI>" +
                        "<NextURIMetaData>${DlnaXml.escapeXml(snap.nextMeta)}</NextURIMetaData>" +
                        "<PlayMedium>NETWORK</PlayMedium>" +
                        "<RecordMedium>NOT_IMPLEMENTED</RecordMedium>" +
                        "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>",
                )
            }

            "GetDeviceCapabilities" -> okSoap(
                DlnaXml.AVT_SERVICE,
                action,
                "<PlayMedia>NETWORK</PlayMedia>" +
                    "<RecMedia>NOT_IMPLEMENTED</RecMedia>" +
                    "<RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>",
            )

            "GetTransportSettings" -> okSoap(
                DlnaXml.AVT_SERVICE,
                action,
                "<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>",
            )

            "GetCurrentTransportActions" -> okSoap(
                DlnaXml.AVT_SERVICE,
                action,
                "<Actions>Play,Stop,Pause,Seek</Actions>",
            )

            "Next", "Previous" -> okSoap(DlnaXml.AVT_SERVICE, action, "")

            else -> HttpResponse(500, "Internal Server Error", body = DlnaXml.soapFault(401, "Invalid Action: $action"))
        }
    }

    private fun handleRcSoap(soapAction: String?, body: String): HttpResponse {
        val action = parseAction(soapAction, body)
        return when (action) {
            "ListPresets" -> okSoap(
                DlnaXml.RC_SERVICE,
                action,
                "<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>",
            )

            "SelectPreset" -> okSoap(DlnaXml.RC_SERVICE, action, "")

            "GetVolume" -> okSoap(
                DlnaXml.RC_SERVICE,
                action,
                "<CurrentVolume>${CastController.getVolume(appContext)}</CurrentVolume>",
            )

            "SetVolume" -> {
                val vol = DlnaXml.extractTag(body, "DesiredVolume")?.toIntOrNull()
                if (vol != null) CastController.setVolume(appContext, vol)
                okSoap(DlnaXml.RC_SERVICE, action, "")
            }

            "GetMute" -> okSoap(
                DlnaXml.RC_SERVICE,
                action,
                "<CurrentMute>${if (CastController.getMute(appContext)) 1 else 0}</CurrentMute>",
            )

            "SetMute" -> {
                val raw = DlnaXml.extractTag(body, "DesiredMute")?.lowercase(Locale.US)
                val muted = raw == "1" || raw == "true"
                CastController.setMute(appContext, muted)
                okSoap(DlnaXml.RC_SERVICE, action, "")
            }

            else -> HttpResponse(500, "Internal Server Error", body = DlnaXml.soapFault(401, "Invalid Action: $action"))
        }
    }

    private fun handleCmSoap(soapAction: String?, body: String): HttpResponse {
        val action = parseAction(soapAction, body)
        return when (action) {
            "GetProtocolInfo" -> okSoap(
                DlnaXml.CM_SERVICE,
                action,
                "<Source></Source><Sink>${DlnaXml.escapeXml(DlnaXml.sinkProtocolInfo())}</Sink>",
            )

            "GetCurrentConnectionIDs" -> okSoap(
                DlnaXml.CM_SERVICE,
                action,
                "<ConnectionIDs>0</ConnectionIDs>",
            )

            "GetCurrentConnectionInfo" -> okSoap(
                DlnaXml.CM_SERVICE,
                action,
                "<RcsID>0</RcsID>" +
                    "<AVTransportID>0</AVTransportID>" +
                    "<ProtocolInfo></ProtocolInfo>" +
                    "<PeerConnectionManager></PeerConnectionManager>" +
                    "<PeerConnectionID>-1</PeerConnectionID>" +
                    "<Direction>Input</Direction>" +
                    "<Status>OK</Status>",
            )

            else -> HttpResponse(500, "Internal Server Error", body = DlnaXml.soapFault(401, "Invalid Action: $action"))
        }
    }

    private fun handleSubscribe(path: String, headers: Map<String, String>): HttpResponse {
        val sid = headers["sid"]?.ifBlank { null } ?: "uuid:${UUID.randomUUID()}"
        val callback = headers["callback"]?.trim()
            ?.removePrefix("<")?.substringBefore('>')
            ?.trim()
        if (!callback.isNullOrBlank() && callback.startsWith("http://", ignoreCase = true)) {
            val eventXml = when {
                path.contains("/avt/") -> {
                    val snap = CastController.snapshot()
                    DlnaXml.buildAvtEventXml(snap.transportState, snap.uri, snap.meta, DlnaXml.formatTime(snap.durationMs))
                }
                path.contains("/rc/") -> DlnaXml.buildRcEventXml(
                    CastController.getVolume(appContext),
                    CastController.getMute(appContext),
                )
                else -> """<?xml version="1.0" encoding="utf-8"?><e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0"><e:property><SourceProtocolInfo></SourceProtocolInfo></e:property><e:property><SinkProtocolInfo>${DlnaXml.escapeXml(DlnaXml.sinkProtocolInfo())}</SinkProtocolInfo></e:property><e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property></e:propertyset>"""
            }
            pool?.execute { sendInitialGenaNotify(callback, sid, eventXml) }
        }
        return HttpResponse(
            statusCode = 200,
            statusText = "OK",
            contentType = "text/plain",
            body = "",
            extraHeaders = mapOf(
                "SID" to sid,
                "TIMEOUT" to "Second-1800",
            ),
        )
    }

    private fun sendInitialGenaNotify(callbackUrl: String, sid: String, xml: String) {
        try {
            val u = URI(callbackUrl)
            val host = u.host ?: return
            val p = if (u.port > 0) u.port else 80
            val targetPath = (u.rawPath?.ifEmpty { "/" } ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
            val payload = xml.toByteArray(Charsets.UTF_8)
            Socket().use { s ->
                s.connect(InetSocketAddress(host, p), 2000)
                s.soTimeout = 2000
                val header = buildString {
                    append("NOTIFY $targetPath HTTP/1.1\r\n")
                    append("HOST: $host:$p\r\n")
                    append("CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n")
                    append("NT: upnp:event\r\n")
                    append("NTS: upnp:propchange\r\n")
                    append("SID: $sid\r\n")
                    append("SEQ: 0\r\n")
                    append("CONTENT-LENGTH: ${payload.size}\r\n")
                    append("CONNECTION: close\r\n\r\n")
                }
                val out = s.getOutputStream()
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(payload)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun okSoap(serviceType: String, action: String, innerXml: String): HttpResponse =
        HttpResponse(200, "OK", body = DlnaXml.soapResponse(serviceType, action, innerXml))

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            b = input.read()
        }
        return baos.toString("UTF-8")
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): String {
        val te = headers["transfer-encoding"]?.lowercase(Locale.US)
        if (te != null && te.contains("chunked")) {
            val baos = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input)?.trim() ?: break
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (size <= 0) break
                val buf = ByteArray(size)
                readExact(input, buf)
                baos.write(buf)
                readLine(input) // trailing CRLF
            }
            return baos.toString("UTF-8")
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0 || len > 512 * 1024) return ""
        val buf = ByteArray(len)
        readExact(input, buf)
        return String(buf, Charsets.UTF_8)
    }

    private fun readExact(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) break
            off += n
        }
    }

    private fun writeResponse(out: OutputStream, headOnly: Boolean, resp: HttpResponse) {
        val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ${resp.statusCode} ${resp.statusText}\r\n")
            append("CONTENT-TYPE: ${resp.contentType}\r\n")
            append("CONTENT-LENGTH: ${bodyBytes.size}\r\n")
            append("DATE: ${rfc1123Now()}\r\n")
            append("SERVER: Linux/5.10 UPnP/1.0 Luoping/1.7\r\n")
            append("EXT:\r\n")
            for ((k, v) in resp.extraHeaders) {
                append("$k: $v\r\n")
            }
            append("CONNECTION: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        if (!headOnly && bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    private fun rfc1123Now(): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        return fmt.format(Date())
    }
}
