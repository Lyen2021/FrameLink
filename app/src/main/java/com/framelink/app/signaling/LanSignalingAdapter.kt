package com.framelink.app.signaling

import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogSanitizer

private fun summarizeLanSignaling(msg: SignalingMessage): String {
    return when (msg.type) {
        SignalingMessage.TYPE_ICE -> "ice mid=${msg.sdpMid ?: "-"} ${LogSanitizer.summarizeIceCandidate(msg.candidate.orEmpty())}"
        SignalingMessage.TYPE_OFFER -> "offer sdpLen=${msg.sdp?.length ?: 0}"
        SignalingMessage.TYPE_ANSWER -> "answer sdpLen=${msg.sdp?.length ?: 0}"
        else -> "${msg.type}${msg.reason?.let { " reason=$it" }.orEmpty()}"
    }
}

/**
 * Adapts Stage 1 embedded LAN WebSocket server to the unified SignalingClient interface.
 */
class LanHostSignalingClient(
    private val preferredPort: Int = 9876
) : SignalingClient {

    private var server: LanWebSocketServer? = null

    val boundPort: Int
        get() = server?.boundPort ?: preferredPort

    override fun start(listener: SignalingListener) {
        val ws = LanWebSocketServer(
            preferredPort = preferredPort,
            onClientConnected = {
                FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令服务: 观看端已接入" }
                listener.onPeerConnected()
            },
            onMessage = { raw ->
                val msg = SignalingMessage.decode(raw) ?: return@LanWebSocketServer
                FrameLinkLog.d(FrameLinkLog.TAG_SIG) { "局域网 Host 收到 ${summarizeLanSignaling(msg)}" }
                listener.onMessage(msg)
            },
            onClientDisconnected = {
                FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令服务: 观看端已断开" }
                listener.onPeerDisconnected("观看端已断开，等待重新连接")
            }
        )
        server = ws
        try {
            ws.start()
            FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令服务已启动 port=${ws.boundPort}" }
            listener.onReady()
        } catch (t: Throwable) {
            FrameLinkLog.e(FrameLinkLog.TAG_SIG, t) { "局域网信令服务启动失败" }
            listener.onError("局域网信令服务启动失败：${t.message ?: "端口被占用"}")
        }
    }

    override fun send(message: SignalingMessage): Boolean {
        FrameLinkLog.d(FrameLinkLog.TAG_SIG) { "局域网 Host 发送 ${summarizeLanSignaling(message)}" }
        return server?.sendText(SignalingMessage.encode(message)) == true
    }

    override fun close() {
        server?.stop()
        server = null
    }
}

/**
 * Adapts Stage 1 OkHttp LAN WebSocket client to the unified SignalingClient interface.
 */
class LanGuestSignalingClient(
    private val wsUrl: String
) : SignalingClient {

    private var client: LanWebSocketClient? = null

    override fun start(listener: SignalingListener) {
        val ws = LanWebSocketClient(
            onConnected = {
                FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令客户端已连接 ${LogSanitizer.maskIpsInText(wsUrl)}" }
                listener.onReady()
            },
            onMessage = { raw ->
                val msg = SignalingMessage.decode(raw) ?: return@LanWebSocketClient
                FrameLinkLog.d(FrameLinkLog.TAG_SIG) { "局域网 Guest 收到 ${summarizeLanSignaling(msg)}" }
                listener.onMessage(msg)
            },
            onDisconnected = { reason ->
                FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令客户端断开: $reason" }
                listener.onPeerDisconnected(reason)
            },
            onError = { err ->
                FrameLinkLog.w(FrameLinkLog.TAG_SIG) { "局域网信令客户端失败: $err" }
                listener.onError(err)
            }
        )
        client = ws
        FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "局域网信令客户端连接中 ${LogSanitizer.maskIpsInText(wsUrl)}" }
        ws.connect(wsUrl)
    }

    override fun send(message: SignalingMessage): Boolean {
        FrameLinkLog.d(FrameLinkLog.TAG_SIG) { "局域网 Guest 发送 ${summarizeLanSignaling(message)}" }
        return client?.sendText(SignalingMessage.encode(message)) == true
    }

    override fun close() {
        client?.disconnect()
        client = null
    }
}
