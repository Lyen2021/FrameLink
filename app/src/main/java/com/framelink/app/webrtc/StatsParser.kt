package com.framelink.app.webrtc

import com.framelink.app.model.ViewerStats

data class RawStatsSnapshot(
    val timestampUs: Double = 0.0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val reportedFps: Double = 0.0,
    val framesDecoded: Long = 0L,
    val bytesReceived: Long = 0L,
    val packetsReceived: Long = 0L,
    val packetsLost: Long = 0L,
    val codecMimeType: String = "",
    val currentRoundTripTimeSec: Double = -1.0,
    val localCandidateIp: String = "",
    val remoteCandidateIp: String = "",
    val localCandidateType: String = "",
    val remoteCandidateType: String = "",
    val jitterBufferDelaySec: Double = 0.0,
    val jitterBufferEmittedCount: Long = 0L,
    val totalDecodeTimeSec: Double = 0.0
)

class StatsCalculator {
    private var previous: RawStatsSnapshot? = null

    fun reset() {
        previous = null
    }

    fun update(current: RawStatsSnapshot, iceFailed: Boolean = false): ViewerStats {
        val prev = previous
        previous = current

        var bitrateMbps = 0.0
        var fps = current.reportedFps
        var jitterMs = -1.0
        var decodeMs = -1.0
        var packetLossPercent = 0.0

        if (prev != null && current.timestampUs > prev.timestampUs) {
            val dtSec = (current.timestampUs - prev.timestampUs) / 1_000_000.0
            if (dtSec > 0.05) {
                val deltaBytes = (current.bytesReceived - prev.bytesReceived).coerceAtLeast(0L)
                bitrateMbps = (deltaBytes * 8.0) / (dtSec * 1_000_000.0)

                val deltaFrames = (current.framesDecoded - prev.framesDecoded).coerceAtLeast(0L)
                if (fps <= 0.1 && deltaFrames > 0L) {
                    fps = deltaFrames / dtSec
                }

                if (deltaFrames > 0L) {
                    val deltaDecode = (current.totalDecodeTimeSec - prev.totalDecodeTimeSec).coerceAtLeast(0.0)
                    decodeMs = (deltaDecode / deltaFrames) * 1000.0
                }

                val deltaEmitted = (current.jitterBufferEmittedCount - prev.jitterBufferEmittedCount)
                    .coerceAtLeast(0L)
                if (deltaEmitted > 0L) {
                    val deltaJitter = (current.jitterBufferDelaySec - prev.jitterBufferDelaySec)
                        .coerceAtLeast(0.0)
                    jitterMs = (deltaJitter / deltaEmitted) * 1000.0
                }

                val deltaRecvPkts = (current.packetsReceived - prev.packetsReceived).coerceAtLeast(0L)
                val deltaLostPkts = (current.packetsLost - prev.packetsLost).coerceAtLeast(0L)
                val totalPkts = deltaRecvPkts + deltaLostPkts
                if (totalPkts > 0L) {
                    packetLossPercent = (deltaLostPkts.toDouble() / totalPkts.toDouble()) * 100.0
                }
            }
        }

        val rttMs = if (current.currentRoundTripTimeSec >= 0.0) {
            current.currentRoundTripTimeSec * 1000.0
        } else {
            -1.0
        }

        val networkWarning = when {
            packetLossPercent > 4.0 -> String.format("网络波动（丢包 %.1f%%），已锁死高清分辨率不降糊", packetLossPercent)
            bitrateMbps in 0.05..1.5 && current.frameWidth >= 1080 -> "当前带宽偏低，已优先保持高清分辨率"
            else -> null
        }

        return ViewerStats(
            width = current.frameWidth,
            height = current.frameHeight,
            fps = fps,
            bitrateMbps = bitrateMbps,
            rttMs = rttMs,
            packetLossPercent = packetLossPercent,
            codecName = formatCodecName(current.codecMimeType),
            iceConnectionType = classifyIceType(
                localIp = current.localCandidateIp,
                remoteIp = current.remoteCandidateIp,
                localType = current.localCandidateType,
                remoteType = current.remoteCandidateType,
                iceFailed = iceFailed
            ),
            jitterBufferMs = jitterMs,
            decodeTimeMs = decodeMs,
            networkWarning = networkWarning
        )
    }

    companion object {
        fun formatCodecName(mimeType: String): String {
            val lower = mimeType.lowercase()
            return when {
                lower.contains("h265") || lower.contains("hevc") -> "H.265"
                lower.contains("h264") || lower.contains("avc") -> "H.264"
                lower.contains("av1") -> "AV1"
                lower.contains("vp9") -> "VP9"
                lower.contains("vp8") -> "VP8"
                else -> "-"
            }
        }

        fun classifyIceType(
            localIp: String,
            remoteIp: String,
            localType: String,
            remoteType: String,
            iceFailed: Boolean
        ): String {
            if (iceFailed) return "连接失败"
            if (localType.equals("relay", ignoreCase = true) ||
                remoteType.equals("relay", ignoreCase = true)
            ) {
                return "中继转发"
            }
            val candidateIp = remoteIp.ifBlank { localIp }
            val pathTag = buildPathTag(localType, remoteType)
            return when {
                candidateIp.contains(":") -> "P2P IPv6 直连$pathTag"
                candidateIp.contains(".") -> "P2P IPv4 直连$pathTag"
                else -> "连接中"
            }
        }

        private fun buildPathTag(localType: String, remoteType: String): String {
            val l = localType.lowercase()
            val r = remoteType.lowercase()
            val tag = when {
                l == "srflx" || r == "srflx" -> "srflx"
                l == "prflx" || r == "prflx" -> "prflx"
                l == "host" || r == "host" -> "host"
                else -> ""
            }
            return if (tag.isNotEmpty()) " ($tag)" else ""
        }
    }
}
