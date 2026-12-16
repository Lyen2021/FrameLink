package com.framelink.app.logging

/**
 * Masks IPv4 / IPv6 / mDNS addresses in logs and ICE candidate summaries so exported
 * diagnostic logs never leak raw home or carrier IP addresses.
 */
object LogSanitizer {

    private val IPV4_REGEX = Regex(
        """(?<![\d.])((?:25[0-5]|2[0-4]\d|1?\d\d?)\.(?:25[0-5]|2[0-4]\d|1?\d\d?))\.(?:25[0-5]|2[0-4]\d|1?\d\d?)\.(?:25[0-5]|2[0-4]\d|1?\d\d?)(?![\d.])"""
    )

    private val IPV6_REGEX = Regex(
        """(?i)(?<![0-9a-f:])([0-9a-f]{1,4}:[0-9a-f]{1,4}:(?:[0-9a-f]{0,4}:){1,5}[0-9a-f]{0,4}|[0-9a-f]{1,4}::[0-9a-f:]*|::[0-9a-f:]+)(?![0-9a-f:])"""
    )

    private val TIME_ONLY_REGEX = Regex("""^\d{2}:\d{2}:\d{2}$""")

    private val MDNS_REGEX = Regex("""(?i)\b[0-9a-f-]{8,}\.local\b""")

    fun maskIp(rawIp: String): String {
        val ip = rawIp.trim().removePrefix("[").removeSuffix("]")
        if (ip.isEmpty()) return ""
        if (ip.endsWith(".local", ignoreCase = true)) {
            return "*.local"
        }
        if (ip == "::1" || ip == "127.0.0.1") {
            return ip
        }
        if (ip.contains('.') && !ip.contains(':')) {
            val parts = ip.split('.')
            if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
                return "${parts[0]}.${parts[1]}.*.*"
            }
            return ip
        }
        if (ip.contains(':')) {
            val lower = ip.lowercase()
            if (lower.startsWith("fe80:")) return "fe80:*:*"
            val segments = lower.split(':').filter { it.isNotEmpty() }
            return when {
                segments.size >= 2 -> "${segments[0]}:${segments[1]}:*:*"
                segments.size == 1 -> "${segments[0]}:*:*"
                else -> "*:*"
            }
        }
        return ip
    }

    fun maskIpsInText(text: String): String {
        if (text.isEmpty()) return text
        var out = MDNS_REGEX.replace(text, "*.local")
        out = IPV4_REGEX.replace(out) { m ->
            if (m.value == "127.0.0.1") m.value else "${m.groupValues[1]}.*.*"
        }
        out = IPV6_REGEX.replace(out) { m ->
            val value = m.value
            if (TIME_ONLY_REGEX.matches(value) || value == "::1") {
                value
            } else {
                maskIp(value)
            }
        }
        return out
    }

    /**
     * Extracts ICE candidate metadata while masking IP addresses.
     * RFC 5245: candidate:<foundation> <component> <protocol> <priority> <ip> <port> typ <type> [raddr <ip> rport <port>]
     */
    fun summarizeIceCandidate(candidateSdp: String): String {
        val cleaned = candidateSdp.removePrefix("a=").trim()
        val tokens = cleaned.split(Regex("\\s+"))
        if (tokens.size < 8) {
            return maskIpsInText(cleaned.take(80))
        }
        val typIdx = tokens.indexOf("typ")
        if (typIdx < 6 || typIdx + 1 >= tokens.size) {
            return maskIpsInText(cleaned.take(80))
        }
        val proto = tokens[2].lowercase()
        val ip = maskIp(tokens[4])
        val port = tokens[5]
        val type = tokens[typIdx + 1].lowercase()
        val raddrIdx = tokens.indexOf("raddr")
        val rportIdx = tokens.indexOf("rport")
        val rPart = if (raddrIdx > 0 && raddrIdx + 1 < tokens.size) {
            val rIp = maskIp(tokens[raddrIdx + 1])
            val rPort = if (rportIdx > 0 && rportIdx + 1 < tokens.size) ":${tokens[rportIdx + 1]}" else ""
            " raddr=$rIp$rPort"
        } else {
            ""
        }
        val family = if (tokens[4].contains(':')) "v6" else "v4"
        return "typ=$type $family/$proto ip=$ip:$port$rPart"
    }
}
