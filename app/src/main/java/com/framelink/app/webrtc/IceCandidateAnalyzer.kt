package com.framelink.app.webrtc

data class IceFailureDiagnosis(
    val title: String,
    val detail: String
)

/**
 * Tracks local and remote ICE candidates to diagnose P2P punch-through failures accurately:
 * - Room missing/expired
 * - Only host candidates gathered (UDP/STUN blocked by firewall/proxy/campus net)
 * - Symmetric NAT (multiple external srflx ports mapped from the same local base port)
 * - Generic ICE FAILED / timeout with actionable IPv6 & Wi-Fi troubleshooting steps
 */
class IceCandidateAnalyzer {

    private val lock = Any()

    private var localHostCount = 0
    private var localSrflxCount = 0
    private var localPublicIpv6Count = 0

    private var remoteHostCount = 0
    private var remoteSrflxCount = 0
    private var remotePublicIpv6Count = 0

    // Maps "raddr:rport" -> set of observed external "ip:port" across multiple STUN servers
    private val localPortMappings = HashMap<String, MutableSet<String>>()
    private val remotePortMappings = HashMap<String, MutableSet<String>>()

    fun reset() {
        synchronized(lock) {
            localHostCount = 0
            localSrflxCount = 0
            localPublicIpv6Count = 0
            remoteHostCount = 0
            remoteSrflxCount = 0
            remotePublicIpv6Count = 0
            localPortMappings.clear()
            remotePortMappings.clear()
        }
    }

    fun recordLocal(candidateSdp: String) {
        synchronized(lock) {
            recordInternal(candidateSdp, isLocal = true)
        }
    }

    fun recordRemote(candidateSdp: String) {
        synchronized(lock) {
            recordInternal(candidateSdp, isLocal = false)
        }
    }

    private fun recordInternal(sdp: String, isLocal: Boolean) {
        val parsed = parseCandidate(sdp) ?: return
        when (parsed.type) {
            "host" -> {
                if (isLocal) {
                    localHostCount++
                    if (isPublicIpv6(parsed.ip)) localPublicIpv6Count++
                } else {
                    remoteHostCount++
                    if (isPublicIpv6(parsed.ip)) remotePublicIpv6Count++
                }
            }
            "srflx", "prflx" -> {
                if (isLocal) {
                    localSrflxCount++
                    if (isPublicIpv6(parsed.ip)) localPublicIpv6Count++
                    if (parsed.baseKey != null) {
                        localPortMappings.getOrPut(parsed.baseKey) { HashSet() }
                            .add("${parsed.ip}:${parsed.port}")
                    }
                } else {
                    remoteSrflxCount++
                    if (isPublicIpv6(parsed.ip)) remotePublicIpv6Count++
                    if (parsed.baseKey != null) {
                        remotePortMappings.getOrPut(parsed.baseKey) { HashSet() }
                            .add("${parsed.ip}:${parsed.port}")
                    }
                }
            }
        }
    }

    fun isLocalSymmetricNat(): Boolean = synchronized(lock) {
        localPortMappings.values.any { it.size >= 2 }
    }

    fun isRemoteSymmetricNat(): Boolean = synchronized(lock) {
        remotePortMappings.values.any { it.size >= 2 }
    }

    fun diagnoseFailure(isPublicMode: Boolean): IceFailureDiagnosis {
        synchronized(lock) {
            if (!isPublicMode) {
                return IceFailureDiagnosis(
                    title = "局域网 P2P 直连失败",
                    detail = "请确认两台设备连在同一个 Wi-Fi 下，且路由器未开启「AP 隔离 / 访客隔离」，同时关闭手机代理或 VPN 后重试。"
                )
            }

            val localHasPublicPath = localSrflxCount > 0 || localPublicIpv6Count > 0
            val remoteHasPublicPath = remoteSrflxCount > 0 || remotePublicIpv6Count > 0
            val localSym = localPortMappings.values.any { it.size >= 2 }
            val remoteSym = remotePortMappings.values.any { it.size >= 2 }

            return when {
                !localHasPublicPath && localHostCount > 0 -> IceFailureDiagnosis(
                    title = "本机 UDP / STUN 打洞被拦截",
                    detail = "本机仅采集到内网候选（host=$localHostCount，公网 srflx=0，公网 IPv6=0），说明当前 Wi-Fi 防火墙、校园网/公司网或代理软件拦截了 UDP。\n建议：① 关闭代理或 VPN；② 切换至手机 5G 流量或家庭宽带 Wi-Fi 后重试。"
                )
                !remoteHasPublicPath && remoteHostCount > 0 -> IceFailureDiagnosis(
                    title = "发送端 UDP / STUN 打洞被拦截",
                    detail = "发送端仅上报了内网候选（host=$remoteHostCount，公网 srflx=0，公网 IPv6=0），未能获取公网映射地址。\n建议：请发送端关闭代理/VPN，或切换到家庭 Wi-Fi / 手机 5G 后重新开始共享。"
                )
                localSym || remoteSym -> {
                    val side = when {
                        localSym && remoteSym -> "双端均检测到对称型 NAT"
                        localSym -> "本机检测到对称型 NAT"
                        else -> "发送端检测到对称型 NAT"
                    }
                    IceFailureDiagnosis(
                        title = "P2P 打洞失败（$side）",
                        detail = "由于当前仅做纯 P2P 直连、不走中转服务器，对称型 NAT（常见于部分运营商移动网或双层路由）会为不同目标分配随机端口，导致 IPv4 打洞失败。\n建议：① 在路由器或手机蜂窝设置里开启 IPv6（优先走 IPv6 直连）；② 将其中一端换到家庭宽带 Wi-Fi 或电信/联通网络重试。"
                    )
                }
                else -> IceFailureDiagnosis(
                    title = "公网 P2P 直连超时或打洞失败",
                    detail = "双方已交换公网候选（本机 srflx=$localSrflxCount/IPv6=$localPublicIpv6Count，对端 srflx=$remoteSrflxCount/IPv6=$remotePublicIpv6Count），但直连通道未打通（常见于严格型 NAT 或路由器防火墙拦截）。\n建议：① 确认双方网络已开启 IPv6；② 关闭代理/VPN，或将其中一端改连家庭 Wi-Fi 后重试。"
                )
            }
        }
    }

    internal data class ParsedCandidate(
        val ip: String,
        val port: String,
        val type: String,
        val baseKey: String?
    )

    companion object {
        internal fun parseCandidate(sdp: String): ParsedCandidate? {
            val cleaned = sdp.removePrefix("a=").trim()
            val tokens = cleaned.split(Regex("\\s+"))
            // RFC 5245: candidate:<foundation> <component> <protocol> <priority> <ip> <port> typ <type> ...
            if (tokens.size < 8) return null
            val typIdx = tokens.indexOf("typ")
            if (typIdx < 6 || typIdx + 1 >= tokens.size) return null
            val ip = tokens[4]
            val port = tokens[5]
            val type = tokens[typIdx + 1].lowercase()
            val raddrIdx = tokens.indexOf("raddr")
            val rportIdx = tokens.indexOf("rport")
            val baseKey = if (raddrIdx > 0 && raddrIdx + 1 < tokens.size &&
                rportIdx > 0 && rportIdx + 1 < tokens.size
            ) {
                "${tokens[raddrIdx + 1]}:${tokens[rportIdx + 1]}"
            } else {
                null
            }
            return ParsedCandidate(ip = ip, port = port, type = type, baseKey = baseKey)
        }

        internal fun isPublicIpv6(ip: String): Boolean {
            if (!ip.contains(":")) return false
            val lower = ip.lowercase()
            return !lower.startsWith("fe80:") &&
                !lower.startsWith("fc") &&
                !lower.startsWith("fd") &&
                lower != "::1" &&
                lower != "::"
        }
    }
}
