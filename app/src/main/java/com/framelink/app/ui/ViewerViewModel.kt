package com.framelink.app.ui

import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.framelink.app.logging.BaselineMetricsCollector
import com.framelink.app.logging.BaselineRole
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogSanitizer
import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.DisplayScaleMode
import com.framelink.app.model.OrientationLockMode
import com.framelink.app.model.ViewerState
import com.framelink.app.model.ViewerStats
import com.framelink.app.model.ViewerVolumePreferences
import com.framelink.app.model.ViewerVolumeSettings
import com.framelink.app.signaling.LanDiscoveryListener
import com.framelink.app.signaling.LanGuestSignalingClient
import com.framelink.app.signaling.MqttSignalingClient
import com.framelink.app.signaling.MqttWarmConnectionPool
import com.framelink.app.signaling.NetworkUtils
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.signaling.SignalingClient
import com.framelink.app.signaling.SignalingListener
import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.webrtc.IceServersConfig
import com.framelink.app.webrtc.NetworkPowerLocks
import com.framelink.app.webrtc.PcmAudioMixer
import com.framelink.app.webrtc.VideoCodecCapability
import com.framelink.app.webrtc.ViewerWebRtcSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicLong

class ViewerViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val ROOM_RESPONSE_TIMEOUT_MS = 5_000L
        private const val ICE_PUNCH_TIMEOUT_MS = 15_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val volumePrefs = ViewerVolumePreferences(application)
    private val sessionSeq = AtomicLong(0L)
    private val initialVolumes = volumePrefs.load()
    private val _state = MutableStateFlow(
        ViewerState(
            localSupportsH265Decode = VideoCodecCapability.supportsHardwareH265Decode(),
            gameVolumePercent = initialVolumes.gameVolumePercent,
            micVolumePercent = initialVolumes.micVolumePercent
        )
    )
    val state: StateFlow<ViewerState> = _state.asStateFlow()

    /**
     * Dedicated 1Hz telemetry stream decoupled from ViewerState so periodic stats ticks
     * only recompose the small HUD capsule / open sidebar card — never ViewerFullscreenStage.
     */
    private val _statsFlow = MutableStateFlow(ViewerStats())
    val statsFlow: StateFlow<ViewerStats> = _statsFlow.asStateFlow()

    private val networkPowerLocks = NetworkPowerLocks(application, "观看端")

    private var discoveryListener: LanDiscoveryListener? = null
    private var signalingClient: SignalingClient? = null
    private var webrtcSession: ViewerWebRtcSession? = null
    private var baselineCollector: BaselineMetricsCollector? = null

    private var remoteVideoTrack: VideoTrack? = null
    private var attachedSink: VideoSink? = null

    private var roomTimeoutJob: Job? = null
    private var joinRetryJob: Job? = null
    private var iceTimeoutJob: Job? = null
    private var volumeSyncJob: Job? = null
    @Volatile
    private var lastVolumeSentMs: Long = 0L
    @Volatile
    private var receivedRoomReply = false

    val eglContext: EglBase.Context?
        get() = webrtcSession?.sharedEglContext

    fun setConnectionMode(mode: ConnectionMode) {
        _state.update {
            if (it.isConnecting || it.isConnected) it
            else it.copy(
                connectionMode = mode,
                errorMessage = null,
                diagnosticDetail = null
            )
        }
    }

    fun startDiscovery() {
        if (discoveryListener != null) return
        discoveryListener = LanDiscoveryListener { peers ->
            _state.update { it.copy(discoveredPeers = peers) }
        }.also { it.start() }
    }

    fun stopDiscovery() {
        discoveryListener?.stop()
        discoveryListener = null
    }

    fun prewarmPublicSignaling() {
        MqttWarmConnectionPool.prewarm()
    }

    fun connectByRoomCode(rawRoomCode: String) {
        val code = RoomTopicBuilder.normalizeRoomCode(rawRoomCode)
        if (!RoomTopicBuilder.isValidRoomCode(code)) {
            _state.update {
                it.copy(
                    errorMessage = "请输入 6 位数字房间号",
                    diagnosticDetail = null
                )
            }
            return
        }
        startConnection(
            mode = ConnectionMode.PUBLIC_ROOM,
            roomCode = code,
            wsUrl = null,
            displayTarget = "房间 $code"
        )
    }

    fun connectByLanAddress(rawAddress: String) {
        val wsUrl = NetworkUtils.normalizeWebSocketUrl(rawAddress)
        if (wsUrl == null) {
            _state.update {
                it.copy(
                    errorMessage = "地址格式不正确",
                    diagnosticDetail = "请输入局域网地址，例如 192.168.1.25 或 192.168.1.25:9876"
                )
            }
            return
        }
        startConnection(
            mode = ConnectionMode.LAN_DIRECT,
            roomCode = "",
            wsUrl = wsUrl,
            displayTarget = rawAddress.trim()
        )
    }

    private fun startConnection(
        mode: ConnectionMode,
        roomCode: String,
        wsUrl: String?,
        displayTarget: String
    ) {
        disconnect(resetStatus = false)
        receivedRoomReply = false

        val isPublic = mode == ConnectionMode.PUBLIC_ROOM
        val newSessionId = sessionSeq.incrementAndGet()
        val supportsH265Decode = VideoCodecCapability.supportsHardwareH265Decode()

        val collector = BaselineMetricsCollector.createForAndroid(
            context = getApplication(),
            role = BaselineRole.VIEWER,
            modeLabel = mode.name,
            targetLabel = displayTarget
        )
        baselineCollector = collector
        collector.markT0Start()
        collector.startResourceSampling()
        networkPowerLocks.acquire(withCpuWakeLock = false)
        _statsFlow.value = ViewerStats()

        FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
            "观看端开始连接 #$newSessionId: mode=${mode.name} target=${LogSanitizer.maskIpsInText(displayTarget)} h265Dec=$supportsH265Decode"
        }

        _state.update {
            it.copy(
                sessionId = newSessionId,
                connectionMode = mode,
                isConnecting = true,
                isConnected = false,
                isReconnecting = false,
                hasFirstFrame = false,
                roomCode = roomCode,
                targetAddress = if (isPublic) it.targetAddress else displayTarget,
                statusText = if (isPublic) "正在连接公网信令（房间 $roomCode）..." else "正在连接 $displayTarget ...",
                errorMessage = null,
                diagnosticDetail = null,
                localSupportsH265Decode = supportsH265Decode,
                stats = ViewerStats(),
                senderInternalAudioActive = null,
                senderMicActive = null
            )
        }

        val iceServers = if (isPublic) IceServersConfig.publicStunIceServers() else emptyList()
        val session = ViewerWebRtcSession(
            context = getApplication(),
            iceServers = iceServers,
            onSendSignaling = { msg -> signalingClient?.send(msg) },
            onRemoteVideoTrack = { track ->
                mainHandler.post {
                    remoteVideoTrack = track
                    attachedSink?.let { sink ->
                        runCatching { track.addSink(sink) }
                    }
                }
            },
            onConnectionStateChanged = { iceState ->
                FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "观看端 ICE 状态变更: $iceState" }
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    when (iceState) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            cancelGuardTimers()
                            _state.update {
                                it.copy(
                                    isConnecting = false,
                                    isConnected = true,
                                    isReconnecting = false,
                                    statusText = "P2P 已直连"
                                )
                            }
                        }
                        PeerConnection.IceConnectionState.CHECKING -> {
                            _state.update { it.copy(statusText = "正在打通 P2P 直连（IPv6 / STUN）...") }
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            _state.update { it.copy(statusText = "网络波动，10 秒内自动恢复连接...") }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            val diagnosis = webrtcSession?.iceAnalyzer?.diagnoseFailure(isPublic)
                            failWithDiagnosis(
                                title = diagnosis?.title ?: "P2P 打洞失败",
                                detail = diagnosis?.detail
                                    ?: "未能打通直连通道，请确认双方网络状态后重试。"
                            )
                        }
                        else -> Unit
                    }
                }
            },
            onStatsUpdated = { newStats ->
                FrameLinkLog.i(FrameLinkLog.TAG_STATS) {
                    val fpsStr = String.format("%.1f", newStats.fps)
                    val mbpsStr = String.format("%.2f", newStats.bitrateMbps)
                    val rttStr = if (newStats.rttMs >= 0.0) String.format("%.1fms", newStats.rttMs) else "-"
                    val lossStr = String.format("%.1f%%", newStats.packetLossPercent)
                    "RX ${newStats.resolutionText} ${fpsStr}fps ${mbpsStr}Mbps rtt=$rttStr loss=$lossStr codec=${newStats.codecName} path=${newStats.iceConnectionType}"
                }
                if (_state.value.sessionId != newSessionId) return@ViewerWebRtcSession
                _statsFlow.value = newStats
                if (newStats.width > 0 && newStats.height > 0) {
                    collector.markFirstFrameRendered()
                    if (!_state.value.hasFirstFrame) {
                        _state.update { current ->
                            if (current.sessionId != newSessionId || current.hasFirstFrame) current
                            else current.copy(hasFirstFrame = true)
                        }
                    }
                }
            },
            onControlChannelReady = {
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    val s = _state.value
                    webrtcSession?.sendAudioGain(s.gameVolumePercent, s.micVolumePercent)
                }
            },
            onSenderAudioStateChanged = { internalActive, micActive ->
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    _state.update {
                        it.copy(
                            senderInternalAudioActive = internalActive,
                            senderMicActive = micActive
                        )
                    }
                }
            },
            onIceRecoveryStateChanged = { recovering ->
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    _state.update {
                        it.copy(
                            isReconnecting = recovering,
                            statusText = if (recovering) "网络波动，正在 10 秒内自动恢复连接..." else "P2P 已直连"
                        )
                    }
                }
            },
            onIceRecoveryFailed = {
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    val diagnosis = webrtcSession?.iceAnalyzer?.diagnoseFailure(isPublic)
                    failWithDiagnosis(
                        title = "连接中断（10 秒自动恢复超时）",
                        detail = diagnosis?.detail
                            ?: "网络中断超过 10 秒未能自动恢复，请确认网络稳定后点击重新加入。"
                    )
                }
            },
            baselineCollector = collector
        )
        webrtcSession = session

        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val client: SignalingClient = if (isPublic) {
            MqttSignalingClient(roomCode = roomCode, autoReconnect = true)
        } else {
            LanGuestSignalingClient(wsUrl = wsUrl!!)
        }
        signalingClient = client

        client.start(object : SignalingListener {
            override fun onReady() {
                collector.markMqttReady()
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    _state.update {
                        it.copy(
                            statusText = if (isPublic) "信令已接通，正在呼叫房主..." else "信令已接通，正在协商高清画质..."
                        )
                    }
                    val joinMsg = SignalingMessage.join(
                        deviceName = deviceName,
                        room = roomCode.ifBlank { null },
                        supportsH265 = supportsH265Decode
                    )
                    signalingClient?.send(joinMsg)

                    if (isPublic) {
                        // Retry join once at 1.5s to cover MQTT sub propagation race
                        joinRetryJob?.cancel()
                        joinRetryJob = viewModelScope.launch {
                            delay(1500)
                            if (!receivedRoomReply && _state.value.sessionId == newSessionId) {
                                signalingClient?.send(joinMsg)
                            }
                        }

                        // Strict 5-second room-exists guardrail (never spin forever!)
                        roomTimeoutJob?.cancel()
                        roomTimeoutJob = viewModelScope.launch {
                            delay(ROOM_RESPONSE_TIMEOUT_MS)
                            if (!receivedRoomReply && _state.value.sessionId == newSessionId) {
                                failWithDiagnosis(
                                    title = "房间不存在或已过期",
                                    detail = "已连通公网信令服务器，但 5 秒内未收到房间 $roomCode 的房主回应。\n请核对 6 位房间号是否输入正确，并确认发送端已处于「公网房间号」共享状态。"
                                )
                            }
                        }
                    }

                    // Strict 15-second P2P ICE punching guardrail (never spin forever!)
                    startIceTimeoutGuard(newSessionId, isPublic)
                }
            }

            override fun onMessage(message: SignalingMessage) {
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    when (message.type) {
                        SignalingMessage.TYPE_ROOM_ACK -> {
                            receivedRoomReply = true
                            roomTimeoutJob?.cancel()
                            joinRetryJob?.cancel()
                            val hostName = message.deviceName?.takeIf { it.isNotBlank() } ?: "发送端"
                            val codecTag = message.codec?.let { " · $it" }.orEmpty()
                            _state.update { it.copy(statusText = "已找到房主（$hostName$codecTag），正在建立 P2P 通道...") }
                        }
                        SignalingMessage.TYPE_ERROR -> {
                            receivedRoomReply = true
                            cancelGuardTimers()
                            failWithDiagnosis(
                                title = "房间拒绝加入",
                                detail = message.reason ?: "发送端拒绝加入，请核对房间号或稍后重试。"
                            )
                        }
                        SignalingMessage.TYPE_OFFER -> {
                            receivedRoomReply = true
                            roomTimeoutJob?.cancel()
                            joinRetryJob?.cancel()
                            _state.update { it.copy(statusText = "正在交换候选地址并打通 P2P 直连...") }
                            webrtcSession?.handleSignalingMessage(message)
                        }
                        SignalingMessage.TYPE_BYE -> {
                            disconnect(resetStatus = true, info = "发送端已结束共享")
                        }
                        else -> {
                            webrtcSession?.handleSignalingMessage(message)
                        }
                    }
                }
            }

            override fun onPeerDisconnected(reason: String) {
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    // In public mode, once P2P is connected, transient MQTT drops should NOT kill video!
                    if (isPublic && _state.value.isConnected) return@post
                    disconnect(resetStatus = true, info = reason)
                }
            }

            override fun onError(reason: String) {
                mainHandler.post {
                    if (_state.value.sessionId != newSessionId) return@post
                    failWithDiagnosis(
                        title = if (isPublic) "公网信令连接失败" else "局域网连接失败",
                        detail = reason
                    )
                }
            }
        })
    }

    private fun startIceTimeoutGuard(expectedSessionId: Long, isPublic: Boolean) {
        iceTimeoutJob?.cancel()
        iceTimeoutJob = viewModelScope.launch {
            delay(ICE_PUNCH_TIMEOUT_MS)
            val current = _state.value
            if (current.sessionId == expectedSessionId && !current.isConnected) {
                if (isPublic && !receivedRoomReply) {
                    failWithDiagnosis(
                        title = "房间不存在或已过期",
                        detail = "未收到发送端回应，请核对 6 位房间号并确认对方正在共享。"
                    )
                } else {
                    val diagnosis = webrtcSession?.iceAnalyzer?.diagnoseFailure(isPublic)
                    failWithDiagnosis(
                        title = diagnosis?.title ?: "P2P 直连超时",
                        detail = diagnosis?.detail ?: "超过 15 秒未能建立 P2P 直连，请检查网络 NAT 与 IPv6 设置。"
                    )
                }
            }
        }
    }

    private fun failWithDiagnosis(title: String, detail: String) {
        FrameLinkLog.w(FrameLinkLog.TAG_CONN) { "观看端连接失败诊断: $title | ${detail.replace("\n", " ")}" }
        baselineCollector?.finishSession("failed:$title")
        disconnect(resetStatus = false)
        _state.update {
            it.copy(
                sessionId = 0L,
                isConnecting = false,
                isConnected = false,
                isReconnecting = false,
                hasFirstFrame = false,
                statusText = title,
                errorMessage = title,
                diagnosticDetail = detail,
                stats = ViewerStats(),
                orientationLock = OrientationLockMode.AUTO
            )
        }
    }

    private fun cancelGuardTimers() {
        roomTimeoutJob?.cancel()
        roomTimeoutJob = null
        joinRetryJob?.cancel()
        joinRetryJob = null
        iceTimeoutJob?.cancel()
        iceTimeoutJob = null
    }

    fun attachVideoSink(sink: VideoSink) {
        if (attachedSink === sink) return
        attachedSink?.let { prev ->
            runCatching { remoteVideoTrack?.removeSink(prev) }
        }
        attachedSink = sink
        remoteVideoTrack?.let { track ->
            runCatching { track.addSink(sink) }
        }
    }

    fun detachVideoSink(sink: VideoSink) {
        if (attachedSink === sink) {
            runCatching { remoteVideoTrack?.removeSink(sink) }
            attachedSink = null
        }
    }

    fun notifyFirstFrameRendered() {
        baselineCollector?.markFirstFrameRendered()
        val hadFirst = _state.value.hasFirstFrame
        if (!hadFirst) {
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "观看端首帧画面已渲染" }
        }
        _state.update { if (it.hasFirstFrame) it else it.copy(hasFirstFrame = true) }
    }

    fun toggleFloatingHud() {
        _state.update { it.copy(showFloatingHud = !it.showFloatingHud) }
    }

    fun setScaleMode(mode: DisplayScaleMode) {
        _state.update { it.copy(scaleMode = mode) }
    }

    fun toggleScaleMode() {
        _state.update { current ->
            val next = if (current.scaleMode == DisplayScaleMode.FIT) {
                DisplayScaleMode.FILL
            } else {
                DisplayScaleMode.FIT
            }
            current.copy(scaleMode = next)
        }
    }

    fun setOrientationLock(mode: OrientationLockMode) {
        _state.update { it.copy(orientationLock = mode) }
    }

    fun cycleOrientationLock() {
        _state.update { current ->
            val next = when (current.orientationLock) {
                OrientationLockMode.AUTO -> OrientationLockMode.LANDSCAPE
                OrientationLockMode.LANDSCAPE -> OrientationLockMode.PORTRAIT
                OrientationLockMode.PORTRAIT -> OrientationLockMode.AUTO
            }
            current.copy(orientationLock = next)
        }
    }

    fun updateGameVolume(percent: Int, immediate: Boolean = false) {
        val clamped = percent.coerceIn(PcmAudioMixer.MIN_VOLUME_PERCENT, PcmAudioMixer.MAX_VOLUME_PERCENT)
        val current = _state.value
        if (current.gameVolumePercent == clamped && !immediate) return
        _state.update { it.copy(gameVolumePercent = clamped) }
        persistAndPushVolumes(clamped, current.micVolumePercent, immediate)
    }

    fun updateMicVolume(percent: Int, immediate: Boolean = false) {
        val clamped = percent.coerceIn(PcmAudioMixer.MIN_VOLUME_PERCENT, PcmAudioMixer.MAX_VOLUME_PERCENT)
        val current = _state.value
        if (current.micVolumePercent == clamped && !immediate) return
        _state.update { it.copy(micVolumePercent = clamped) }
        persistAndPushVolumes(current.gameVolumePercent, clamped, immediate)
    }

    fun resetVolumes() {
        val def = PcmAudioMixer.DEFAULT_VOLUME_PERCENT
        _state.update { it.copy(gameVolumePercent = def, micVolumePercent = def) }
        persistAndPushVolumes(def, def, immediate = true)
    }

    private fun persistAndPushVolumes(gamePct: Int, micPct: Int, immediate: Boolean) {
        volumePrefs.save(ViewerVolumeSettings(gameVolumePercent = gamePct, micVolumePercent = micPct))
        val now = System.currentTimeMillis()
        if (immediate || now - lastVolumeSentMs >= 35L) {
            volumeSyncJob?.cancel()
            lastVolumeSentMs = now
            if (immediate) {
                FrameLinkLog.d(FrameLinkLog.TAG_AUDIO) { "观看端设置双音量: game=${gamePct}% mic=${micPct}%" }
            }
            webrtcSession?.sendAudioGain(gamePct, micPct)
        } else {
            volumeSyncJob?.cancel()
            volumeSyncJob = viewModelScope.launch {
                delay(35L)
                lastVolumeSentMs = System.currentTimeMillis()
                val latest = _state.value
                webrtcSession?.sendAudioGain(latest.gameVolumePercent, latest.micVolumePercent)
            }
        }
    }

    fun disconnect(resetStatus: Boolean = true, info: String? = null) {
        if (signalingClient != null || webrtcSession != null) {
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                "观看端断开连接${info?.let { ": $it" }.orEmpty()}"
            }
        }
        cancelGuardTimers()
        volumeSyncJob?.cancel()
        volumeSyncJob = null
        receivedRoomReply = false

        attachedSink?.let { sink ->
            runCatching { remoteVideoTrack?.removeSink(sink) }
        }
        remoteVideoTrack = null

        val client = signalingClient
        signalingClient = null
        runCatching { client?.send(SignalingMessage.bye("viewer_leave")) }
        runCatching { client?.close() }

        val session = webrtcSession
        webrtcSession = null
        runCatching { session?.dispose() }

        val collector = baselineCollector
        baselineCollector = null
        runCatching { collector?.dispose(info ?: "viewer_disconnect") }
        runCatching { networkPowerLocks.release() }
        _statsFlow.value = ViewerStats()

        if (resetStatus) {
            _state.update {
                it.copy(
                    sessionId = 0L,
                    isConnecting = false,
                    isConnected = false,
                    isReconnecting = false,
                    hasFirstFrame = false,
                    statusText = info ?: "等待连接发送端",
                    errorMessage = null,
                    diagnosticDetail = null,
                    stats = ViewerStats(),
                    orientationLock = OrientationLockMode.AUTO
                )
            }
        }
    }

    override fun onCleared() {
        stopDiscovery()
        disconnect(resetStatus = false)
        MqttWarmConnectionPool.releaseIdle()
        super.onCleared()
    }
}
