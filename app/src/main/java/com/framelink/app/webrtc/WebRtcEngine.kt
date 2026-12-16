package com.framelink.app.webrtc

import android.content.Context
import android.media.AudioAttributes
import android.media.projection.MediaProjection
import android.os.Build
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogSanitizer
import com.framelink.app.model.StreamConfig
import com.framelink.app.model.TargetReceiverType
import com.framelink.app.model.VideoCodecPreference
import com.framelink.app.model.ViewerStats
import com.framelink.app.signaling.ReceiverCheckResult
import com.framelink.app.signaling.ReceiverNegotiator
import com.framelink.app.signaling.SignalingMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.LowLatencyH264EncoderFactory
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

object WebRtcRuntime {
    private val initialized = AtomicBoolean(false)

    fun ensureInitialized(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            val options = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
            PeerConnectionFactory.initialize(options)
        }
    }
}

/**
 * Hardware encoder factory for Android-to-Android sessions supporting both H.264 High Profile
 * and H.265 (HEVC), falling back to software only if a hardware encoder is unavailable.
 */
private class HardwarePreferredVideoEncoderFactory(
    eglContext: EglBase.Context
) : VideoEncoderFactory {
    private val hardwareFactory = HardwareVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8Encoder = */ false,
        /* enableH264HighProfile = */ true
    )
    private val fallbackFactory = DefaultVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8Encoder = */ false,
        /* enableH264HighProfile = */ true
    )

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        return hardwareFactory.createEncoder(info) ?: fallbackFactory.createEncoder(info)
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val hw = hardwareFactory.supportedCodecs
        return if (hw.isNotEmpty()) hw else fallbackFactory.supportedCodecs
    }
}

class SenderWebRtcSession(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val initialConfig: StreamConfig,
    private val roomCode: String = "",
    private val iceServers: List<PeerConnection.IceServer> = emptyList(),
    private val onSendSignaling: (SignalingMessage) -> Unit,
    private val onConnectionStateChanged: (PeerConnection.IceConnectionState) -> Unit,
    private val onResolutionChanged: (CaptureSize) -> Unit,
    private val onActiveCodecChanged: (codecLabel: String, fallbackNotice: String?) -> Unit,
    private val onAudioWarning: (String?) -> Unit,
    private val onSingleAppWarning: (String?) -> Unit,
    private val onReceiverMismatch: (String?) -> Unit = {},
    private val onProjectionStopped: () -> Unit
) {
    private val disposed = AtomicBoolean(false)
    private val iceLock = Any()
    private val pendingRemoteIce = ArrayList<IceCandidate>()
    private var remoteDescriptionSet = false

    private var currentBitrateMbps = initialConfig.bitrateMbps
    @Volatile
    private var currentMicEnabled = initialConfig.captureMicrophone
    @Volatile
    private var negotiatedCodec: VideoCodecPreference = initialConfig.effectiveCodec

    private val eglBase: EglBase
    private val audioCapturer: InternalAudioCapturer
    private val audioDeviceModule: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val surfaceTextureHelper: SurfaceTextureHelper
    private val videoSource: VideoSource
    private val screenCapturer: FrameLinkScreenCapturer
    private val videoTrack: VideoTrack
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var peerConnection: PeerConnection? = null
    @Volatile
    private var videoSender: RtpSender? = null
    @Volatile
    private var controlChannel: DataChannel? = null

    private val senderStatsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var senderStatsJob: Job? = null
    private var prevSenderBytesSent = 0L
    private var prevSenderTimestampUs = 0.0

    private val iceRestartLock = Any()
    private val iceRestartPolicy = IceRestartPolicy()
    private var iceRestartJob: Job? = null
    private var iceRecoveryTimeoutJob: Job? = null

    init {
        WebRtcRuntime.ensureInitialized(context)
        eglBase = EglBase.create()

        audioCapturer = InternalAudioCapturer(onAudioWarning = onAudioWarning)

        // Build JavaAudioDeviceModule in 48kHz stereo recordingless mode (zero WebRTC mic capture)
        audioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext)
            .setInputSampleRate(InternalAudioCapturer.SAMPLE_RATE)
            .setOutputSampleRate(InternalAudioCapturer.SAMPLE_RATE)
            .setUseStereoInput(true)
            .setUseStereoOutput(true)
            .setUseLowLatency(true)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setAudioBufferCallback(audioCapturer)
            .createAudioDeviceModule()
        audioDeviceModule.setAudioRecordEnabled(false)

        val encoderFactory: VideoEncoderFactory = if (initialConfig.disableBFramesLowLatency) {
            LowLatencyH264EncoderFactory(eglBase.eglBaseContext)
        } else {
            HardwarePreferredVideoEncoderFactory(eglBase.eglBaseContext)
        }

        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        surfaceTextureHelper = SurfaceTextureHelper.create("FrameLinkCaptureThread", eglBase.eglBaseContext)
        videoSource = factory.createVideoSource(false)
        screenCapturer = FrameLinkScreenCapturer(
            mediaProjection = mediaProjection,
            targetShortEdge = initialConfig.resolution.shortEdge,
            onResolutionChanged = { size ->
                if (!disposed.get()) {
                    videoSource.adaptOutputFormat(size.width, size.height, initialConfig.fps.fps)
                    onResolutionChanged(size)
                }
            },
            onSingleAppWarning = onSingleAppWarning,
            onProjectionStopped = onProjectionStopped
        )
        screenCapturer.initialize(surfaceTextureHelper, context.applicationContext, videoSource.capturerObserver)
        screenCapturer.startCapture(
            initialConfig.resolution.shortEdge,
            initialConfig.resolution.shortEdge,
            initialConfig.fps.fps
        )
        videoTrack = factory.createVideoTrack("framelink_video", videoSource)
        videoTrack.setEnabled(true)

        audioCapturer.start(
            mediaProjection = mediaProjection,
            enableInternalCapture = initialConfig.captureInternalAudio,
            enableMicrophone = initialConfig.captureMicrophone
        )
        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "false"))
        }
        audioSource = factory.createAudioSource(audioConstraints)
        audioTrack = factory.createAudioTrack("framelink_audio", audioSource).apply {
            setEnabled(initialConfig.captureInternalAudio || initialConfig.captureMicrophone)
        }
    }

    fun startPeerSession(viewerSupportsH265: Boolean = false) {
        if (disposed.get()) return
        closePeerConnectionOnly()

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        }

        val pc = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (!disposed.get()) {
                    FrameLinkLog.d(FrameLinkLog.TAG_ICE) {
                        "发送端本地 ICE: ${LogSanitizer.summarizeIceCandidate(candidate.sdp)}"
                    }
                    onSendSignaling(
                        SignalingMessage.ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
                    )
                }
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
                if (!disposed.get()) {
                    when (newState) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            cancelSenderIceRecoveryJobs()
                            val recoveredMs = synchronized(iceRestartLock) {
                                iceRestartPolicy.onConnected(System.currentTimeMillis())
                            }
                            if (recoveredMs != null) {
                                FrameLinkLog.i(FrameLinkLog.TAG_ICE) {
                                    "发送端 ICE restart 自动恢复成功（耗时 ${recoveredMs}ms）"
                                }
                            }
                            applyVideoBitrateParameters(currentBitrateMbps)
                            onConnectionStateChanged(newState)
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.FAILED -> {
                            val now = System.currentTimeMillis()
                            val eligible = synchronized(iceRestartLock) {
                                iceRestartPolicy.beginRecoveryIfEligible(now)
                            }
                            if (eligible) {
                                peerConnection?.let { activePc ->
                                    scheduleSenderIceRecovery(activePc, newState)
                                }
                                onConnectionStateChanged(PeerConnection.IceConnectionState.DISCONNECTED)
                            } else {
                                onConnectionStateChanged(newState)
                            }
                        }
                        else -> onConnectionStateChanged(newState)
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                FrameLinkLog.d(FrameLinkLog.TAG_ICE) { "发送端 ICE 收集状态: $state" }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(dc: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
        }) ?: return

        peerConnection = pc

        val videoTransceiver = pc.addTransceiver(
            videoTrack,
            RtpTransceiver.RtpTransceiverInit(
                RtpTransceiver.RtpTransceiverDirection.SEND_ONLY,
                listOf("framelink_stream")
            )
        )
        videoSender = videoTransceiver?.sender

        if (initialConfig.targetReceiver == TargetReceiverType.WEB) {
            // Web receiver: strictly force H.264 Constrained Baseline (zero B-frames) + 8000k start bitrate
            negotiatedCodec = VideoCodecPreference.H264
            configureH264OnlyCodecPreferences(videoTransceiver)
            onActiveCodecChanged("H.264", null)
        } else {
            // Android receiver: freely negotiate H.264 or H.265 based on sender choice & hardware capabilities
            val wantH265 = initialConfig.codec == VideoCodecPreference.H265
            val useH265 = configureAndroidVideoCodecPreferences(
                transceiver = videoTransceiver,
                wantH265 = wantH265,
                viewerSupportsH265 = viewerSupportsH265
            )
            negotiatedCodec = if (useH265) VideoCodecPreference.H265 else VideoCodecPreference.H264
            if (wantH265 && !useH265) {
                val notice = if (!viewerSupportsH265) {
                    "安卓观看端不支持硬件 H.265 解码，已自动平滑回退至 H.264"
                } else {
                    "本机暂不支持 WebRTC 硬件 H.265 编码，已自动回退至 H.264"
                }
                onActiveCodecChanged("H.264", notice)
            } else {
                onActiveCodecChanged(negotiatedCodec.label, null)
            }
        }

        audioTrack?.let { track ->
            pc.addTransceiver(
                track,
                RtpTransceiver.RtpTransceiverInit(
                    RtpTransceiver.RtpTransceiverDirection.SEND_ONLY,
                    listOf("framelink_stream")
                )
            )
        }

        // Open P2P control DataChannel for real-time viewer audio mix gains & mic state sync
        val dcInit = DataChannel.Init().apply { ordered = true }
        val dc = pc.createDataChannel(ControlChannelMessage.CHANNEL_LABEL, dcInit)
        controlChannel = dc
        dc?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() {
                if (!disposed.get() && dc.state() == DataChannel.State.OPEN) {
                    FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "发送端控制通道已打开 (${dc.label()})" }
                    sendAudioStateToViewer()
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (disposed.get() || buffer.binary) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val msg = ControlChannelMessage.decode(String(bytes, Charsets.UTF_8)) ?: return
                if (msg.type == ControlChannelMessage.TYPE_AUDIO_GAIN) {
                    val gamePct = msg.gameVolumePercent ?: PcmAudioMixer.DEFAULT_VOLUME_PERCENT
                    val micPct = msg.micVolumePercent ?: PcmAudioMixer.DEFAULT_VOLUME_PERCENT
                    audioCapturer.setMixVolumes(gamePct, micPct)
                }
            }
        })

        applyVideoBitrateParameters(currentBitrateMbps)
        startSenderStatsPolling(pc)

        val offerConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        }

        pc.createOffer(object : SimpleSdpObserver("sender_createOffer") {
            override fun onCreateSuccess(desc: SessionDescription) {
                if (disposed.get()) return
                val tunedSdp = SdpUtils.tuneSdpForGaming(
                    sdp = desc.description,
                    targetBitrateMbps = currentBitrateMbps,
                    stereoAudio = initialConfig.captureInternalAudio || initialConfig.captureMicrophone,
                    forceStartBitrate8000 = initialConfig.forceStartBitrate8000Kbps
                )
                val tunedDesc = SessionDescription(desc.type, tunedSdp)
                pc.setLocalDescription(object : SimpleSdpObserver("sender_setLocalDesc") {
                    override fun onSetSuccess() {
                        if (!disposed.get()) {
                            onSendSignaling(
                                SignalingMessage.offer(
                                    sdp = tunedSdp,
                                    codec = negotiatedCodec.name,
                                    targetReceiver = initialConfig.targetReceiver.wireValue
                                )
                            )
                        }
                    }
                }, tunedDesc)
            }
        }, offerConstraints)
    }

    private fun configureAndroidVideoCodecPreferences(
        transceiver: RtpTransceiver?,
        wantH265: Boolean,
        viewerSupportsH265: Boolean
    ): Boolean {
        if (transceiver == null) return false
        return runCatching {
            val capabilities = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)
            val codecs = capabilities?.codecs ?: return false

            val h265 = codecs.filter {
                it.mimeType.equals("video/H265", ignoreCase = true) ||
                    it.mimeType.equals("video/HEVC", ignoreCase = true)
            }
            val h264High = codecs.filter {
                it.mimeType.equals("video/H264", ignoreCase = true) &&
                    it.parameters["profile-level-id"]?.startsWith("640c", ignoreCase = true) == true
            }
            val h264Other = codecs.filter {
                it.mimeType.equals("video/H264", ignoreCase = true) && it !in h264High
            }
            val rtx = codecs.filter { it.mimeType.equals("video/rtx", ignoreCase = true) }
            val others = codecs.filter {
                it !in h265 && it !in h264High && it !in h264Other && it !in rtx
            }

            val canUseH265 = wantH265 && viewerSupportsH265 &&
                VideoCodecCapability.supportsHardwareH265Encode() && h265.isNotEmpty()

            val ordered = if (canUseH265) {
                h265 + h264High + h264Other + rtx + others
            } else {
                h264High + h264Other + rtx + others + h265
            }
            if (ordered.isNotEmpty()) {
                transceiver.setCodecPreferences(ordered)
            }
            canUseH265
        }.getOrDefault(false)
    }

    private fun configureH264OnlyCodecPreferences(transceiver: RtpTransceiver?) {
        if (transceiver == null) return
        runCatching {
            val capabilities = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)
            val codecs = capabilities?.codecs ?: return

            val h264Baseline = codecs.filter {
                it.mimeType.equals("video/H264", ignoreCase = true) &&
                    it.parameters["profile-level-id"]?.startsWith("42e0", ignoreCase = true) == true
            }
            val h264Other = codecs.filter {
                it.mimeType.equals("video/H264", ignoreCase = true) && it !in h264Baseline
            }
            val rtx = codecs.filter { it.mimeType.equals("video/rtx", ignoreCase = true) }

            val h264Only = h264Baseline + h264Other + rtx
            if (h264Only.isNotEmpty()) {
                transceiver.setCodecPreferences(h264Only)
            }
        }
    }

    fun updateBitrate(bitrateMbps: Int) {
        currentBitrateMbps = bitrateMbps
        applyVideoBitrateParameters(bitrateMbps)
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        if (disposed.get()) return
        currentMicEnabled = enabled
        FrameLinkLog.i(FrameLinkLog.TAG_AUDIO) { "发送端麦克风开关切换: enabled=$enabled" }
        audioCapturer.setMicrophoneEnabled(enabled)
        audioTrack?.setEnabled(initialConfig.captureInternalAudio || enabled)
        sendAudioStateToViewer()
    }

    private fun sendAudioStateToViewer() {
        val dc = controlChannel ?: return
        if (disposed.get() || dc.state() != DataChannel.State.OPEN) return
        val json = ControlChannelMessage.encode(
            ControlChannelMessage.audioState(
                internalAudioActive = initialConfig.captureInternalAudio,
                micActive = currentMicEnabled
            )
        )
        val buf = DataChannel.Buffer(ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8)), false)
        runCatching { dc.send(buf) }
    }

    private fun applyVideoBitrateParameters(bitrateMbps: Int) {
        val pc = peerConnection ?: return
        val sender = videoSender ?: return
        if (disposed.get()) return

        val maxBps = bitrateMbps * 1_000_000
        val minBps = maxOf(1_500_000, bitrateMbps * 500_000)
        val startBps = if (initialConfig.forceStartBitrate8000Kbps) {
            maxOf(8_000_000, maxBps)
        } else {
            maxOf(2_000_000, bitrateMbps * 850_000)
        }

        runCatching {
            val params = sender.parameters
            params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            if (params.encodings.isNotEmpty()) {
                for (encoding in params.encodings) {
                    encoding.maxBitrateBps = maxBps
                    encoding.minBitrateBps = minBps
                    encoding.maxFramerate = initialConfig.fps.fps
                    encoding.scaleResolutionDownBy = 1.0
                    encoding.numTemporalLayers = 1
                }
            }
            sender.parameters = params
        }

        runCatching {
            pc.setBitrate(minBps, startBps, maxOf(maxBps, 15_000_000))
        }
    }

    fun handleSignalingMessage(message: SignalingMessage) {
        if (disposed.get()) return
        when (message.type) {
            SignalingMessage.TYPE_JOIN -> {
                val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val viewerSupportsH265 = message.supportsH265 == true
                val check = ReceiverNegotiator.evaluateJoin(
                    config = initialConfig,
                    viewerClientTypeRaw = message.clientType,
                    viewerSupportsH265 = viewerSupportsH265,
                    senderSupportsH265 = VideoCodecCapability.supportsHardwareH265Encode()
                )
                when (check) {
                    is ReceiverCheckResult.Mismatched -> {
                        FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                            "接收端类型不匹配: senderTarget=${initialConfig.targetReceiver.wireValue} viewerClient=${message.clientType ?: "android"}"
                        }
                        onReceiverMismatch(check.senderWarningMessage)
                        onSendSignaling(
                            SignalingMessage.error(
                                reason = check.viewerErrorMessage,
                                errorCode = SignalingMessage.ERROR_RECEIVER_MISMATCH,
                                targetReceiver = initialConfig.targetReceiver.wireValue,
                                codec = initialConfig.effectiveCodec.name
                            )
                        )
                    }
                    is ReceiverCheckResult.Matched -> {
                        onReceiverMismatch(null)
                        onSendSignaling(
                            SignalingMessage.roomAck(
                                deviceName = deviceName,
                                room = roomCode.ifBlank { null },
                                targetReceiver = initialConfig.targetReceiver.wireValue,
                                codec = check.negotiatedCodec.name
                            )
                        )
                        startPeerSession(viewerSupportsH265 = viewerSupportsH265)
                    }
                }
            }
            SignalingMessage.TYPE_ANSWER -> {
                val sdp = message.sdp ?: return
                val pc = peerConnection ?: return
                if (initialConfig.targetReceiver == TargetReceiverType.ANDROID &&
                    initialConfig.codec == VideoCodecPreference.H265 &&
                    !sdp.contains("H265/90000", ignoreCase = true)
                ) {
                    negotiatedCodec = VideoCodecPreference.H264
                    onActiveCodecChanged("H.264", "对端协商未启用 H.265，已自动使用 H.264")
                }
                val tuned = SdpUtils.tuneSdpForGaming(
                    sdp = sdp,
                    targetBitrateMbps = currentBitrateMbps,
                    stereoAudio = initialConfig.captureInternalAudio || initialConfig.captureMicrophone,
                    forceStartBitrate8000 = initialConfig.forceStartBitrate8000Kbps
                )
                pc.setRemoteDescription(object : SimpleSdpObserver("sender_setRemoteAnswer") {
                    override fun onSetSuccess() {
                        val queued: List<IceCandidate>
                        synchronized(iceLock) {
                            remoteDescriptionSet = true
                            queued = pendingRemoteIce.toList()
                            pendingRemoteIce.clear()
                        }
                        queued.forEach { pc.addIceCandidate(it) }
                        applyVideoBitrateParameters(currentBitrateMbps)
                    }
                }, SessionDescription(SessionDescription.Type.ANSWER, tuned))
            }
            SignalingMessage.TYPE_ICE -> {
                val candidateStr = message.candidate ?: return
                FrameLinkLog.d(FrameLinkLog.TAG_ICE) {
                    "发送端远端 ICE: ${LogSanitizer.summarizeIceCandidate(candidateStr)}"
                }
                val candidate = IceCandidate(
                    message.sdpMid ?: "",
                    message.sdpMLineIndex ?: 0,
                    candidateStr
                )
                val pc = peerConnection ?: return
                val shouldQueue = synchronized(iceLock) {
                    if (!remoteDescriptionSet) {
                        pendingRemoteIce.add(candidate)
                        true
                    } else {
                        false
                    }
                }
                if (!shouldQueue) {
                    pc.addIceCandidate(candidate)
                }
            }
            SignalingMessage.TYPE_ICE_RESTART -> {
                val reason = message.reason ?: "viewer_requested"
                FrameLinkLog.i(FrameLinkLog.TAG_ICE) { "发送端收到观看端 restartIce 请求: $reason" }
                triggerSenderIceRestart("viewer_requested:$reason")
            }
            SignalingMessage.TYPE_BYE -> closePeerConnectionOnly()
        }
    }

    private fun scheduleSenderIceRecovery(
        targetPc: PeerConnection,
        triggerState: PeerConnection.IceConnectionState
    ) {
        val initialDelay = if (triggerState == PeerConnection.IceConnectionState.FAILED) {
            0L
        } else {
            IceRestartPolicy.DISCONNECTED_GRACE_MS
        }

        if (iceRestartJob == null || iceRestartJob?.isActive != true) {
            iceRestartJob = senderStatsScope.launch {
                if (initialDelay > 0L) delay(initialDelay)
                if (disposed.get() || peerConnection !== targetPc) return@launch
                val cur = targetPc.iceConnectionState()
                if (cur == PeerConnection.IceConnectionState.CONNECTED ||
                    cur == PeerConnection.IceConnectionState.COMPLETED
                ) return@launch

                triggerSenderIceRestart("sender_${triggerState.name.lowercase()}")

                delay(IceRestartPolicy.RETRY_TRIGGER_DELAY_MS)
                if (disposed.get() || peerConnection !== targetPc) return@launch
                val afterFirst = targetPc.iceConnectionState()
                if (afterFirst != PeerConnection.IceConnectionState.CONNECTED &&
                    afterFirst != PeerConnection.IceConnectionState.COMPLETED
                ) {
                    triggerSenderIceRestart("sender_retry")
                }
            }
        }

        if (iceRecoveryTimeoutJob == null || iceRecoveryTimeoutJob?.isActive != true) {
            val remaining = synchronized(iceRestartLock) {
                iceRestartPolicy.remainingWindowMs(System.currentTimeMillis())
            }.coerceAtLeast(1_000L)
            iceRecoveryTimeoutJob = senderStatsScope.launch {
                delay(remaining)
                if (disposed.get() || peerConnection !== targetPc) return@launch
                val cur = targetPc.iceConnectionState()
                if (cur != PeerConnection.IceConnectionState.CONNECTED &&
                    cur != PeerConnection.IceConnectionState.COMPLETED
                ) {
                    FrameLinkLog.w(FrameLinkLog.TAG_ICE) {
                        "发送端 10 秒 ICE 自动恢复超时（当前状态 $cur）"
                    }
                    cancelSenderIceRecoveryJobs()
                    onConnectionStateChanged(PeerConnection.IceConnectionState.FAILED)
                }
            }
        }
    }

    private fun triggerSenderIceRestart(reason: String) {
        if (disposed.get()) return
        val pc = peerConnection ?: return
        val canProceed = synchronized(iceRestartLock) {
            iceRestartPolicy.tryAcquireRestartSlot(System.currentTimeMillis())
        }
        if (!canProceed) return
        val attempt = synchronized(iceRestartLock) { iceRestartPolicy.currentAttemptCount }

        FrameLinkLog.i(FrameLinkLog.TAG_ICE) {
            "发送端触发 restartIce()（第 $attempt 次，原因=$reason）"
        }

        synchronized(iceLock) {
            remoteDescriptionSet = false
            pendingRemoteIce.clear()
        }

        runCatching { pc.restartIce() }
        val restartConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        }

        pc.createOffer(object : SimpleSdpObserver("sender_iceRestartOffer") {
            override fun onCreateSuccess(desc: SessionDescription) {
                if (disposed.get() || peerConnection !== pc) return
                val tunedSdp = SdpUtils.tuneSdpForGaming(
                    sdp = desc.description,
                    targetBitrateMbps = currentBitrateMbps,
                    stereoAudio = initialConfig.captureInternalAudio || initialConfig.captureMicrophone,
                    forceStartBitrate8000 = initialConfig.forceStartBitrate8000Kbps
                )
                val tunedDesc = SessionDescription(desc.type, tunedSdp)
                pc.setLocalDescription(object : SimpleSdpObserver("sender_setLocalRestartOffer") {
                    override fun onSetSuccess() {
                        if (!disposed.get() && peerConnection === pc) {
                            onSendSignaling(
                                SignalingMessage.offer(
                                    sdp = tunedSdp,
                                    iceRestart = true,
                                    codec = negotiatedCodec.name,
                                    targetReceiver = initialConfig.targetReceiver.wireValue
                                )
                            )
                        }
                    }
                }, tunedDesc)
            }
        }, restartConstraints)
    }

    private fun cancelSenderIceRecoveryJobs() {
        iceRestartJob?.cancel()
        iceRestartJob = null
        iceRecoveryTimeoutJob?.cancel()
        iceRecoveryTimeoutJob = null
    }

    private fun startSenderStatsPolling(pc: PeerConnection) {
        senderStatsJob?.cancel()
        prevSenderBytesSent = 0L
        prevSenderTimestampUs = 0.0
        senderStatsJob = senderStatsScope.launch {
            while (isActive && !disposed.get()) {
                delay(1000)
                if (!FrameLinkLog.enabled) continue
                if (peerConnection !== pc) break
                pc.getStats { report ->
                    if (!disposed.get() && FrameLinkLog.enabled) {
                        logSenderStatsReport(report)
                    }
                }
            }
        }
    }

    private fun logSenderStatsReport(report: RTCStatsReport) {
        val statsMap = report.statsMap
        val videoOut = statsMap.values.firstOrNull {
            it.type == "outbound-rtp" && (it.members["kind"] == "video" || it.members["mediaType"] == "video")
        } ?: return

        val tsUs = videoOut.timestampUs
        val bytesSent = (videoOut.members["bytesSent"] as? Number)?.toLong() ?: 0L
        var mbps = 0.0
        if (prevSenderTimestampUs > 0.0 && tsUs > prevSenderTimestampUs) {
            val dtSec = (tsUs - prevSenderTimestampUs) / 1_000_000.0
            if (dtSec > 0.05) {
                val delta = (bytesSent - prevSenderBytesSent).coerceAtLeast(0L)
                mbps = (delta * 8.0) / (dtSec * 1_000_000.0)
            }
        }
        prevSenderBytesSent = bytesSent
        prevSenderTimestampUs = tsUs

        val w = (videoOut.members["frameWidth"] as? Number)?.toInt() ?: 0
        val h = (videoOut.members["frameHeight"] as? Number)?.toInt() ?: 0
        val fps = (videoOut.members["framesPerSecond"] as? Number)?.toDouble() ?: 0.0
        val lim = (videoOut.members["qualityLimitationReason"] as? String) ?: "none"

        val selectedPairId = statsMap.values
            .firstOrNull { it.type == "transport" }
            ?.members?.get("selectedCandidatePairId") as? String
        val activePair = selectedPairId?.let { statsMap[it] }
            ?: statsMap.values.firstOrNull {
                it.type == "candidate-pair" && (it.members["nominated"] == true || it.members["state"] == "succeeded")
            }
        val rttSec = (activePair?.members?.get("currentRoundTripTime") as? Number)?.toDouble() ?: -1.0
        val rttStr = if (rttSec >= 0.0) String.format("%.1fms", rttSec * 1000.0) else "-"

        val localCand = (activePair?.members?.get("localCandidateId") as? String)?.let { statsMap[it] }
        val remoteCand = (activePair?.members?.get("remoteCandidateId") as? String)?.let { statsMap[it] }
        val path = StatsCalculator.classifyIceType(
            localIp = (localCand?.members?.get("address") ?: localCand?.members?.get("ip")) as? String ?: "",
            remoteIp = (remoteCand?.members?.get("address") ?: remoteCand?.members?.get("ip")) as? String ?: "",
            localType = localCand?.members?.get("candidateType") as? String ?: "",
            remoteType = remoteCand?.members?.get("candidateType") as? String ?: "",
            iceFailed = false
        )

        FrameLinkLog.i(FrameLinkLog.TAG_STATS) {
            "TX ${w}x${h} ${String.format("%.1f", fps)}fps ${String.format("%.2f", mbps)}Mbps rtt=$rttStr lim=$lim path=$path"
        }
    }

    fun closePeerConnectionOnly() {
        cancelSenderIceRecoveryJobs()
        synchronized(iceRestartLock) {
            iceRestartPolicy.reset()
        }
        senderStatsJob?.cancel()
        senderStatsJob = null
        synchronized(iceLock) {
            remoteDescriptionSet = false
            pendingRemoteIce.clear()
        }
        val dc = controlChannel
        controlChannel = null
        runCatching { dc?.unregisterObserver() }
        runCatching { dc?.close() }
        runCatching { dc?.dispose() }
        audioCapturer.resetMixVolumes()

        videoSender = null
        val pc = peerConnection
        peerConnection = null
        runCatching { pc?.close() }
        runCatching { pc?.dispose() }
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        senderStatsJob?.cancel()
        senderStatsScope.cancel()
        runCatching { audioCapturer.stop() }
        closePeerConnectionOnly()
        runCatching { screenCapturer.stopCapture() }
        runCatching { screenCapturer.dispose() }
        runCatching { videoTrack.setEnabled(false) }
        runCatching { videoTrack.dispose() }
        runCatching { videoSource.dispose() }
        runCatching { surfaceTextureHelper.dispose() }
        runCatching { audioTrack?.setEnabled(false) }
        runCatching { audioTrack?.dispose() }
        runCatching { audioSource?.dispose() }
        runCatching { factory.dispose() }
        runCatching { audioDeviceModule.release() }
        runCatching { eglBase.release() }
    }
}

class ViewerWebRtcSession(
    private val context: Context,
    private val iceServers: List<PeerConnection.IceServer> = emptyList(),
    private val onSendSignaling: (SignalingMessage) -> Unit,
    private val onRemoteVideoTrack: (VideoTrack) -> Unit,
    private val onConnectionStateChanged: (PeerConnection.IceConnectionState) -> Unit,
    private val onStatsUpdated: (ViewerStats) -> Unit,
    private val onControlChannelReady: () -> Unit = {},
    private val onSenderAudioStateChanged: (internalAudioActive: Boolean, micActive: Boolean) -> Unit = { _, _ -> },
    private val onIceRecoveryStateChanged: (recovering: Boolean) -> Unit = {},
    private val onIceRecoveryFailed: () -> Unit = {}
) {
    private val disposed = AtomicBoolean(false)
    private val iceLock = Any()
    private val pendingRemoteIce = ArrayList<IceCandidate>()
    private var remoteDescriptionSet = false

    val eglBase: EglBase
    val sharedEglContext: EglBase.Context
    val iceAnalyzer = IceCandidateAnalyzer()

    private val audioDeviceModule: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val peerConnection: PeerConnection?

    @Volatile
    private var controlChannel: DataChannel? = null

    private val statsCalculator = StatsCalculator()
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var statsJob: Job? = null

    private val iceRestartLock = Any()
    private val iceRestartPolicy = IceRestartPolicy()
    private var iceRestartJob: Job? = null
    private var iceRecoveryTimeoutJob: Job? = null

    @Volatile
    private var currentIceState: PeerConnection.IceConnectionState = PeerConnection.IceConnectionState.NEW

    init {
        WebRtcRuntime.ensureInitialized(context)
        eglBase = EglBase.create()
        sharedEglContext = eglBase.eglBaseContext

        val mediaAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()

        audioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext)
            .setOutputSampleRate(InternalAudioCapturer.SAMPLE_RATE)
            .setUseStereoOutput(true)
            .setUseLowLatency(true)
            .setAudioAttributes(mediaAudioAttributes)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .createAudioDeviceModule()
        audioDeviceModule.setAudioRecordEnabled(false)

        val decoderFactory: VideoDecoderFactory = DefaultVideoDecoderFactory(sharedEglContext)
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(sharedEglContext, false, true))
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        }

        peerConnection = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (!disposed.get()) {
                    iceAnalyzer.recordLocal(candidate.sdp)
                    FrameLinkLog.d(FrameLinkLog.TAG_ICE) {
                        "观看端本地 ICE: ${LogSanitizer.summarizeIceCandidate(candidate.sdp)}"
                    }
                    onSendSignaling(
                        SignalingMessage.ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
                    )
                }
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                    "观看端收到媒体轨: kind=${track?.kind() ?: "-"} id=${track?.id() ?: "-"} mid=${transceiver.mid ?: "-"}"
                }
                if (track is VideoTrack && !disposed.get()) {
                    track.setEnabled(true)
                    onRemoteVideoTrack(track)
                } else if (track is AudioTrack && !disposed.get()) {
                    track.setEnabled(true)
                    track.setVolume(1.0)
                }
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
                currentIceState = newState
                if (!disposed.get()) {
                    when (newState) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            cancelViewerIceRecoveryJobs()
                            val recoveredMs = synchronized(iceRestartLock) {
                                iceRestartPolicy.onConnected(System.currentTimeMillis())
                            }
                            if (recoveredMs != null) {
                                FrameLinkLog.i(FrameLinkLog.TAG_ICE) {
                                    "观看端 ICE restart 自动恢复成功（耗时 ${recoveredMs}ms）"
                                }
                            }
                            onIceRecoveryStateChanged(false)
                            onConnectionStateChanged(newState)
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.FAILED -> {
                            val now = System.currentTimeMillis()
                            val eligible = synchronized(iceRestartLock) {
                                iceRestartPolicy.beginRecoveryIfEligible(now)
                            }
                            if (eligible) {
                                onIceRecoveryStateChanged(true)
                                scheduleViewerIceRecovery(newState)
                                onConnectionStateChanged(PeerConnection.IceConnectionState.DISCONNECTED)
                            } else {
                                onConnectionStateChanged(newState)
                            }
                        }
                        else -> onConnectionStateChanged(newState)
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                FrameLinkLog.d(FrameLinkLog.TAG_ICE) { "观看端 ICE 收集状态: $state" }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(dc: DataChannel) {
                if (disposed.get() || dc.label() != ControlChannelMessage.CHANNEL_LABEL) return
                controlChannel = dc
                dc.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) = Unit

                    override fun onStateChange() {
                        if (!disposed.get() && dc.state() == DataChannel.State.OPEN) {
                            onControlChannelReady()
                        }
                    }

                    override fun onMessage(buffer: DataChannel.Buffer) {
                        if (disposed.get() || buffer.binary) return
                        val bytes = ByteArray(buffer.data.remaining())
                        buffer.data.get(bytes)
                        val msg = ControlChannelMessage.decode(String(bytes, Charsets.UTF_8)) ?: return
                        if (msg.type == ControlChannelMessage.TYPE_AUDIO_STATE) {
                            val internalActive = msg.senderInternalAudioActive ?: true
                            val micActive = msg.senderMicActive ?: false
                            FrameLinkLog.i(FrameLinkLog.TAG_AUDIO) {
                                "观看端收到发送端音频状态: internal=$internalActive mic=$micActive"
                            }
                            onSenderAudioStateChanged(internalActive, micActive)
                        }
                    }
                })
                if (dc.state() == DataChannel.State.OPEN) {
                    onControlChannelReady()
                }
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
        })

        startStatsPolling()
    }

    fun handleSignalingMessage(message: SignalingMessage) {
        if (disposed.get()) return
        val pc = peerConnection ?: return

        when (message.type) {
            SignalingMessage.TYPE_OFFER -> {
                val sdp = message.sdp ?: return
                if (message.iceRestart == true) {
                    FrameLinkLog.i(FrameLinkLog.TAG_ICE) { "观看端收到发送端 restartIce Offer，重新协商中" }
                }
                synchronized(iceLock) {
                    remoteDescriptionSet = false
                    pendingRemoteIce.clear()
                }
                val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, sdp)
                pc.setRemoteDescription(object : SimpleSdpObserver("viewer_setRemoteOffer") {
                    override fun onSetSuccess() {
                        val queued: List<IceCandidate>
                        synchronized(iceLock) {
                            remoteDescriptionSet = true
                            queued = pendingRemoteIce.toList()
                            pendingRemoteIce.clear()
                        }
                        queued.forEach { pc.addIceCandidate(it) }

                        pc.createAnswer(object : SimpleSdpObserver("viewer_createAnswer") {
                            override fun onCreateSuccess(answerDesc: SessionDescription) {
                                if (disposed.get()) return
                                val tuned = SdpUtils.tuneSdpForGaming(
                                    sdp = answerDesc.description,
                                    targetBitrateMbps = StreamConfig.DEFAULT_H264_BITRATE_MBPS,
                                    stereoAudio = true
                                )
                                val tunedDesc = SessionDescription(answerDesc.type, tuned)
                                pc.setLocalDescription(object : SimpleSdpObserver("viewer_setLocalAnswer") {
                                    override fun onSetSuccess() {
                                        if (!disposed.get()) {
                                            onSendSignaling(SignalingMessage.answer(tuned))
                                        }
                                    }
                                }, tunedDesc)
                            }
                        }, MediaConstraints())
                    }
                }, remoteDesc)
            }
            SignalingMessage.TYPE_ICE -> {
                val candidateStr = message.candidate ?: return
                iceAnalyzer.recordRemote(candidateStr)
                FrameLinkLog.d(FrameLinkLog.TAG_ICE) {
                    "观看端远端 ICE: ${LogSanitizer.summarizeIceCandidate(candidateStr)}"
                }
                val candidate = IceCandidate(
                    message.sdpMid ?: "",
                    message.sdpMLineIndex ?: 0,
                    candidateStr
                )
                val shouldQueue = synchronized(iceLock) {
                    if (!remoteDescriptionSet) {
                        pendingRemoteIce.add(candidate)
                        true
                    } else {
                        false
                    }
                }
                if (!shouldQueue) {
                    pc.addIceCandidate(candidate)
                }
            }
        }
    }

    private fun startStatsPolling() {
        statsJob = statsScope.launch {
            while (isActive && !disposed.get()) {
                delay(1000)
                val pc = peerConnection ?: continue
                pc.getStats { report ->
                    if (!disposed.get()) {
                        val raw = extractRawStats(report)
                        val failed = currentIceState == PeerConnection.IceConnectionState.FAILED ||
                            currentIceState == PeerConnection.IceConnectionState.DISCONNECTED
                        onStatsUpdated(statsCalculator.update(raw, iceFailed = failed))
                    }
                }
            }
        }
    }

    private fun extractRawStats(report: RTCStatsReport): RawStatsSnapshot {
        val statsMap = report.statsMap
        var videoInbound = statsMap.values.firstOrNull {
            it.type == "inbound-rtp" && (it.members["kind"] == "video" || it.members["mediaType"] == "video")
        }
        if (videoInbound == null) {
            videoInbound = statsMap.values.firstOrNull { it.type == "inbound-rtp" }
        }

        val codecId = videoInbound?.members?.get("codecId") as? String
        val codecMime = codecId?.let { statsMap[it]?.members?.get("mimeType") as? String }.orEmpty()

        val selectedPairId = statsMap.values
            .firstOrNull { it.type == "transport" }
            ?.members?.get("selectedCandidatePairId") as? String

        val activePair = selectedPairId?.let { statsMap[it] }
            ?: statsMap.values.firstOrNull {
                it.type == "candidate-pair" && (
                    it.members["nominated"] == true ||
                        it.members["selected"] == true ||
                        it.members["state"] == "succeeded"
                    )
            }

        val localCand = (activePair?.members?.get("localCandidateId") as? String)?.let { statsMap[it] }
        val remoteCand = (activePair?.members?.get("remoteCandidateId") as? String)?.let { statsMap[it] }

        val localIp = (localCand?.members?.get("address") ?: localCand?.members?.get("ip")) as? String ?: ""
        val remoteIp = (remoteCand?.members?.get("address") ?: remoteCand?.members?.get("ip")) as? String ?: ""
        val localType = localCand?.members?.get("candidateType") as? String ?: ""
        val remoteType = remoteCand?.members?.get("candidateType") as? String ?: ""

        return RawStatsSnapshot(
            timestampUs = videoInbound?.timestampUs ?: report.timestampUs,
            frameWidth = (videoInbound?.members?.get("frameWidth") as? Number)?.toInt() ?: 0,
            frameHeight = (videoInbound?.members?.get("frameHeight") as? Number)?.toInt() ?: 0,
            reportedFps = (videoInbound?.members?.get("framesPerSecond") as? Number)?.toDouble() ?: 0.0,
            framesDecoded = (videoInbound?.members?.get("framesDecoded") as? Number)?.toLong() ?: 0L,
            bytesReceived = (videoInbound?.members?.get("bytesReceived") as? Number)?.toLong() ?: 0L,
            packetsReceived = (videoInbound?.members?.get("packetsReceived") as? Number)?.toLong() ?: 0L,
            packetsLost = (videoInbound?.members?.get("packetsLost") as? Number)?.toLong() ?: 0L,
            codecMimeType = codecMime,
            currentRoundTripTimeSec = (activePair?.members?.get("currentRoundTripTime") as? Number)?.toDouble() ?: -1.0,
            localCandidateIp = localIp,
            remoteCandidateIp = remoteIp,
            localCandidateType = localType,
            remoteCandidateType = remoteType,
            jitterBufferDelaySec = (videoInbound?.members?.get("jitterBufferDelay") as? Number)?.toDouble() ?: 0.0,
            jitterBufferEmittedCount = (videoInbound?.members?.get("jitterBufferEmittedCount") as? Number)?.toLong() ?: 0L,
            totalDecodeTimeSec = (videoInbound?.members?.get("totalDecodeTime") as? Number)?.toDouble() ?: 0.0
        )
    }

    fun sendAudioGain(gameVolumePercent: Int, micVolumePercent: Int): Boolean {
        val dc = controlChannel ?: return false
        if (disposed.get() || dc.state() != DataChannel.State.OPEN) return false
        val json = ControlChannelMessage.encode(
            ControlChannelMessage.audioGain(gameVolumePercent, micVolumePercent)
        )
        val buf = DataChannel.Buffer(ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8)), false)
        return runCatching { dc.send(buf) }.getOrDefault(false)
    }

    private fun scheduleViewerIceRecovery(triggerState: PeerConnection.IceConnectionState) {
        val pc = peerConnection ?: return
        val initialDelay = if (triggerState == PeerConnection.IceConnectionState.FAILED) {
            0L
        } else {
            IceRestartPolicy.DISCONNECTED_GRACE_MS
        }

        if (iceRestartJob == null || iceRestartJob?.isActive != true) {
            iceRestartJob = statsScope.launch {
                if (initialDelay > 0L) delay(initialDelay)
                if (disposed.get()) return@launch
                if (currentIceState == PeerConnection.IceConnectionState.CONNECTED ||
                    currentIceState == PeerConnection.IceConnectionState.COMPLETED
                ) return@launch

                requestViewerIceRestart(pc, "viewer_${triggerState.name.lowercase()}")

                delay(IceRestartPolicy.RETRY_TRIGGER_DELAY_MS)
                if (disposed.get()) return@launch
                if (currentIceState != PeerConnection.IceConnectionState.CONNECTED &&
                    currentIceState != PeerConnection.IceConnectionState.COMPLETED
                ) {
                    requestViewerIceRestart(pc, "viewer_retry")
                }
            }
        }

        if (iceRecoveryTimeoutJob == null || iceRecoveryTimeoutJob?.isActive != true) {
            val remaining = synchronized(iceRestartLock) {
                iceRestartPolicy.remainingWindowMs(System.currentTimeMillis())
            }.coerceAtLeast(1_000L)
            iceRecoveryTimeoutJob = statsScope.launch {
                delay(remaining)
                if (disposed.get()) return@launch
                if (currentIceState != PeerConnection.IceConnectionState.CONNECTED &&
                    currentIceState != PeerConnection.IceConnectionState.COMPLETED
                ) {
                    FrameLinkLog.w(FrameLinkLog.TAG_ICE) {
                        "观看端 10 秒 ICE 自动恢复超时（当前状态 $currentIceState）"
                    }
                    cancelViewerIceRecoveryJobs()
                    onIceRecoveryStateChanged(false)
                    onIceRecoveryFailed()
                }
            }
        }
    }

    private fun requestViewerIceRestart(pc: PeerConnection, reason: String) {
        if (disposed.get()) return
        val canProceed = synchronized(iceRestartLock) {
            iceRestartPolicy.tryAcquireRestartSlot(System.currentTimeMillis())
        }
        if (!canProceed) return
        val attempt = synchronized(iceRestartLock) { iceRestartPolicy.currentAttemptCount }
        FrameLinkLog.i(FrameLinkLog.TAG_ICE) {
            "观看端触发 restartIce() 并请求房主重协商（第 $attempt 次，原因=$reason）"
        }
        runCatching { pc.restartIce() }
        onSendSignaling(SignalingMessage.iceRestart(reason))
    }

    private fun cancelViewerIceRecoveryJobs() {
        iceRestartJob?.cancel()
        iceRestartJob = null
        iceRecoveryTimeoutJob?.cancel()
        iceRecoveryTimeoutJob = null
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        cancelViewerIceRecoveryJobs()
        synchronized(iceRestartLock) {
            iceRestartPolicy.reset()
        }
        statsJob?.cancel()
        statsScope.cancel()
        statsCalculator.reset()
        iceAnalyzer.reset()
        val dc = controlChannel
        controlChannel = null
        runCatching { dc?.unregisterObserver() }
        runCatching { dc?.close() }
        runCatching { dc?.dispose() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        runCatching { factory.dispose() }
        runCatching { audioDeviceModule.release() }
        runCatching { eglBase.release() }
    }
}

private open class SimpleSdpObserver(private val opName: String = "sdp") : SdpObserver {
    override fun onCreateSuccess(sessionDescription: SessionDescription) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String?) {
        FrameLinkLog.e(FrameLinkLog.TAG_CONN) { "$opName onCreateFailure: ${error ?: "unknown"}" }
    }
    override fun onSetFailure(error: String?) {
        FrameLinkLog.e(FrameLinkLog.TAG_CONN) { "$opName onSetFailure: ${error ?: "unknown"}" }
    }
}
