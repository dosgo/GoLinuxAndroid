package com.dosgo.golinux

import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface

@Volatile private var cachedIpv4: String? = null
@Volatile private var cachedIpv4At = 0L

/**
 * Returns the phone's IPv4 address on the local network (WiFi/LAN), or null
 * when no usable interface is connected. Prefers wlan/ap/eth interfaces and
 * falls back to any non-loopback IPv4 interface.
 */
internal fun localIpv4(): String? {
    val now = SystemClock.elapsedRealtime()
    if (cachedIpv4At != 0L && now - cachedIpv4At < 2000L) return cachedIpv4
    var fallback: String? = null
    try {
        val ifaces = NetworkInterface.getNetworkInterfaces()
        while (ifaces != null && ifaces.hasMoreElements()) {
            val ni = ifaces.nextElement()
            if (!ni.isUp || ni.isLoopback) continue
            val name = ni.name.lowercase()
            val preferred = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")
            val addrs = ni.inetAddresses
            while (addrs.hasMoreElements()) {
                val v4 = addrs.nextElement() as? Inet4Address ?: continue
                if (v4.isLoopbackAddress || v4.isLinkLocalAddress) continue
                val ip = v4.hostAddress ?: continue
                if (preferred) {
                    cachedIpv4 = ip
                    cachedIpv4At = now
                    return ip
                }
                if (fallback == null) fallback = ip
            }
        }
    } catch (_: Throwable) {
    }
    cachedIpv4 = fallback
    cachedIpv4At = now
    return fallback
}
