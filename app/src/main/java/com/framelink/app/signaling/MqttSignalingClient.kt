package com.framelink.app.signaling

import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogSanitizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Pure Kotlin MQTT 3.1.1 over TLS wire codec (zero third-party Android service dependencies).
 */
internal object MqttWireCodec {

    const val TYPE_CONNECT = 1
    const val TYPE_CONNACK = 2
    const val TYPE_PUBLISH = 3
    const val TYPE_PUBACK = 4
    const val TYPE_SUBSCRIBE = 8
    const val TYPE_SUBACK = 9
    const val TYPE_PINGREQ = 12
    const val TYPE_PINGRESP = 13
    const val TYPE_DISCONNECT = 14

    fun encodeRemainingLength(length: Int): ByteArray {
        val out = ByteArrayOutputStream(4)
        var x = length
        do {
            var digit = x % 128
            x /= 128
            if (x > 0) digit = digit or 0x80
            out.write(digit)
        } while (x > 0)
        return out.toByteArray()
    }

    fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        var count = 0
        while (true) {
            val encoded = input.read()
            if (encoded == -1) throw EOFException("Unexpected EOF reading MQTT remaining length")
            value += (encoded and 127) * multiplier
            if ((encoded and 128) == 0) break
            multiplier *= 128
            count++
            if (count > 3) throw IOException("Malformed MQTT remaining length")
        }
        return value
    }

    fun encodeConnect(clientId: String, keepAliveSec: Int = 30): ByteArray {
        val body = ByteArrayOutputStream(64)
        // Protocol Name "MQTT"
        writeUtf8(body, "MQTT")
        body.write(4) // Protocol Level 4 = MQTT 3.1.1
        body.write(0x02) // Clean Session = 1
        body.write((keepAliveSec shr 8) and 0xFF)
        body.write(keepAliveSec and 0xFF)
        writeUtf8(body, clientId)
        return wrapPacket(TYPE_CONNECT shl 4, body.toByteArray())
    }

    fun encodeSubscribe(packetId: Int, topic: String, qos: Int = 1): ByteArray {
        val body = ByteArrayOutputStream(topic.length + 8)
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        writeUtf8(body, topic)
        body.write(qos and 0x03)
        return wrapPacket((TYPE_SUBSCRIBE shl 4) or 0x02, body.toByteArray())
    }

    fun encodePublish(topic: String, payload: ByteArray, qos: Int = 1, packetId: Int = 0): ByteArray {
        val body = ByteArrayOutputStream(topic.length + payload.size + 8)
        writeUtf8(body, topic)
        if (qos > 0) {
            body.write((packetId shr 8) and 0xFF)
            body.write(packetId and 0xFF)
        }
        body.write(payload)
        val flags = (qos and 0x03) shl 1
        return wrapPacket((TYPE_PUBLISH shl 4) or flags, body.toByteArray())
    }

    fun encodePubAck(packetId: Int): ByteArray {
        return byteArrayOf(
            (TYPE_PUBACK shl 4).toByte(),
            0x02,
            ((packetId shr 8) and 0xFF).toByte(),
            (packetId and 0xFF).toByte()
        )
    }

    fun encodePingReq(): ByteArray = byteArrayOf((TYPE_PINGREQ shl 4).toByte(), 0x00)

    fun encodeDisconnect(): ByteArray = byteArrayOf((TYPE_DISCONNECT shl 4).toByte(), 0x00)

    data class DecodedPublish(
        val topic: String,
        val qos: Int,
        val packetId: Int,
        val payload: ByteArray
    )

    fun decodePublishPayload(flags: Int, body: ByteArray): DecodedPublish? {
        if (body.size < 2) return null
        val qos = (flags shr 1) and 0x03
        val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        var offset = 2 + topicLen
        if (offset > body.size) return null
        val topic = String(body, 2, topicLen, Charsets.UTF_8)
        var packetId = 0
        if (qos > 0) {
            if (offset + 2 > body.size) return null
            packetId = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
            offset += 2
        }
        val payload = body.copyOfRange(offset, body.size)
        return DecodedPublish(topic = topic, qos = qos, packetId = packetId, payload = payload)
    }

    private fun writeUtf8(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write((bytes.size shr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun wrapPacket(headerByte: Int, body: ByteArray): ByteArray {
        val rem = encodeRemainingLength(body.size)
        val out = ByteArrayOutputStream(1 + rem.size + body.size)
        out.write(headerByte)
        out.write(rem)
        out.write(body)
        return out.toByteArray()
    }
}

internal data class WarmMqttSession(
    val host: String,
    val port: Int,
    val socket: SSLSocket,
    val input: BufferedInputStream,
    val output: OutputStream,
    val createdAtMs: Long
) {
    fun isUsable(nowMs: Long, maxIdleMs: Long): Boolean {
        return (nowMs - createdAtMs) <= maxIdleMs && !socket.isClosed && socket.isConnected
    }

    fun closeQuietly() {
        runCatching {
            output.write(MqttWireCodec.encodeDisconnect())
            output.flush()
        }
        runCatching { socket.close() }
    }
}

/**
 * Single-slot pre-warmed TLS + MQTT CONNACK pool so clicking "Join" or "Start Share"
 * skips DNS + TCP + TLS + MQTT CONNECT/CONNACK (~1.0-1.3s saved per connection).
 */
object MqttWarmConnectionPool {
    internal const val MAX_WARM_IDLE_MS = 25_000L
    private const val WAIT_INFLIGHT_TIMEOUT_MS = 4_500L

    private val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var readySession: WarmMqttSession? = null
    private var inFlightKey: String? = null
    private var inFlightDeferred: CompletableDeferred<WarmMqttSession?>? = null
    private var expireJob: Job? = null

    fun prewarm(
        host: String = MqttSignalingClient.DEFAULT_BROKER_HOST,
        port: Int = MqttSignalingClient.DEFAULT_BROKER_PORT
    ) {
        val key = "$host:$port"
        val now = System.currentTimeMillis()
        val deferredToRun: CompletableDeferred<WarmMqttSession?>
        synchronized(lock) {
            val existing = readySession
            if (existing != null && existing.host == host && existing.port == port &&
                existing.isUsable(now, MAX_WARM_IDLE_MS)
            ) {
                return
            }
            if (existing != null) {
                readySession = null
                poolScope.launch { existing.closeQuietly() }
            }
            if (inFlightKey == key && inFlightDeferred?.isActive == true) {
                return
            }
            val deferred = CompletableDeferred<WarmMqttSession?>()
            inFlightKey = key
            inFlightDeferred = deferred
            deferredToRun = deferred
        }

        poolScope.launch {
            val built = runCatching {
                val warmId = "fl_w_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                MqttSignalingClient.openConnectedMqttSession(host, port, warmId)
            }.getOrNull()

            var shouldCloseBuilt = false
            synchronized(lock) {
                if (inFlightDeferred === deferredToRun) {
                    inFlightDeferred = null
                    inFlightKey = null
                    if (built != null) {
                        if (deferredToRun.isCancelled) {
                            shouldCloseBuilt = true
                        } else {
                            readySession?.let { old -> poolScope.launch { old.closeQuietly() } }
                            readySession = built
                            scheduleExpirationLocked(built)
                        }
                    }
                } else if (built != null) {
                    shouldCloseBuilt = true
                }
            }
            if (shouldCloseBuilt) {
                built?.closeQuietly()
            }
            deferredToRun.complete(built)
        }
    }

    internal suspend fun takeWarmSession(host: String, port: Int): WarmMqttSession? {
        val key = "$host:$port"
        val now = System.currentTimeMillis()
        val pending: CompletableDeferred<WarmMqttSession?>?
        synchronized(lock) {
            val existing = readySession
            if (existing != null) {
                readySession = null
                expireJob?.cancel()
                expireJob = null
                if (existing.host == host && existing.port == port &&
                    existing.isUsable(now, MAX_WARM_IDLE_MS)
                ) {
                    return existing
                } else {
                    poolScope.launch { existing.closeQuietly() }
                }
            }
            pending = if (inFlightKey == key) inFlightDeferred else null
        }

        if (pending != null) {
            withTimeoutOrNull(WAIT_INFLIGHT_TIMEOUT_MS) { pending.await() }
            val afterNow = System.currentTimeMillis()
            synchronized(lock) {
                val existing = readySession
                if (existing != null && existing.host == host && existing.port == port) {
                    readySession = null
                    expireJob?.cancel()
                    expireJob = null
                    if (existing.isUsable(afterNow, MAX_WARM_IDLE_MS)) {
                        return existing
                    } else {
                        poolScope.launch { existing.closeQuietly() }
                    }
                }
            }
        }
        return null
    }

    fun releaseIdle() {
        val toClose: WarmMqttSession?
        synchronized(lock) {
            expireJob?.cancel()
            expireJob = null
            inFlightDeferred?.cancel()
            inFlightDeferred = null
            inFlightKey = null
            toClose = readySession
            readySession = null
        }
        if (toClose != null) {
            poolScope.launch { toClose.closeQuietly() }
        }
    }

    internal fun runBackgroundClose(block: () -> Unit) {
        poolScope.launch { runCatching(block) }
    }

    internal fun hasReadyWarmSessionForTest(): Boolean = synchronized(lock) {
        readySession != null
    }

    private fun scheduleExpirationLocked(session: WarmMqttSession) {
        expireJob?.cancel()
        expireJob = poolScope.launch {
            delay(MAX_WARM_IDLE_MS + 1_000L)
            var expired: WarmMqttSession? = null
            synchronized(lock) {
                if (readySession === session) {
                    readySession = null
                    expired = session
                }
            }
            expired?.closeQuietly()
        }
    }
}

/**
 * Public MQTT-over-TLS signaling client targeting ssl://broker.emqx.io:8883
 * using salted SHA-256 room topics (framelink/v1/<sha256(salt+roomCode)>).
 */
class MqttSignalingClient(
    private val roomCode: String,
    private val brokerHost: String = DEFAULT_BROKER_HOST,
    private val brokerPort: Int = DEFAULT_BROKER_PORT,
    private val autoReconnect: Boolean = false
) : SignalingClient {

    companion object {
        const val DEFAULT_BROKER_HOST = "broker.emqx.io"
        const val DEFAULT_BROKER_PORT = 8883
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val KEEP_ALIVE_SEC = 30
        private const val MAX_PACKET_BYTES = 256 * 1024

        private data class RawMqttPacket(
            val packetType: Int,
            val flags: Int,
            val body: ByteArray
        )

        internal fun openConnectedMqttSession(
            brokerHost: String,
            brokerPort: Int,
            clientId: String
        ): WarmMqttSession {
            val sslSocket = openTlsSocket(brokerHost, brokerPort)
            try {
                val input = BufferedInputStream(sslSocket.inputStream)
                val out = sslSocket.outputStream
                out.write(MqttWireCodec.encodeConnect(clientId, KEEP_ALIVE_SEC))
                out.flush()

                val connHeader = readPacketStatic(input)
                    ?: throw IOException("信令服务器断开连接（未返回 CONNACK）")
                if (connHeader.packetType != MqttWireCodec.TYPE_CONNACK ||
                    connHeader.body.size < 2 ||
                    connHeader.body[1].toInt() != 0
                ) {
                    val code = connHeader.body.getOrNull(1)?.toInt() ?: -1
                    throw IOException("公网信令服务器拒绝连接（错误码 $code）")
                }
                return WarmMqttSession(
                    host = brokerHost,
                    port = brokerPort,
                    socket = sslSocket,
                    input = input,
                    output = out,
                    createdAtMs = System.currentTimeMillis()
                )
            } catch (t: Throwable) {
                runCatching { sslSocket.close() }
                if (t is IOException) throw t
                throw IOException(t.message ?: "MQTT 握手失败", t)
            }
        }

        private fun openTlsSocket(brokerHost: String, brokerPort: Int): SSLSocket {
            val resolved = runCatching { InetAddress.getAllByName(brokerHost).toList() }
                .getOrDefault(emptyList())
            val orderedAddresses = resolved.sortedBy { if (it is Inet4Address) 0 else 1 }
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory

            if (orderedAddresses.isEmpty()) {
                return connectSingleTlsSocket(factory, brokerHost, InetSocketAddress(brokerHost, brokerPort))
            }

            var lastError: IOException? = null
            for (addr in orderedAddresses) {
                try {
                    return connectSingleTlsSocket(factory, brokerHost, InetSocketAddress(addr, brokerPort))
                } catch (e: IOException) {
                    lastError = e
                    FrameLinkLog.w(FrameLinkLog.TAG_SIG) {
                        "MQTT 尝试地址 ${LogSanitizer.maskIp(addr.hostAddress.orEmpty())}:$brokerPort 失败: ${e.message}"
                    }
                }
            }
            throw lastError ?: IOException("无法解析或连接 $brokerHost:$brokerPort")
        }

        private fun connectSingleTlsSocket(
            factory: SSLSocketFactory,
            brokerHost: String,
            endpoint: InetSocketAddress
        ): SSLSocket {
            val ssl = factory.createSocket() as SSLSocket
            try {
                ssl.tcpNoDelay = true
                ssl.soTimeout = CONNECT_TIMEOUT_MS
                val params = ssl.sslParameters
                params.serverNames = listOf(SNIHostName(brokerHost))
                ssl.sslParameters = params
                ssl.connect(endpoint, CONNECT_TIMEOUT_MS)
                ssl.startHandshake()
                ssl.soTimeout = (KEEP_ALIVE_SEC * 2 + 10) * 1000
                return ssl
            } catch (t: Throwable) {
                runCatching { ssl.close() }
                if (t is IOException) throw t
                throw IOException(t.message ?: "TLS 握手失败", t)
            }
        }

        private fun readPacketStatic(input: InputStream): RawMqttPacket? {
            val first = input.read()
            if (first == -1) return null
            val packetType = (first ushr 4) and 0x0F
            val flags = first and 0x0F
            val remaining = MqttWireCodec.readRemainingLength(input)
            if (remaining < 0 || remaining > MAX_PACKET_BYTES) {
                throw IOException("MQTT packet exceeds limit: $remaining")
            }
            val body = ByteArray(remaining)
            var offset = 0
            while (offset < remaining) {
                val n = input.read(body, offset, remaining - offset)
                if (n == -1) throw EOFException("Unexpected EOF in MQTT packet body")
                offset += n
            }
            return RawMqttPacket(packetType, flags, body)
        }
    }

    val topic: String = RoomTopicBuilder.saltedTopicForRoom(roomCode)
    val localSessionId: String = UUID.randomUUID().toString().replace("-", "").take(16)

    private val closed = AtomicBoolean(false)
    private val packetIdSeq = AtomicInteger(1)
    private val writeLock = Any()

    private var scope: CoroutineScope? = null
    private var readerJob: Job? = null
    private var writerJob: Job? = null
    private var pingJob: Job? = null
    private var outboundQueue: Channel<ByteArray>? = null

    @Volatile
    private var socket: SSLSocket? = null
    @Volatile
    private var outputStream: OutputStream? = null
    @Volatile
    private var subscribedReady = false
    @Volatile
    private var pendingByePacket: ByteArray? = null

    override fun start(listener: SignalingListener) {
        closed.set(false)
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s

        readerJob = s.launch {
            var notifiedReadyOnce = false
            var retriedAfterStaleWarm = false
            while (isActive && !closed.get()) {
                var borrowedWarm = false
                try {
                    val warm = if (!notifiedReadyOnce && !retriedAfterStaleWarm) {
                        MqttWarmConnectionPool.takeWarmSession(brokerHost, brokerPort)
                    } else {
                        null
                    }
                    val session: WarmMqttSession = if (warm != null) {
                        borrowedWarm = true
                        FrameLinkLog.i(FrameLinkLog.TAG_SIG) {
                            "MQTT 命中预热连接: $brokerHost:$brokerPort room=$roomCode topic=${topic.take(26)}..."
                        }
                        warm
                    } else {
                        FrameLinkLog.i(FrameLinkLog.TAG_SIG) {
                            "MQTT 连接中: $brokerHost:$brokerPort room=$roomCode topic=${topic.take(26)}..."
                        }
                        val clientId = "fl_${localSessionId}_${System.currentTimeMillis() % 10000}"
                        openConnectedMqttSession(brokerHost, brokerPort, clientId)
                    }

                    socket = session.socket
                    val input = session.input
                    outputStream = session.output

                    // 2. MQTT SUBSCRIBE to salted room topic (QoS 0 for lowest signaling latency)
                    val subId = nextPacketId()
                    FrameLinkLog.d(FrameLinkLog.TAG_SIG) {
                        "MQTT CONNACK OK${if (borrowedWarm) "(warm)" else ""}, 订阅房间频道 subId=$subId qos=0"
                    }
                    writeRaw(MqttWireCodec.encodeSubscribe(subId, topic, qos = 0))

                    // Start ordered async writer & keepalive pings
                    val queue = Channel<ByteArray>(Channel.UNLIMITED)
                    outboundQueue = queue
                    writerJob?.cancel()
                    writerJob = s.launch {
                        for (frame in queue) {
                            if (closed.get()) break
                            try {
                                writeRaw(frame)
                            } catch (_: IOException) {
                                break
                            }
                        }
                    }
                    startPingLoop(s)

                    // 3. Main MQTT packet read loop
                    while (isActive && !closed.get()) {
                        val pkt = readPacket(input) ?: break
                        when (pkt.packetType) {
                            MqttWireCodec.TYPE_SUBACK -> {
                                subscribedReady = true
                                FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "MQTT 订阅就绪 ($brokerHost:$brokerPort)" }
                                if (!notifiedReadyOnce) {
                                    notifiedReadyOnce = true
                                    listener.onReady()
                                }
                            }
                            MqttWireCodec.TYPE_PUBLISH -> {
                                val pub = MqttWireCodec.decodePublishPayload(pkt.flags, pkt.body)
                                if (pub != null) {
                                    if (pub.qos == 1) {
                                        runCatching { writeRaw(MqttWireCodec.encodePubAck(pub.packetId)) }
                                    }
                                    val text = String(pub.payload, Charsets.UTF_8)
                                    val decoded = SignalingMessage.decode(text)
                                    if (decoded != null && decoded.from != localSessionId) {
                                        FrameLinkLog.d(FrameLinkLog.TAG_SIG) {
                                            "MQTT 收到 ${summarizeSignalingMessage(decoded)}"
                                        }
                                        listener.onMessage(decoded)
                                    }
                                }
                            }
                            MqttWireCodec.TYPE_PUBACK,
                            MqttWireCodec.TYPE_PINGRESP -> Unit
                        }
                    }

                    if (closed.get()) break
                    if (borrowedWarm && !subscribedReady && !retriedAfterStaleWarm) {
                        retriedAfterStaleWarm = true
                        FrameLinkLog.w(FrameLinkLog.TAG_SIG) { "预热 MQTT 连接已失效，自动回退新建连接" }
                        continue
                    }
                    FrameLinkLog.w(FrameLinkLog.TAG_SIG) {
                        "MQTT 通道断开 (autoReconnect=$autoReconnect)"
                    }
                    if (!autoReconnect) {
                        listener.onPeerDisconnected("公网信令连接已断开")
                        break
                    }
                } catch (e: Exception) {
                    if (closed.get()) break
                    if (borrowedWarm && !subscribedReady && !retriedAfterStaleWarm) {
                        retriedAfterStaleWarm = true
                        FrameLinkLog.w(FrameLinkLog.TAG_SIG) {
                            "预热 MQTT 连接异常 (${e.message ?: "eof"})，自动回退新建连接"
                        }
                        continue
                    }
                    FrameLinkLog.w(FrameLinkLog.TAG_SIG) {
                        "MQTT 异常: ${e.javaClass.simpleName}: ${e.message ?: "unknown"} (autoReconnect=$autoReconnect)"
                    }
                    if (!notifiedReadyOnce || !autoReconnect) {
                        listener.onError(
                            "无法连接公网信令服务器（$brokerHost:$brokerPort）：${e.message ?: "网络不可达"}。请检查网络连接或切回局域网直连。"
                        )
                        break
                    }
                } finally {
                    subscribedReady = false
                    pingJob?.cancel()
                    pingJob = null
                    outboundQueue?.close()
                    outboundQueue = null
                    writerJob?.cancel()
                    writerJob = null
                    closeSocketOnly()
                }

                if (autoReconnect && !closed.get()) {
                    delay(2000)
                }
            }
        }
    }

    private fun startPingLoop(parentScope: CoroutineScope) {
        pingJob?.cancel()
        pingJob = parentScope.launch {
            while (isActive && !closed.get()) {
                delay(20_000)
                if (!closed.get()) {
                    runCatching { writeRaw(MqttWireCodec.encodePingReq()) }
                }
            }
        }
    }

    override fun send(message: SignalingMessage): Boolean {
        if (closed.get() || !subscribedReady) return false
        val queue = outboundQueue ?: return false
        val stamped = message.copy(from = localSessionId)
        FrameLinkLog.d(FrameLinkLog.TAG_SIG) { "MQTT 发送 ${summarizeSignalingMessage(stamped)}" }
        val payload = SignalingMessage.encode(stamped).toByteArray(Charsets.UTF_8)
        val packet = MqttWireCodec.encodePublish(
            topic = topic,
            payload = payload,
            qos = 0,
            packetId = 0
        )
        if (message.type == SignalingMessage.TYPE_BYE) {
            pendingByePacket = packet
        }
        return queue.trySend(packet).isSuccess
    }

    private fun writeRaw(bytes: ByteArray) {
        synchronized(writeLock) {
            val out = outputStream ?: throw IOException("MQTT output stream not ready")
            out.write(bytes)
            out.flush()
            if (pendingByePacket === bytes) {
                pendingByePacket = null
            }
        }
    }

    private fun readPacket(input: InputStream): RawMqttPacket? {
        return readPacketStatic(input)
    }

    private fun nextPacketId(): Int {
        val id = packetIdSeq.getAndIncrement() and 0xFFFF
        return if (id == 0) packetIdSeq.getAndIncrement() and 0xFFFF else id
    }

    private fun closeSocketOnly(asyncGraceful: Boolean = false) {
        val byeFrame: ByteArray?
        val detachedOut: OutputStream?
        val detachedSocket: SSLSocket?
        synchronized(writeLock) {
            byeFrame = pendingByePacket
            pendingByePacket = null
            detachedOut = outputStream
            outputStream = null
            detachedSocket = socket
            socket = null
        }
        val flushAndClose: () -> Unit = {
            if (detachedOut != null) {
                if (byeFrame != null) {
                    runCatching {
                        detachedOut.write(byeFrame)
                        detachedOut.flush()
                    }
                }
                runCatching {
                    detachedOut.write(MqttWireCodec.encodeDisconnect())
                    detachedOut.flush()
                }
            }
            runCatching { detachedSocket?.close() }
        }
        if (asyncGraceful) {
            MqttWarmConnectionPool.runBackgroundClose(flushAndClose)
        } else {
            flushAndClose()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        FrameLinkLog.i(FrameLinkLog.TAG_SIG) { "MQTT 客户端关闭 room=$roomCode" }
        subscribedReady = false
        pingJob?.cancel()
        pingJob = null
        outboundQueue?.close()
        outboundQueue = null
        writerJob?.cancel()
        writerJob = null
        // Flush any unsent BYE + DISCONNECT off the caller thread so main thread never blocks
        closeSocketOnly(asyncGraceful = true)
        readerJob?.cancel()
        readerJob = null
        scope?.cancel()
        scope = null
    }

    private fun summarizeSignalingMessage(msg: SignalingMessage): String {
        return when (msg.type) {
            SignalingMessage.TYPE_ICE -> "ice mid=${msg.sdpMid ?: "-"} ${LogSanitizer.summarizeIceCandidate(msg.candidate.orEmpty())}"
            SignalingMessage.TYPE_OFFER -> "offer sdpLen=${msg.sdp?.length ?: 0}${if (msg.iceRestart == true) " iceRestart=true" else ""}"
            SignalingMessage.TYPE_ANSWER -> "answer sdpLen=${msg.sdp?.length ?: 0}"
            SignalingMessage.TYPE_ICE_RESTART -> "ice_restart reason=${msg.reason ?: "-"}"
            SignalingMessage.TYPE_JOIN -> "join dev=${msg.deviceName ?: "-"} h265=${msg.supportsH265}"
            SignalingMessage.TYPE_ROOM_ACK -> "room_ack codec=${msg.codec ?: "-"} dev=${msg.deviceName ?: "-"}"
            SignalingMessage.TYPE_BYE -> "bye reason=${msg.reason ?: "-"}"
            SignalingMessage.TYPE_ERROR -> "error code=${msg.errorCode ?: "-"} reason=${msg.reason ?: "-"}"
            else -> msg.type
        }
    }
}
