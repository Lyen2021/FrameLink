package com.framelink.app.webrtc

import com.google.gson.Gson

/**
 * Lightweight P2P WebRTC DataChannel control protocol ("framelink_control") for
 * real-time viewer -> sender audio mix gain control and sender -> viewer mic state sync.
 */
data class ControlChannelMessage(
    val type: String,
    val gameVolumePercent: Int? = null,
    val micVolumePercent: Int? = null,
    val senderMicActive: Boolean? = null,
    val senderInternalAudioActive: Boolean? = null
) {
    companion object {
        const val CHANNEL_LABEL = "framelink_control"
        const val TYPE_AUDIO_GAIN = "audio_gain"
        const val TYPE_AUDIO_STATE = "audio_state"

        private val gson = Gson()

        fun audioGain(gameVolumePercent: Int, micVolumePercent: Int): ControlChannelMessage =
            ControlChannelMessage(
                type = TYPE_AUDIO_GAIN,
                gameVolumePercent = gameVolumePercent.coerceIn(
                    PcmAudioMixer.MIN_VOLUME_PERCENT,
                    PcmAudioMixer.MAX_VOLUME_PERCENT
                ),
                micVolumePercent = micVolumePercent.coerceIn(
                    PcmAudioMixer.MIN_VOLUME_PERCENT,
                    PcmAudioMixer.MAX_VOLUME_PERCENT
                )
            )

        fun audioState(internalAudioActive: Boolean, micActive: Boolean): ControlChannelMessage =
            ControlChannelMessage(
                type = TYPE_AUDIO_STATE,
                senderInternalAudioActive = internalAudioActive,
                senderMicActive = micActive
            )

        fun encode(msg: ControlChannelMessage): String = gson.toJson(msg)

        fun decode(raw: String): ControlChannelMessage? = runCatching {
            val parsed = gson.fromJson(raw, ControlChannelMessage::class.java)
            if (parsed != null && !parsed.type.isNullOrBlank()) parsed else null
        }.getOrNull()
    }
}
