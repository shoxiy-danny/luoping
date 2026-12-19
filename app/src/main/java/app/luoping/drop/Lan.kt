package app.luoping.drop

import java.net.NetworkInterface

object Lan {
    fun ipv4(): String? {
        val found = mutableListOf<String>()
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (ni in ifaces) {
            if (!ni.isUp || ni.isLoopback) continue
            for (addr in ni.inetAddresses) {
                if (addr.isLoopbackAddress || addr.hostAddress.contains(':')) continue
                val ip = addr.hostAddress ?: continue
                found += ip
            }
        }
        return found.firstOrNull { it.startsWith("192.168.") }
            ?: found.firstOrNull { it.startsWith("10.") }
            ?: found.firstOrNull { it.startsWith("172.") }
            ?: found.firstOrNull()
    }
}
