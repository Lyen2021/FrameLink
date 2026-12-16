package com.framelink.app.signaling

import com.google.gson.Gson

data class SignalingMessage(
    val type: String,
    val from: String? = null,
    val role: String? = null,
    val sdp: String? = null,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null,
    val candidate: String? = null,
    val room: String? = null,
    val reason: String? = null,
    val errorCode: String? = null,
    val deviceName: String? = null,
    val clientType: String? = null,
    val targetReceiver: String? = null,
    val codec: String? = null,
    val supportsH265: Boolean? = null,
    val iceRestart: Boolean? = null
) {
    companion object {
        const val TYPE_JOIN = "join"
        const val TYPE_ROOM_ACK = "room_ack"
        const val TYPE_OFFER = "offer"
        const val TYPE_ANSWER = "answer"
        const val TYPE_ICE = "ice"
        const val TYPE_ICE_RESTART = "ice_restart"
        const val TYPE_BYE = "bye"
        const val TYPE_ERROR = "error"

        const val ROLE_SENDER = "sender"
        const val ROLE_VIEWER = "viewer"

        const val CLIENT_ANDROID = "android"
        const val CLIENT_WEB = "web"

        const val ERROR_RECEIVER_MISMATCH = "receiver_mismatch"

        private val gson = Gson()

        fun join(
            deviceName: String,
            room: String? = null,
            supportsH265: Boolean = false,
            clientType: String = CLIENT_ANDROID
        ): SignalingMessage = SignalingMessage(
            type = TYPE_JOIN,
            role = ROLE_VIEWER,
            deviceName = deviceName,
            room = room,
            clientType = clientType,
            supportsH265 = supportsH265
        )

        fun roomAck(
            deviceName: String,
            room: String? = null,
            targetReceiver: String? = null,
            codec: String? = null
        ): SignalingMessage =
            SignalingMessage(
                type = TYPE_ROOM_ACK,
                role = ROLE_SENDER,
                deviceName = deviceName,
                room = room,
                targetReceiver = targetReceiver,
                codec = codec
            )

        fun offer(
            sdp: String,
            iceRestart: Boolean = false,
            codec: String? = null,
            targetReceiver: String? = null
        ): SignalingMessage =
            SignalingMessage(
                type = TYPE_OFFER,
                role = ROLE_SENDER,
                sdp = sdp,
                codec = codec,
                targetReceiver = targetReceiver,
                iceRestart = if (iceRestart) true else null
            )

        fun answer(sdp: String): SignalingMessage =
            SignalingMessage(type = TYPE_ANSWER, role = ROLE_VIEWER, sdp = sdp)

        fun ice(sdpMid: String?, sdpMLineIndex: Int, candidate: String): SignalingMessage =
            SignalingMessage(
                type = TYPE_ICE,
                sdpMid = sdpMid,
                sdpMLineIndex = sdpMLineIndex,
                candidate = candidate
            )

        fun iceRestart(reason: String = "ice_disconnected"): SignalingMessage =
            SignalingMessage(
                type = TYPE_ICE_RESTART,
                role = ROLE_VIEWER,
                reason = reason,
                iceRestart = true
            )

        fun bye(reason: String? = null): SignalingMessage =
            SignalingMessage(type = TYPE_BYE, reason = reason)

        fun error(
            reason: String,
            errorCode: String? = null,
            targetReceiver: String? = null,
            codec: String? = null
        ): SignalingMessage =
            SignalingMessage(
                type = TYPE_ERROR,
                role = ROLE_SENDER,
                reason = reason,
                errorCode = errorCode,
                targetReceiver = targetReceiver,
                codec = codec
            )

        fun encode(message: SignalingMessage): String = gson.toJson(message)

        fun decode(raw: String): SignalingMessage? = runCatching {
            val parsed = gson.fromJson(raw, SignalingMessage::class.java)
            if (parsed != null && !parsed.type.isNullOrBlank()) parsed else null
        }.getOrNull()
    }
}
