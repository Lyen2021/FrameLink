package com.framelink.app.signaling

import com.framelink.app.model.SenderState
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    private val preferredInterfacePrefixes = listOf("wlan", "ap", "swlan", "eth", "en")
    private val ignoredInterfacePrefixes = listOf("lo", "rmnet", "ccmni", "tun", "tap", "ppp", "dummy", "p2p")

    fun findLocalLanIpv4(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.orEmpty().lowercase()
                if (ignoredInterfacePrefixes.any { name.startsWith(it) }) continue

                val priority = preferredInterfacePrefixes.indexOfFirst { name.startsWith(it) }
                    .let { if (it >= 0) it else 100 }

                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val siteBonus = if (addr.isSiteLocalAddress) 0 else 50
                        candidates.add((priority + siteBonus) to ip)
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second.orEmpty()
    }

    fun findBroadcastAddresses(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.orEmpty().lowercase()
                if (ignoredInterfacePrefixes.any { name.startsWith(it) }) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val broadcast = ifaceAddr.broadcast
                    if (broadcast is Inet4Address) {
                        result.add(broadcast)
                    }
                }
            }
        }
        runCatching { result.add(InetAddress.getByName("255.255.255.255")) }
        return result.toList()
    }

    fun subnetPrefixOf(ipv4: String): String {
        val parts = ipv4.split(".")
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}." else ""
    }

    fun normalizeWebSocketUrl(rawInput: String, defaultPort: Int = SenderState.DEFAULT_WS_PORT): String? {
        val cleaned = rawInput.trim()
            .replace('：', ':')
            .replace(" ", "")
        if (cleaned.isEmpty()) return null

        val withoutScheme = when {
            cleaned.startsWith("ws://", ignoreCase = true) -> cleaned.substring(5)
            cleaned.startsWith("wss://", ignoreCase = true) -> return cleaned
            cleaned.startsWith("http://", ignoreCase = true) -> cleaned.substring(7)
            else -> cleaned
        }.trimEnd('/')

        if (withoutScheme.isEmpty()) return null

        // IPv6 literal with brackets: [fe80::1]:9876 or [fe80::1]
        if (withoutScheme.startsWith("[")) {
            val endBracket = withoutScheme.indexOf(']')
            if (endBracket <= 1) return null
            val hostPart = withoutScheme.substring(0, endBracket + 1)
            val rest = withoutScheme.substring(endBracket + 1)
            return if (rest.startsWith(":") && rest.length > 1) {
                val port = rest.substring(1).toIntOrNull() ?: return null
                if (port !in 1..65535) return null
                "ws://$hostPart:$port"
            } else if (rest.isEmpty()) {
                "ws://$hostPart:$defaultPort"
            } else {
                null
            }
        }

        val colonCount = withoutScheme.count { it == ':' }
        return when {
            colonCount == 0 -> "ws://$withoutScheme:$defaultPort"
            colonCount == 1 -> {
                val idx = withoutScheme.indexOf(':')
                val host = withoutScheme.substring(0, idx)
                val port = withoutScheme.substring(idx + 1).toIntOrNull()
                if (host.isBlank() || port == null || port !in 1..65535) null
                else "ws://$host:$port"
            }
            else -> {
                // Bare IPv6 address without brackets
                "ws://[$withoutScheme]:$defaultPort"
            }
        }
    }
}
