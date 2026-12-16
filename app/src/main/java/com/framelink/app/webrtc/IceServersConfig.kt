package com.framelink.app.webrtc

import org.webrtc.PeerConnection

/**
 * Pure P2P STUN list (domestic + international). Strictly NO TURN relay servers.
 */
object IceServersConfig {

    val PUBLIC_STUN_URLS: List<String> = listOf(
        "stun:stun.miwifi.com:3478",
        "stun:stun.chat.bilibili.com:3478",
        "stun:stun.qq.com:3478",
        "stun:stun.cloudflare.com:3478",
        "stun:stun.l.google.com:19302"
    )

    fun publicStunIceServers(): List<PeerConnection.IceServer> {
        return PUBLIC_STUN_URLS.map { url ->
            PeerConnection.IceServer.builder(url).createIceServer()
        }
    }
}
