package com.framelink.app.model

enum class ConnectionMode(val label: String) {
    PUBLIC_ROOM("公网房间号"),
    LAN_DIRECT("局域网直连")
}

enum class VideoCodecPreference(val label: String, val defaultBitrateMbps: Int) {
    H265("H.265", 6),
    H264("H.264", 8)
}

enum class ResolutionPreset(val shortEdge: Int, val label: String) {
    P1080(1080, "1080p"),
    P720(720, "720p")
}

enum class FpsPreset(val fps: Int, val label: String) {
    FPS_60(60, "60 fps"),
    FPS_30(30, "30 fps")
}

data class StreamConfig(
    val connectionMode: ConnectionMode = ConnectionMode.PUBLIC_ROOM,
    val resolution: ResolutionPreset = ResolutionPreset.P1080,
    val fps: FpsPreset = FpsPreset.FPS_60,
    val codec: VideoCodecPreference = VideoCodecPreference.H265,
    val bitrateMbps: Int = DEFAULT_H265_BITRATE_MBPS,
    val captureInternalAudio: Boolean = true,
    val captureMicrophone: Boolean = false
) {
    companion object {
        const val DEFAULT_H265_BITRATE_MBPS = 6
        const val DEFAULT_H264_BITRATE_MBPS = 8
        val BITRATE_OPTIONS_MBPS = listOf(6, 8, 10, 12)
    }
}

enum class DisplayScaleMode(val label: String) {
    FIT("完整显示"),
    FILL("撑满裁切")
}

enum class OrientationLockMode(val label: String) {
    AUTO("自动旋转"),
    LANDSCAPE("锁定横屏"),
    PORTRAIT("锁定竖屏")
}
