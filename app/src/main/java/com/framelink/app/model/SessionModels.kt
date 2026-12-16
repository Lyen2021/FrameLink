package com.framelink.app.model

data class DiscoveredPeer(
    val deviceName: String,
    val ip: String,
    val port: Int,
    val resolutionLabel: String,
    val fps: Int,
    val bitrateMbps: Int,
    val lastSeenMs: Long
) {
    val address: String get() = "$ip:$port"
}

data class SenderState(
    val isSharing: Boolean = false,
    val isStarting: Boolean = false,
    val config: StreamConfig = StreamConfig(),
    val roomCode: String = "",
    val lanIp: String = "",
    val serverPort: Int = DEFAULT_WS_PORT,
    val signalingReady: Boolean = false,
    val viewerConnected: Boolean = false,
    val p2pConnected: Boolean = false,
    val statusText: String = "未开始共享",
    val activeResolution: String = "",
    val activeCodecLabel: String = "H.264",
    val localSupportsH265Encode: Boolean = false,
    val codecFallbackNotice: String? = null,
    val receiverMismatchNotice: String? = null,
    val thermalWarning: String? = null,
    val audioWarning: String? = null,
    val singleAppWarning: String? = null,
    val errorMessage: String? = null
) {
    val serverAddress: String
        get() = if (lanIp.isNotBlank()) "$lanIp:$serverPort" else ""

    val formattedRoomCode: String
        get() = if (roomCode.length == 6) "${roomCode.substring(0, 3)} ${roomCode.substring(3)}" else roomCode

    companion object {
        const val DEFAULT_WS_PORT = 9876
        const val DISCOVERY_UDP_PORT = 9877
    }
}

data class ViewerStats(
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 0.0,
    val bitrateMbps: Double = 0.0,
    val rttMs: Double = -1.0,
    val packetLossPercent: Double = 0.0,
    val codecName: String = "-",
    val iceConnectionType: String = "连接中",
    val jitterBufferMs: Double = -1.0,
    val decodeTimeMs: Double = -1.0,
    val networkWarning: String? = null
) {
    val resolutionText: String
        get() = if (width > 0 && height > 0) "${width}×${height}" else "-"

    val shortSummary: String
        get() {
            val res = if (width > 0 && height > 0) "${minOf(width, height)}p" else "--"
            val fpsStr = if (fps > 0.5) "${fps.toInt()}fps" else "--"
            val mbpsStr = if (bitrateMbps > 0.01) String.format("%.1fM", bitrateMbps) else "--"
            val rttStr = if (rttMs >= 0.0) "${rttMs.toInt()}ms" else "--"
            val lossStr = if (packetLossPercent > 0.05) String.format(" · 丢包%.1f%%", packetLossPercent) else ""
            return "$res $fpsStr · $mbpsStr · $rttStr$lossStr"
        }
}

data class ViewerState(
    val sessionId: Long = 0L,
    val connectionMode: ConnectionMode = ConnectionMode.PUBLIC_ROOM,
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val isReconnecting: Boolean = false,
    val hasFirstFrame: Boolean = false,
    val showFloatingHud: Boolean = true,
    val roomCode: String = "",
    val targetAddress: String = "",
    val statusText: String = "等待连接发送端",
    val errorMessage: String? = null,
    val diagnosticDetail: String? = null,
    val localSupportsH265Decode: Boolean = false,
    val discoveredPeers: List<DiscoveredPeer> = emptyList(),
    val stats: ViewerStats = ViewerStats(),
    val scaleMode: DisplayScaleMode = DisplayScaleMode.FIT,
    val orientationLock: OrientationLockMode = OrientationLockMode.AUTO,
    val gameVolumePercent: Int = 100,
    val micVolumePercent: Int = 100,
    val senderInternalAudioActive: Boolean? = null,
    val senderMicActive: Boolean? = null
)
