package com.framelink.app.signaling

import com.framelink.app.model.StreamConfig
import com.framelink.app.model.VideoCodecPreference

data class CodecNegotiationResult(
    val negotiatedCodec: VideoCodecPreference,
    val fallbackNotice: String? = null
)

/**
 * Pure Android-to-Android video codec negotiation shared between SenderWebRtcSession
 * and unit tests: uses H.265 as primary codec when hardware-supported on both ends,
 * and falls back smoothly to H.264 otherwise.
 */
object ReceiverNegotiator {

    fun negotiateCodec(
        config: StreamConfig,
        viewerSupportsH265: Boolean,
        senderSupportsH265: Boolean
    ): CodecNegotiationResult {
        if (config.codec == VideoCodecPreference.H265) {
            if (!senderSupportsH265) {
                return CodecNegotiationResult(
                    negotiatedCodec = VideoCodecPreference.H264,
                    fallbackNotice = "本机暂不支持 WebRTC 硬件 H.265 编码，已自动回退至 H.264"
                )
            }
            if (!viewerSupportsH265) {
                return CodecNegotiationResult(
                    negotiatedCodec = VideoCodecPreference.H264,
                    fallbackNotice = "观看端暂不支持硬件 H.265 解码，已自动回退至 H.264"
                )
            }
            return CodecNegotiationResult(
                negotiatedCodec = VideoCodecPreference.H265,
                fallbackNotice = null
            )
        }

        return CodecNegotiationResult(
            negotiatedCodec = VideoCodecPreference.H264,
            fallbackNotice = null
        )
    }
}
