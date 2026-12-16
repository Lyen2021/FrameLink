package com.framelink.app.model

enum class TargetReceiverType(val wireValue: String, val label: String) {
    ANDROID("android", "安卓接收端"),
    WEB("web", "网页接收端");

    companion object {
        fun fromWire(raw: String?): TargetReceiverType? {
            return when (raw?.trim()?.lowercase()) {
                "android" -> ANDROID
                "web" -> WEB
                else -> null
            }
        }
    }
}

enum class ConnectionMode(val label: String) {
    PUBLIC_ROOM("公网房间号"),
    LAN_DIRECT("局域网直连")
}

enum class VideoCodecPreference(val label: String, val defaultBitrateMbps: Int) {
    H264("H.264", 8),
    H265("H.265", 6)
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
    val targetReceiver: TargetReceiverType = TargetReceiverType.ANDROID,
    val connectionMode: ConnectionMode = ConnectionMode.PUBLIC_ROOM,
    val resolution: ResolutionPreset = ResolutionPreset.P1080,
    val fps: FpsPreset = FpsPreset.FPS_60,
    val codec: VideoCodecPreference = VideoCodecPreference.H264,
    val bitrateMbps: Int = DEFAULT_H264_BITRATE_MBPS,
    val captureInternalAudio: Boolean = true,
    val captureMicrophone: Boolean = false
) {
    val effectiveCodec: VideoCodecPreference
        get() = if (targetReceiver == TargetReceiverType.WEB) VideoCodecPreference.H264 else codec

    val effectiveConnectionMode: ConnectionMode
        get() = if (targetReceiver == TargetReceiverType.WEB) ConnectionMode.PUBLIC_ROOM else connectionMode

    val disableBFramesLowLatency: Boolean
        get() = targetReceiver == TargetReceiverType.WEB

    val forceStartBitrate8000Kbps: Boolean
        get() = targetReceiver == TargetReceiverType.WEB

    companion object {
        const val DEFAULT_H264_BITRATE_MBPS = 8
        const val DEFAULT_H265_BITRATE_MBPS = 6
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
