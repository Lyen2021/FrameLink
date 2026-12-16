package com.framelink.app.signaling

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Unified signaling abstraction decoupled from the underlying transport.
 * Stage 1 LAN WebSocket, Stage 2 EMQX public MQTT, or future Supabase / Cloudflare Workers
 * backends all implement this single interface.
 */
interface SignalingListener {
    fun onReady()
    fun onPeerConnected() = Unit
    fun onMessage(message: SignalingMessage)
    fun onPeerDisconnected(reason: String) = Unit
    fun onError(reason: String)
}

interface SignalingClient {
    fun start(listener: SignalingListener)
    fun send(message: SignalingMessage): Boolean
    fun close()
}

object RoomTopicBuilder {
    private const val TOPIC_PREFIX = "framelink/v1/"
    private const val TOPIC_SALT = "FrameLink#2026!P2P@EmqxSignaling#v1:"
    private val secureRandom = SecureRandom()

    fun generateRoomCode(): String {
        val num = 100_000 + secureRandom.nextInt(900_000)
        return num.toString()
    }

    fun normalizeRoomCode(raw: String): String {
        return raw.filter { it.isDigit() }.take(6)
    }

    fun isValidRoomCode(code: String): Boolean {
        return code.length == 6 && code.all { it.isDigit() }
    }

    /**
     * Generates a salted SHA-256 topic: framelink/v1/<sha256(salt + 6-digit room code)>
     * to prevent casual scanning or topic collision on public MQTT brokers.
     */
    fun saltedTopicForRoom(roomCode: String, salt: String = TOPIC_SALT): String {
        val clean = normalizeRoomCode(roomCode)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((salt + clean).toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return TOPIC_PREFIX + hex.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
