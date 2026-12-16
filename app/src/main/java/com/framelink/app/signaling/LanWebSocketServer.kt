package com.framelink.app.signaling

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class LanWebSocketServer(
    private val preferredPort: Int = 9876,
    private val onClientConnected: () -> Unit,
    private val onMessage: (String) -> Unit,
    private val onClientDisconnected: () -> Unit
) {
    companion object {
        private const val WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val MAX_FRAME_BYTES = 1024 * 1024 // 1 MB safety cap

        internal fun computeAcceptKey(secWebSocketKey: String): String {
            val sha1 = MessageDigest.getInstance("SHA-1")
                .digest((secWebSocketKey.trim() + WS_MAGIC_GUID).toByteArray(Charsets.US_ASCII))
            return java.util.Base64.getEncoder().encodeToString(sha1)
        }

        internal fun encodeServerFrame(opcode: Int, payload: ByteArray): ByteArray {
            val len = payload.size
            val header = ByteArrayOutputStream(10)
            header.write(0x80 or (opcode and 0x0F))
            when {
                len <= 125 -> header.write(len)
                len <= 65535 -> {
                    header.write(126)
                    header.write((len shr 8) and 0xFF)
                    header.write(len and 0xFF)
                }
                else -> {
                    header.write(127)
                    val longLen = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        header.write(((longLen ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            header.write(payload)
            return header.toByteArray()
        }
    }

    private val running = AtomicBoolean(false)
    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val clientLock = Any()
    private var activeClientSocket: Socket? = null
    private var activeClientOut: OutputStream? = null

    var boundPort: Int = preferredPort
        private set

    fun start(): Int {
        if (!running.compareAndSet(false, true)) return boundPort

        val socket = bindAvailablePort(preferredPort)
        serverSocket = socket
        boundPort = socket.localPort

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope

        acceptJob = serverScope.launch {
            while (isActive && running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                launch { handleClient(client) }
            }
        }
        return boundPort
    }

    private fun bindAvailablePort(startPort: Int): ServerSocket {
        var lastError: IOException? = null
        for (port in startPort..(startPort + 10)) {
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", port))
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        // Fallback to any ephemeral port
        return ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", 0))
        }.also {
            if (lastError != null) Unit
        }
    }

    private fun handleClient(socket: Socket) {
        var accepted = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            if (!performHandshake(input, output)) {
                runCatching { socket.close() }
                return
            }

            // Disable read timeout once upgraded to WebSocket
            socket.soTimeout = 0

            val previousSocket: Socket?
            synchronized(clientLock) {
                previousSocket = activeClientSocket
                activeClientSocket = socket
                activeClientOut = output
            }
            runCatching { previousSocket?.close() }

            accepted = true
            onClientConnected()
            readLoop(socket, input)
        } catch (_: Exception) {
            // Connection ended or reset
        } finally {
            var wasActive = false
            synchronized(clientLock) {
                if (activeClientSocket === socket) {
                    activeClientSocket = null
                    activeClientOut = null
                    wasActive = true
                }
            }
            runCatching { socket.close() }
            if (accepted && wasActive) {
                onClientDisconnected()
            }
        }
    }

    private fun performHandshake(input: BufferedInputStream, output: OutputStream): Boolean {
        val headerText = readHttpHeaders(input) ?: return false
        val lines = headerText.split("\r\n")
        if (lines.isEmpty() || !lines.first().startsWith("GET ")) return false

        var wsKey: String? = null
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf(':')
            if (sep > 0) {
                val key = line.substring(0, sep).trim()
                if (key.equals("Sec-WebSocket-Key", ignoreCase = true)) {
                    wsKey = line.substring(sep + 1).trim()
                }
            }
        }
        if (wsKey.isNullOrBlank()) return false

        val accept = computeAcceptKey(wsKey)
        val response = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: ").append(accept).append("\r\n\r\n")
        }
        output.write(response.toByteArray(Charsets.US_ASCII))
        output.flush()
        return true
    }

    private fun readHttpHeaders(input: InputStream): String? {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (buf.size() < 16_384) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) {
                return buf.toString(Charsets.UTF_8.name())
            }
        }
        return null
    }

    private fun readLoop(socket: Socket, input: InputStream) {
        val fragmentBuffer = ByteArrayOutputStream()
        var fragmentedOpcode = -1

        while (running.get() && !socket.isClosed) {
            val b0 = input.read()
            if (b0 == -1) break
            val b1 = input.read()
            if (b1 == -1) break

            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var payloadLen = (b1 and 0x7F).toLong()

            if (payloadLen == 126L) {
                val ext = readExact(input, 2)
                payloadLen = (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            } else if (payloadLen == 127L) {
                val ext = readExact(input, 8)
                payloadLen = 0L
                for (i in 0 until 8) {
                    payloadLen = (payloadLen shl 8) or (ext[i].toLong() and 0xFFL)
                }
            }

            if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) {
                sendControlFrame(0x8, ByteArray(0))
                break
            }

            val maskKey = if (masked) readExact(input, 4) else null
            val payload = readExact(input, payloadLen.toInt())
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                0x8 -> { // Close
                    sendControlFrame(0x8, ByteArray(0))
                    break
                }
                0x9 -> { // Ping -> reply Pong
                    sendControlFrame(0xA, payload)
                }
                0xA -> { // Pong -> ignore
                }
                0x1, 0x2 -> { // Text or Binary
                    if (fin) {
                        if (opcode == 0x1) {
                            onMessage(String(payload, Charsets.UTF_8))
                        }
                    } else {
                        fragmentBuffer.reset()
                        fragmentedOpcode = opcode
                        fragmentBuffer.write(payload)
                    }
                }
                0x0 -> { // Continuation
                    if (fragmentedOpcode != -1) {
                        if (fragmentBuffer.size() + payload.size > MAX_FRAME_BYTES) break
                        fragmentBuffer.write(payload)
                        if (fin) {
                            if (fragmentedOpcode == 0x1) {
                                onMessage(fragmentBuffer.toString(Charsets.UTF_8.name()))
                            }
                            fragmentBuffer.reset()
                            fragmentedOpcode = -1
                        }
                    }
                }
            }
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(out, offset, count - offset)
            if (read == -1) throw EOFException("Unexpected EOF in WebSocket frame")
            offset += read
        }
        return out
    }

    fun sendText(text: String): Boolean {
        return sendRawFrame(0x1, text.toByteArray(Charsets.UTF_8))
    }

    private fun sendControlFrame(opcode: Int, payload: ByteArray) {
        sendRawFrame(opcode, payload)
    }

    private fun sendRawFrame(opcode: Int, payload: ByteArray): Boolean {
        val frame = encodeServerFrame(opcode, payload)
        synchronized(clientLock) {
            val out = activeClientOut ?: return false
            return try {
                out.write(frame)
                out.flush()
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        synchronized(clientLock) {
            runCatching { activeClientSocket?.close() }
            activeClientSocket = null
            activeClientOut = null
        }
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
    }
}
