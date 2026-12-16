package com.framelink.app.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.framelink.app.MainActivity
import com.framelink.app.R
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.FpsPreset
import com.framelink.app.model.ResolutionPreset
import com.framelink.app.model.SenderState
import com.framelink.app.model.StreamConfig
import com.framelink.app.model.TargetReceiverType
import com.framelink.app.model.VideoCodecPreference
import com.framelink.app.signaling.LanDiscoveryBroadcaster
import com.framelink.app.signaling.LanHostSignalingClient
import com.framelink.app.signaling.MqttSignalingClient
import com.framelink.app.signaling.NetworkUtils
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.signaling.SignalingClient
import com.framelink.app.signaling.SignalingListener
import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.webrtc.IceServersConfig
import com.framelink.app.webrtc.SenderWebRtcSession
import org.webrtc.PeerConnection
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service owning MediaProjection, unified signaling (Public EMQX MQTT 6-digit room
 * OR embedded LAN WebSocket), WebRTC hardware encoding, AudioPlaybackCapture + optional mic
 * mixing, and Android PowerManager thermal throttling monitoring.
 */
class ScreenShareService : Service() {

    companion object {
        private const val CHANNEL_ID = "framelink_screen_share"
        private const val NOTIFICATION_ID = 1001

        private const val ACTION_START = "com.framelink.app.action.START_SHARE"
        private const val ACTION_STOP = "com.framelink.app.action.STOP_SHARE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val EXTRA_TARGET_RECEIVER = "extra_target_receiver"
        private const val EXTRA_CONN_MODE = "extra_conn_mode"
        private const val EXTRA_ROOM_CODE = "extra_room_code"
        private const val EXTRA_SHORT_EDGE = "extra_short_edge"
        private const val EXTRA_FPS = "extra_fps"
        private const val EXTRA_CODEC = "extra_codec"
        private const val EXTRA_BITRATE_MBPS = "extra_bitrate_mbps"
        private const val EXTRA_CAPTURE_AUDIO = "extra_capture_audio"
        private const val EXTRA_CAPTURE_MIC = "extra_capture_mic"

        fun start(
            context: Context,
            resultCode: Int,
            data: Intent,
            config: StreamConfig,
            roomCode: String
        ) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_TARGET_RECEIVER, config.targetReceiver.name)
                putExtra(EXTRA_CONN_MODE, config.effectiveConnectionMode.name)
                putExtra(EXTRA_ROOM_CODE, roomCode)
                putExtra(EXTRA_SHORT_EDGE, config.resolution.shortEdge)
                putExtra(EXTRA_FPS, config.fps.fps)
                putExtra(EXTRA_CODEC, config.effectiveCodec.name)
                putExtra(EXTRA_BITRATE_MBPS, config.bitrateMbps)
                putExtra(EXTRA_CAPTURE_AUDIO, config.captureInternalAudio)
                putExtra(EXTRA_CAPTURE_MIC, config.captureMicrophone)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)

    private var mediaProjection: MediaProjection? = null
    private var signalingClient: SignalingClient? = null
    private var discoveryBroadcaster: LanDiscoveryBroadcaster? = null
    private var senderSession: SenderWebRtcSession? = null
    private var activeConfig: StreamConfig = StreamConfig()
    private var activeRoomCode: String = ""

    private var powerManager: PowerManager? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSharing(error = null)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    ScreenShareController.resetStopped("录屏授权无效，请重试")
                    stopSelf()
                    return START_NOT_STICKY
                }

                val targetName = intent.getStringExtra(EXTRA_TARGET_RECEIVER)
                val targetReceiver = runCatching { TargetReceiverType.valueOf(targetName ?: "") }
                    .getOrDefault(TargetReceiverType.ANDROID)
                val modeName = intent.getStringExtra(EXTRA_CONN_MODE)
                val rawMode = runCatching { ConnectionMode.valueOf(modeName ?: "") }
                    .getOrDefault(ConnectionMode.PUBLIC_ROOM)
                val mode = if (targetReceiver == TargetReceiverType.WEB) ConnectionMode.PUBLIC_ROOM else rawMode
                val roomCode = intent.getStringExtra(EXTRA_ROOM_CODE)
                    ?.takeIf { RoomTopicBuilder.isValidRoomCode(it) }
                    ?: RoomTopicBuilder.generateRoomCode()
                val shortEdge = intent.getIntExtra(EXTRA_SHORT_EDGE, ResolutionPreset.P1080.shortEdge)
                val fps = intent.getIntExtra(EXTRA_FPS, FpsPreset.FPS_60.fps)
                val codecName = intent.getStringExtra(EXTRA_CODEC)
                val rawCodec = runCatching { VideoCodecPreference.valueOf(codecName ?: "") }
                    .getOrDefault(VideoCodecPreference.H264)
                val codec = if (targetReceiver == TargetReceiverType.WEB) VideoCodecPreference.H264 else rawCodec
                val bitrate = intent.getIntExtra(EXTRA_BITRATE_MBPS, codec.defaultBitrateMbps)
                val captureAudio = intent.getBooleanExtra(EXTRA_CAPTURE_AUDIO, true)
                val captureMic = intent.getBooleanExtra(EXTRA_CAPTURE_MIC, false)

                val config = StreamConfig(
                    targetReceiver = targetReceiver,
                    connectionMode = mode,
                    resolution = if (shortEdge <= 720) ResolutionPreset.P720 else ResolutionPreset.P1080,
                    fps = if (fps <= 30) FpsPreset.FPS_30 else FpsPreset.FPS_60,
                    codec = codec,
                    bitrateMbps = bitrate,
                    captureInternalAudio = captureAudio,
                    captureMicrophone = captureMic
                )
                startSharing(resultCode, resultData, config, roomCode)
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startSharing(
        resultCode: Int,
        resultData: Intent,
        config: StreamConfig,
        roomCode: String
    ) {
        teardownResourcesOnly()
        stopping.set(false)
        activeConfig = config
        activeRoomCode = roomCode
        FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
            "发送端开始共享: target=${config.targetReceiver.wireValue} mode=${config.effectiveConnectionMode.name} room=${if (config.effectiveConnectionMode == ConnectionMode.PUBLIC_ROOM) roomCode else "-"} res=${config.resolution.label}@${config.fps.fps} codec=${config.effectiveCodec.label} lowLatencyWeb=${config.disableBFramesLowLatency} bitrate=${config.bitrateMbps}M audio=${config.captureInternalAudio} mic=${config.captureMicrophone}"
        }

        ScreenShareController.updateState {
            it.copy(
                isStarting = true,
                roomCode = roomCode,
                config = config,
                activeCodecLabel = config.effectiveCodec.label,
                errorMessage = null,
                audioWarning = null,
                singleAppWarning = null,
                codecFallbackNotice = null,
                receiverMismatchNotice = null,
                thermalWarning = null,
                statusText = if (config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
                    "正在连接公网信令服务器..."
                } else {
                    "正在启动局域网共享服务..."
                }
            )
        }

        ensureNotificationChannel()
        val initialNotification = buildNotification(
            title = "FrameLink 正在共享屏幕",
            content = "正在初始化画面与内录通道..."
        )

        // MUST call startForeground(MEDIA_PROJECTION [| MICROPHONE]) BEFORE getMediaProjection()
        try {
            promoteForeground(initialNotification, includeMic = config.captureMicrophone)
        } catch (t: Throwable) {
            stopSharing("无法启动录屏前台服务：${t.message ?: "请检查系统权限"}")
            return
        }

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (t: Throwable) {
            stopSharing("获取录屏令牌失败：${t.message ?: "请重新点击开始共享"}")
            return
        }
        if (projection == null) {
            stopSharing("系统未授予录屏令牌，请重试")
            return
        }
        mediaProjection = projection

        val isPublicMode = config.connectionMode == ConnectionMode.PUBLIC_ROOM
        val iceServers = if (isPublicMode) IceServersConfig.publicStunIceServers() else emptyList()

        val session = try {
            SenderWebRtcSession(
                context = applicationContext,
                mediaProjection = projection,
                initialConfig = config,
                roomCode = if (isPublicMode) roomCode else "",
                iceServers = iceServers,
                onSendSignaling = { msg -> signalingClient?.send(msg) },
                onConnectionStateChanged = { iceState ->
                    FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "发送端 ICE 状态变更: $iceState" }
                    mainHandler.post {
                        if (stopping.get()) return@post
                        val connected = iceState == PeerConnection.IceConnectionState.CONNECTED ||
                            iceState == PeerConnection.IceConnectionState.COMPLETED
                        val text = when (iceState) {
                            PeerConnection.IceConnectionState.CONNECTED,
                            PeerConnection.IceConnectionState.COMPLETED -> "P2P 直连传输中"
                            PeerConnection.IceConnectionState.CHECKING -> "正在打通 P2P 直连..."
                            PeerConnection.IceConnectionState.DISCONNECTED -> "连接波动，10 秒内自动恢复中..."
                            PeerConnection.IceConnectionState.FAILED ->
                                if (isPublicMode) "P2P 打洞失败（可能受对称型 NAT 或防火墙限制）"
                                else "局域网 P2P 直连失败，请确认同 Wi-Fi"
                            PeerConnection.IceConnectionState.CLOSED -> waitingStatusText()
                            else -> waitingStatusText()
                        }
                        ScreenShareController.updateState {
                            it.copy(
                                p2pConnected = connected,
                                statusText = text
                            )
                        }
                        refreshNotification()
                    }
                },
                onResolutionChanged = { size ->
                    FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "发送端采集分辨率变更: ${size.label}" }
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState { it.copy(activeResolution = size.label) }
                        refreshNotification()
                    }
                },
                onActiveCodecChanged = { codecLabel, fallbackNotice ->
                    FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                        "发送端协商编码: $codecLabel${fallbackNotice?.let { " ($it)" }.orEmpty()}"
                    }
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState {
                            it.copy(
                                activeCodecLabel = codecLabel,
                                codecFallbackNotice = fallbackNotice
                            )
                        }
                        refreshNotification()
                    }
                },
                onAudioWarning = { warning ->
                    if (warning != null) {
                        FrameLinkLog.w(FrameLinkLog.TAG_AUDIO) { "发送端音频提示: $warning" }
                    }
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState { it.copy(audioWarning = warning) }
                    }
                },
                onSingleAppWarning = { warning ->
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState { it.copy(singleAppWarning = warning) }
                        refreshNotification()
                    }
                },
                onReceiverMismatch = { warning ->
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState {
                            it.copy(
                                receiverMismatchNotice = warning,
                                viewerConnected = if (warning != null) false else it.viewerConnected,
                                statusText = if (warning != null) waitingStatusText() else it.statusText
                            )
                        }
                        refreshNotification()
                    }
                },
                onProjectionStopped = {
                    mainHandler.post { stopSharing(error = null) }
                }
            )
        } catch (t: Throwable) {
            stopSharing("屏幕共享引擎启动失败：${t.message ?: "硬件编码初始化异常"}")
            return
        }
        senderSession = session

        // Start unified signaling transport according to selected mode
        val lanIp = NetworkUtils.findLocalLanIpv4()
        val client: SignalingClient = if (isPublicMode) {
            MqttSignalingClient(roomCode = roomCode, autoReconnect = true)
        } else {
            LanHostSignalingClient(preferredPort = SenderState.DEFAULT_WS_PORT)
        }
        signalingClient = client

        client.start(object : SignalingListener {
            override fun onReady() {
                mainHandler.post {
                    if (stopping.get()) return@post
                    val boundPort = (client as? LanHostSignalingClient)?.boundPort
                        ?: SenderState.DEFAULT_WS_PORT
                    if (!isPublicMode) {
                        discoveryBroadcaster = LanDiscoveryBroadcaster().apply {
                            updateMeta(config.resolution.label, config.fps.fps, config.bitrateMbps)
                            start(boundPort)
                        }
                    }
                    ScreenShareController.updateState {
                        it.copy(
                            isSharing = true,
                            isStarting = false,
                            signalingReady = true,
                            lanIp = lanIp,
                            serverPort = boundPort,
                            statusText = waitingStatusText(boundPort, lanIp)
                        )
                    }
                    refreshNotification()
                }
            }

            override fun onPeerConnected() {
                mainHandler.post {
                    if (stopping.get()) return@post
                    ScreenShareController.updateState {
                        it.copy(
                            viewerConnected = true,
                            statusText = "观看端已接入，正在建立 P2P 直连..."
                        )
                    }
                    refreshNotification()
                }
            }

            override fun onMessage(message: SignalingMessage) {
                if (stopping.get()) return
                if (message.type == SignalingMessage.TYPE_JOIN) {
                    val viewerType = TargetReceiverType.fromWire(message.clientType) ?: TargetReceiverType.ANDROID
                    if (viewerType == activeConfig.targetReceiver) {
                        mainHandler.post {
                            if (stopping.get()) return@post
                            ScreenShareController.updateState {
                                it.copy(
                                    viewerConnected = true,
                                    receiverMismatchNotice = null,
                                    statusText = "观看端已加入房间，正在建立 P2P 直连..."
                                )
                            }
                            refreshNotification()
                        }
                    }
                } else if (message.type == SignalingMessage.TYPE_BYE) {
                    mainHandler.post {
                        if (stopping.get()) return@post
                        ScreenShareController.updateState {
                            it.copy(
                                viewerConnected = false,
                                p2pConnected = false,
                                statusText = waitingStatusText()
                            )
                        }
                        refreshNotification()
                    }
                }
                senderSession?.handleSignalingMessage(message)
            }

            override fun onPeerDisconnected(reason: String) {
                mainHandler.post {
                    if (stopping.get()) return@post
                    senderSession?.closePeerConnectionOnly()
                    ScreenShareController.updateState {
                        it.copy(
                            viewerConnected = false,
                            p2pConnected = false,
                            statusText = "观看端已断开，等待重新连接"
                        )
                    }
                    refreshNotification()
                }
            }

            override fun onError(reason: String) {
                mainHandler.post {
                    if (!stopping.get()) {
                        stopSharing(reason)
                    }
                }
            }
        })

        // Register Android 10+ PowerManager thermal throttling listener (gentle warning only)
        registerThermalListener()

        ScreenShareController.attachLiveBitrateListener { newBitrateMbps ->
            activeConfig = activeConfig.copy(bitrateMbps = newBitrateMbps)
            senderSession?.updateBitrate(newBitrateMbps)
            discoveryBroadcaster?.updateMeta(
                activeConfig.resolution.label,
                activeConfig.fps.fps,
                newBitrateMbps
            )
            refreshNotification()
        }

        ScreenShareController.attachLiveMicrophoneListener { enableMic ->
            activeConfig = activeConfig.copy(captureMicrophone = enableMic)
            runCatching { promoteForeground(buildCurrentNotification(), includeMic = enableMic) }
            senderSession?.setMicrophoneEnabled(enableMic)
            refreshNotification()
        }
    }

    private fun waitingStatusText(
        port: Int = ScreenShareController.state.value.serverPort,
        ip: String = ScreenShareController.state.value.lanIp
    ): String {
        return if (activeConfig.connectionMode == ConnectionMode.PUBLIC_ROOM) {
            "房间 $activeRoomCode 已就绪，等待观看端加入"
        } else if (ip.isNotBlank()) {
            "等待局域网观看端连接 ($ip:$port)"
        } else {
            "局域网服务已就绪，等待连接"
        }
    }

    private fun registerThermalListener() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        powerManager = pm
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            FrameLinkLog.w(FrameLinkLog.TAG_THERMAL) {
                "系统温控状态变更: ${thermalStatusName(status)} (code=$status)"
            }
            mainHandler.post {
                if (stopping.get()) return@post
                val warning = when {
                    status >= PowerManager.THERMAL_STATUS_SEVERE ->
                        if (activeConfig.targetReceiver == TargetReceiverType.ANDROID)
                            "设备发热严重，已触发系统降频：建议切至 6 Mbps / H.265 或降低帧率（不会中断游戏）"
                        else
                            "设备发热严重，已触发系统降频：建议切至 6 Mbps 或降低帧率（不会中断游戏）"
                    status == PowerManager.THERMAL_STATUS_MODERATE ->
                        if (activeConfig.targetReceiver == TargetReceiverType.ANDROID)
                            "设备温度偏高：建议调至 6 Mbps 或切 H.265 减少发热（不会中断游戏）"
                        else
                            "设备温度偏高：建议调至 6 Mbps 减少发热（不会中断游戏）"
                    else -> null
                }
                ScreenShareController.updateState { it.copy(thermalWarning = warning) }
                refreshNotification()
            }
        }
        thermalListener = listener
        runCatching { pm.addThermalStatusListener(listener) }
    }

    private fun stopSharing(error: String?) {
        if (!stopping.compareAndSet(false, true)) return
        FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
            if (error == null) "发送端停止共享" else "发送端异常停止共享: $error"
        }
        runCatching { signalingClient?.send(SignalingMessage.bye("sender_stopped")) }
        teardownResourcesOnly()
        ScreenShareController.resetStopped(error)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun teardownResourcesOnly() {
        ScreenShareController.attachLiveBitrateListener(null)
        ScreenShareController.attachLiveMicrophoneListener(null)

        thermalListener?.let { listener ->
            runCatching { powerManager?.removeThermalStatusListener(listener) }
        }
        thermalListener = null
        powerManager = null

        val session = senderSession
        senderSession = null
        runCatching { session?.dispose() }

        val projection = mediaProjection
        mediaProjection = null
        runCatching { projection?.stop() }

        val broadcaster = discoveryBroadcaster
        discoveryBroadcaster = null
        runCatching { broadcaster?.stop() }

        val sig = signalingClient
        signalingClient = null
        runCatching { sig?.close() }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Release MediaProjection BEFORE the OS tears down the foreground service when a user
        // swipes the app away or triggers a ROM cleaner, avoiding Android 17/ZUXOS system_server
        // MediaProjectionManagerService.handleForegroundServicesChanged deadlock.
        if (!stopping.get()) {
            stopSharing(error = null)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (!stopping.get()) {
            teardownResourcesOnly()
            ScreenShareController.resetStopped(null)
        }
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "屏幕共享状态",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示 FrameLink 屏幕共享状态并提供停止按钮"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun promoteForeground(notification: Notification, includeMic: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasRecordAudio = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val fgsType = if (includeMic && hasRecordAudio) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildCurrentNotification(): Notification {
        val s = ScreenShareController.state.value
        val resPart = s.activeResolution.ifBlank { s.config.resolution.label }
        val title = when {
            s.thermalWarning != null -> "FrameLink 共享中（设备偏热建议降码率）"
            s.singleAppWarning != null -> "FrameLink 共享中（建议改选整屏）"
            s.p2pConnected -> "FrameLink 直连共享中"
            else -> "FrameLink 等待观看端接入"
        }
        val micTag = if (s.config.captureMicrophone) " · 麦开" else ""
        val endpoint = if (s.config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
            "房间 ${s.roomCode}"
        } else {
            s.serverAddress
        }
        val endpointTag = if (endpoint.isNotBlank()) " · $endpoint" else ""
        val content = "$resPart ${s.config.fps.fps}fps · ${s.activeCodecLabel} ${s.config.bitrateMbps}Mbps$micTag$endpointTag"
        return buildNotification(title, content)
    }

    private fun refreshNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildCurrentNotification())
    }

    private fun buildNotification(title: String, content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ScreenShareService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_framelink)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_media_pause,
                "停止共享",
                stopPending
            )
            .build()
    }

    private fun thermalStatusName(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "UNKNOWN($status)"
    }
}
