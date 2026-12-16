package com.framelink.app.service

import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.FpsPreset
import com.framelink.app.model.ResolutionPreset
import com.framelink.app.model.SenderState
import com.framelink.app.model.StreamConfig
import com.framelink.app.model.TargetReceiverType
import com.framelink.app.model.VideoCodecPreference
import com.framelink.app.signaling.NetworkUtils
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.webrtc.VideoCodecCapability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Shared state hub between ScreenShareService and SenderScreen UI.
 */
object ScreenShareController {

    private val _state = MutableStateFlow(
        SenderState(
            roomCode = RoomTopicBuilder.generateRoomCode(),
            lanIp = NetworkUtils.findLocalLanIpv4()
        )
    )
    val state: StateFlow<SenderState> = _state.asStateFlow()

    @Volatile
    private var liveBitrateListener: ((Int) -> Unit)? = null
    @Volatile
    private var liveMicrophoneListener: ((Boolean) -> Unit)? = null

    fun refreshLocalEnvironment() {
        val ip = NetworkUtils.findLocalLanIpv4()
        val h265Encode = VideoCodecCapability.supportsHardwareH265Encode()
        _state.update { current ->
            val safeCodec = if (!h265Encode && current.config.codec == VideoCodecPreference.H265) {
                VideoCodecPreference.H264
            } else {
                current.config.codec
            }
            val nextConfig = current.config.copy(codec = safeCodec)
            current.copy(
                lanIp = ip,
                localSupportsH265Encode = h265Encode,
                config = nextConfig,
                activeCodecLabel = nextConfig.effectiveCodec.label
            )
        }
    }

    fun updateTargetReceiver(target: TargetReceiverType) {
        _state.update { current ->
            if (current.isSharing || current.isStarting) return@update current
            val nextConfig = if (target == TargetReceiverType.WEB) {
                current.config.copy(
                    targetReceiver = TargetReceiverType.WEB,
                    connectionMode = ConnectionMode.PUBLIC_ROOM,
                    codec = VideoCodecPreference.H264,
                    bitrateMbps = maxOf(StreamConfig.DEFAULT_H264_BITRATE_MBPS, current.config.bitrateMbps)
                )
            } else {
                current.config.copy(targetReceiver = TargetReceiverType.ANDROID)
            }
            current.copy(
                config = nextConfig,
                activeCodecLabel = nextConfig.effectiveCodec.label,
                codecFallbackNotice = null,
                receiverMismatchNotice = null,
                errorMessage = null
            )
        }
    }

    fun updateConnectionMode(mode: ConnectionMode) {
        _state.update { current ->
            if (current.isSharing || current.isStarting) return@update current
            if (current.config.targetReceiver == TargetReceiverType.WEB) return@update current
            current.copy(
                config = current.config.copy(connectionMode = mode),
                errorMessage = null
            )
        }
    }

    fun regenerateRoomCode() {
        _state.update { current ->
            if (current.isSharing) current
            else current.copy(roomCode = RoomTopicBuilder.generateRoomCode())
        }
    }

    fun updateResolution(preset: ResolutionPreset) {
        _state.update { current ->
            if (current.isSharing) current
            else current.copy(config = current.config.copy(resolution = preset))
        }
    }

    fun updateFps(preset: FpsPreset) {
        _state.update { current ->
            if (current.isSharing) current
            else current.copy(config = current.config.copy(fps = preset))
        }
    }

    fun updateCodec(codec: VideoCodecPreference) {
        _state.update { current ->
            if (current.isSharing || current.isStarting) return@update current
            if (current.config.targetReceiver == TargetReceiverType.WEB) return@update current
            if (codec == VideoCodecPreference.H265 && !current.localSupportsH265Encode) {
                return@update current.copy(
                    codecFallbackNotice = "本机不支持硬件 H.265 编码，已保持 H.264"
                )
            }
            current.copy(
                config = current.config.copy(
                    codec = codec,
                    bitrateMbps = codec.defaultBitrateMbps
                ),
                activeCodecLabel = codec.label,
                codecFallbackNotice = null
            )
        }
    }

    fun updateCaptureInternalAudio(enabled: Boolean) {
        _state.update { current ->
            if (current.isSharing) current
            else current.copy(config = current.config.copy(captureInternalAudio = enabled))
        }
    }

    fun updateCaptureMicrophone(enabled: Boolean) {
        _state.update { current ->
            current.copy(config = current.config.copy(captureMicrophone = enabled))
        }
        liveMicrophoneListener?.invoke(enabled)
    }

    fun updateBitrate(bitrateMbps: Int) {
        _state.update { current ->
            current.copy(config = current.config.copy(bitrateMbps = bitrateMbps))
        }
        liveBitrateListener?.invoke(bitrateMbps)
    }

    fun clearError() {
        _state.update {
            it.copy(
                errorMessage = null,
                codecFallbackNotice = null,
                receiverMismatchNotice = null
            )
        }
    }

    internal fun attachLiveBitrateListener(listener: ((Int) -> Unit)?) {
        liveBitrateListener = listener
    }

    internal fun attachLiveMicrophoneListener(listener: ((Boolean) -> Unit)?) {
        liveMicrophoneListener = listener
    }

    internal fun updateState(transform: (SenderState) -> SenderState) {
        _state.update(transform)
    }

    internal fun resetStopped(error: String? = null) {
        liveBitrateListener = null
        liveMicrophoneListener = null
        val ip = NetworkUtils.findLocalLanIpv4()
        _state.update { current ->
            current.copy(
                isSharing = false,
                isStarting = false,
                signalingReady = false,
                lanIp = ip,
                viewerConnected = false,
                p2pConnected = false,
                statusText = if (error == null) "未开始共享" else "共享已停止",
                activeResolution = "",
                activeCodecLabel = current.config.effectiveCodec.label,
                codecFallbackNotice = null,
                receiverMismatchNotice = null,
                thermalWarning = null,
                audioWarning = null,
                singleAppWarning = null,
                errorMessage = error
            )
        }
    }
}
