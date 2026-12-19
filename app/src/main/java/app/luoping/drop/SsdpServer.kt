package app.luoping.drop

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

class SsdpServer(
    private val context: Context,
    private val udn: String,
    private val locationUrl: String,
) {
    private val running = AtomicBoolean(false)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var recvSocket: MulticastSocket? = null
    private var sendSocket: DatagramSocket? = null
    private var listenThread: Thread? = null
    private var announceThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("luoping-dlna")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }

        sendSocket = DatagramSocket().apply {
            reuseAddress = true
        }

        val sock = MulticastSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(SSDP_PORT))
            timeToLive = 4
            soTimeout = 2000
        }
        val group = InetAddress.getByName(SSDP_ADDR)
        val joined = joinAllWifiInterfaces(sock, group)
        if (!joined) {
            try {
                @Suppress("DEPRECATION")
                sock.joinGroup(group)
            } catch (_: Exception) {
            }
        }
        recvSocket = sock

        listenThread = Thread({ listenLoop(sock) }, "luoping-ssdp-rx").apply {
            isDaemon = true
            start()
        }
        announceThread = Thread({ announceLoop() }, "luoping-ssdp-tx").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            sendNotifyAll("ssdp:byebye")
        } catch (_: Exception) {
        }
        try {
            recvSocket?.close()
        } catch (_: Exception) {
        }
        try {
            sendSocket?.close()
        } catch (_: Exception) {
        }
        recvSocket = null
        sendSocket = null
        listenThread?.interrupt()
        announceThread?.interrupt()
        listenThread = null
        announceThread = null
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun joinAllWifiInterfaces(sock: MulticastSocket, group: InetAddress): Boolean {
        var joined = false
        try {
            val groupAddr = InetSocketAddress(group, SSDP_PORT)
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return false
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback || !ni.supportsMulticast()) continue
                val hasIpv4 = ni.inetAddresses.toList().any { !it.isLoopbackAddress && !it.hostAddress.contains(':') }
                if (!hasIpv4) continue
                try {
                    sock.joinGroup(groupAddr, ni)
                    joined = true
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        return joined
    }

    private fun listenLoop(sock: MulticastSocket) {
        val buf = ByteArray(4096)
        while (running.get()) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val raw = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                val st = parseSearchTarget(raw) ?: continue
                val targets = matchedTargets(st, udn)
                if (targets.isEmpty()) continue
                for ((targetSt, usn) in targets) {
                    val reply = buildSearchResponse(targetSt, usn, locationUrl)
                    val bytes = reply.toByteArray(Charsets.UTF_8)
                    val outPkt = DatagramPacket(bytes, bytes.size, pkt.address, pkt.port)
                    try {
                        sendSocket?.send(outPkt)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun announceLoop() {
        val delays = longArrayOf(0L, 400L, 900L)
        for (d in delays) {
            if (!running.get()) return
            if (d > 0) {
                try {
                    Thread.sleep(d)
                } catch (_: InterruptedException) {
                    return
                }
            }
            sendNotifyAll("ssdp:alive")
        }
        while (running.get()) {
            try {
                Thread.sleep(ANNOUNCE_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (!running.get()) return
            sendNotifyAll("ssdp:alive")
        }
    }

    private fun sendNotifyAll(nts: String) {
        val group = InetAddress.getByName(SSDP_ADDR)
        for ((nt, usn) in advertisedTargets(udn)) {
            val msg = buildNotify(nt, usn, nts, locationUrl)
            val bytes = msg.toByteArray(Charsets.UTF_8)
            val pkt = DatagramPacket(bytes, bytes.size, group, SSDP_PORT)
            try {
                sendSocket?.send(pkt)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val SSDP_ADDR = "239.255.255.250"
        const val SSDP_PORT = 1900
        private const val ANNOUNCE_INTERVAL_MS = 45_000L
        private const val SERVER_HEADER = "Linux/5.10 UPnP/1.0 Luoping/1.7"

        fun advertisedTargets(udn: String): List<Pair<String, String>> = listOf(
            "upnp:rootdevice" to "uuid:$udn::upnp:rootdevice",
            "uuid:$udn" to "uuid:$udn",
            DlnaXml.DEVICE_TYPE to "uuid:$udn::${DlnaXml.DEVICE_TYPE}",
            DlnaXml.AVT_SERVICE to "uuid:$udn::${DlnaXml.AVT_SERVICE}",
            DlnaXml.RC_SERVICE to "uuid:$udn::${DlnaXml.RC_SERVICE}",
            DlnaXml.CM_SERVICE to "uuid:$udn::${DlnaXml.CM_SERVICE}",
        )

        fun parseSearchTarget(raw: String): String? {
            val lines = raw.split("\r\n", "\n")
            val first = lines.firstOrNull()?.trim() ?: return null
            if (!first.startsWith("M-SEARCH", ignoreCase = true)) return null
            var manOk = false
            var st: String? = null
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                when (key) {
                    "man" -> if (value.contains("ssdp:discover", ignoreCase = true)) manOk = true
                    "st" -> st = value
                }
            }
            return if (manOk && !st.isNullOrBlank()) st else null
        }

        fun matchedTargets(st: String, udn: String): List<Pair<String, String>> {
            val all = advertisedTargets(udn)
            if (st.equals("ssdp:all", ignoreCase = true)) return all
            val exact = all.filter { it.first.equals(st, ignoreCase = true) }
            if (exact.isNotEmpty()) return exact
            if (st.startsWith("urn:schemas-upnp-org:device:MediaRenderer:", ignoreCase = true)) {
                return listOf(DlnaXml.DEVICE_TYPE to "uuid:$udn::${DlnaXml.DEVICE_TYPE}")
            }
            return emptyList()
        }

        fun buildSearchResponse(st: String, usn: String, locationUrl: String): String {
            return buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("CACHE-CONTROL: max-age=1800\r\n")
                append("DATE: ").append(rfc1123Now()).append("\r\n")
                append("EXT:\r\n")
                append("LOCATION: ").append(locationUrl).append("\r\n")
                append("SERVER: ").append(SERVER_HEADER).append("\r\n")
                append("ST: ").append(st).append("\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("BOOTID.UPNP.ORG: 1\r\n")
                append("CONFIGID.UPNP.ORG: 1\r\n")
                append("\r\n")
            }
        }

        fun buildNotify(nt: String, usn: String, nts: String, locationUrl: String): String {
            return buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: ").append(SSDP_ADDR).append(":").append(SSDP_PORT).append("\r\n")
                if (nts == "ssdp:alive") {
                    append("CACHE-CONTROL: max-age=1800\r\n")
                    append("LOCATION: ").append(locationUrl).append("\r\n")
                    append("SERVER: ").append(SERVER_HEADER).append("\r\n")
                }
                append("NT: ").append(nt).append("\r\n")
                append("NTS: ").append(nts).append("\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("BOOTID.UPNP.ORG: 1\r\n")
                append("CONFIGID.UPNP.ORG: 1\r\n")
                append("\r\n")
            }
        }

        private fun rfc1123Now(): String {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("GMT")
            return fmt.format(Date())
        }
    }
}
