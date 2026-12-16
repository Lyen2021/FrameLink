package com.framelink.app.signaling

import android.os.Build
import com.framelink.app.model.DiscoveredPeer
import com.framelink.app.model.SenderState
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

private data class DiscoveryBeaconPayload(
    val app: String = "FrameLink",
    val name: String,
    val ip: String,
    val port: Int,
    val resolution: String,
    val fps: Int,
    val bitrateMbps: Int
)

class LanDiscoveryBroadcaster {
    private val gson = Gson()
    private var scope: CoroutineScope? = null
    private var job: Job? = null

    @Volatile
    private var currentResolutionLabel: String = "1080p"
    @Volatile
    private var currentFps: Int = 60
    @Volatile
    private var currentBitrateMbps: Int = 8

    fun updateMeta(resolutionLabel: String, fps: Int, bitrateMbps: Int) {
        currentResolutionLabel = resolutionLabel
        currentFps = fps
        currentBitrateMbps = bitrateMbps
    }

    fun start(wsPort: Int) {
        stop()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        job = s.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply { broadcast = true }
                while (isActive) {
                    val ip = NetworkUtils.findLocalLanIpv4()
                    if (ip.isNotBlank()) {
                        val payload = DiscoveryBeaconPayload(
                            name = deviceName,
                            ip = ip,
                            port = wsPort,
                            resolution = currentResolutionLabel,
                            fps = currentFps,
                            bitrateMbps = currentBitrateMbps
                        )
                        val bytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
                        for (addr in NetworkUtils.findBroadcastAddresses()) {
                            runCatching {
                                socket.send(
                                    DatagramPacket(bytes, bytes.size, addr, SenderState.DISCOVERY_UDP_PORT)
                                )
                            }
                        }
                    }
                    delay(1500)
                }
            } catch (_: Exception) {
                // Ignore UDP errors on restricted networks
            } finally {
                runCatching { socket?.close() }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        scope?.cancel()
        scope = null
    }
}

class LanDiscoveryListener(
    private val onPeersChanged: (List<DiscoveredPeer>) -> Unit
) {
    private val gson = Gson()
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var socket: DatagramSocket? = null

    fun start() {
        stop()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        job = s.launch {
            val peers = LinkedHashMap<String, DiscoveredPeer>()
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                    bind(InetSocketAddress(SenderState.DISCOVERY_UDP_PORT))
                }
                socket = sock
                val buf = ByteArray(1024)
                while (isActive) {
                    var changed = false
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val payload = runCatching {
                            gson.fromJson(text, DiscoveryBeaconPayload::class.java)
                        }.getOrNull()
                        if (payload != null && payload.app == "FrameLink" && payload.ip.isNotBlank()) {
                            val key = "${payload.ip}:${payload.port}"
                            val peer = DiscoveredPeer(
                                deviceName = payload.name.ifBlank { "FrameLink 发送端" },
                                ip = payload.ip,
                                port = payload.port,
                                resolutionLabel = payload.resolution,
                                fps = payload.fps,
                                bitrateMbps = payload.bitrateMbps,
                                lastSeenMs = System.currentTimeMillis()
                            )
                            val prev = peers.put(key, peer)
                            if (prev == null ||
                                prev.bitrateMbps != peer.bitrateMbps ||
                                prev.fps != peer.fps ||
                                prev.resolutionLabel != peer.resolutionLabel
                            ) {
                                changed = true
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // Normal timeout to prune stale peers
                    }

                    val now = System.currentTimeMillis()
                    val removed = peers.entries.removeAll { (_, v) -> now - v.lastSeenMs > 5000L }
                    if (changed || removed) {
                        onPeersChanged(peers.values.toList())
                    }
                }
            } catch (_: Exception) {
                // Socket closed or port unavailable; manual IP entry still works
            } finally {
                runCatching { socket?.close() }
                socket = null
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        job?.cancel()
        job = null
        scope?.cancel()
        scope = null
    }
}
