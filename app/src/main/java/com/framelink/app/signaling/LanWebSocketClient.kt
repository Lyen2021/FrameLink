package com.framelink.app.signaling

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LanWebSocketClient(
    private val onConnected: () -> Unit,
    private val onMessage: (String) -> Unit,
    private val onDisconnected: (reason: String) -> Unit,
    private val onError: (reason: String) -> Unit
) {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val closed = AtomicBoolean(false)
    @Volatile
    private var webSocket: WebSocket? = null

    fun connect(wsUrl: String) {
        closed.set(false)
        val request = Request.Builder().url(wsUrl).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!closed.get()) {
                    onConnected()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!closed.get()) {
                    onMessage(text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (closed.compareAndSet(false, true)) {
                    onDisconnected(reason.ifBlank { "发送端已结束共享" })
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closed.compareAndSet(false, true)) {
                    val msg = when {
                        t.message?.contains("ECONNREFUSED", ignoreCase = true) == true ->
                            "无法连接到发送端，请确认对方已点“开始共享”且地址正确"
                        t.message?.contains("timeout", ignoreCase = true) == true ->
                            "连接超时，请确认两台设备在同一 Wi-Fi 局域网内"
                        else -> "信令连接失败：${t.message ?: "网络不可达"}"
                    }
                    onError(msg)
                }
            }
        })
    }

    fun sendText(text: String): Boolean {
        val ws = webSocket ?: return false
        return ws.send(text)
    }

    fun disconnect() {
        closed.set(true)
        runCatching { webSocket?.close(1000, "viewer_leave") }
        webSocket = null
        runCatching { client.dispatcher.executorService.shutdown() }
    }
}
