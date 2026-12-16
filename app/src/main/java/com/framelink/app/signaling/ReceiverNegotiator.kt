package com.framelink.app.signaling

import com.framelink.app.model.StreamConfig
import com.framelink.app.model.TargetReceiverType
import com.framelink.app.model.VideoCodecPreference

sealed class ReceiverCheckResult {
    data class Matched(
        val negotiatedCodec: VideoCodecPreference,
        val fallbackNotice: String?
    ) : ReceiverCheckResult()

    data class Mismatched(
        val viewerErrorMessage: String,
        val senderWarningMessage: String
    ) : ReceiverCheckResult()
}

/**
 * Pure receiver-type and codec negotiation check shared between SenderWebRtcSession
 * and unit tests so mismatched receiver types produce clear, actionable guidance on both ends.
 */
object ReceiverNegotiator {

    fun evaluateJoin(
        config: StreamConfig,
        viewerClientTypeRaw: String?,
        viewerSupportsH265: Boolean,
        senderSupportsH265: Boolean
    ): ReceiverCheckResult {
        val actualViewer = TargetReceiverType.fromWire(viewerClientTypeRaw) ?: TargetReceiverType.ANDROID
        val expected = config.targetReceiver

        if (actualViewer != expected) {
            return if (expected == TargetReceiverType.ANDROID && actualViewer == TargetReceiverType.WEB) {
                ReceiverCheckResult.Mismatched(
                    viewerErrorMessage = "房主当前建房选择的是「安卓接收端」（${config.codec.label}），网页端无法直接接入。\n请房主停止共享后改选「网页接收端」再重新开始共享。",
                    senderWarningMessage = "检测到网页端尝试加入，但当前选的是「安卓接收端」；请停止共享后改选「网页接收端」再开播。"
                )
            } else {
                ReceiverCheckResult.Mismatched(
                    viewerErrorMessage = "房主当前建房选择的是「网页接收端」（强制 H.264 网页参数），安卓端暂不能接入此房间。\n请房主停止共享后改选「安卓接收端」再重新开始共享。",
                    senderWarningMessage = "检测到安卓端尝试加入，但当前选的是「网页接收端」；请停止共享后改选「安卓接收端」再开播。"
                )
            }
        }

        if (expected == TargetReceiverType.WEB) {
            return ReceiverCheckResult.Matched(
                negotiatedCodec = VideoCodecPreference.H264,
                fallbackNotice = null
            )
        }

        // Android receiver: freely negotiate H.264 or H.265 with clean hardware fallback
        if (config.codec == VideoCodecPreference.H265) {
            if (!senderSupportsH265) {
                return ReceiverCheckResult.Matched(
                    negotiatedCodec = VideoCodecPreference.H264,
                    fallbackNotice = "本机暂不支持 WebRTC 硬件 H.265 编码，已自动回退至 H.264"
                )
            }
            if (!viewerSupportsH265) {
                return ReceiverCheckResult.Matched(
                    negotiatedCodec = VideoCodecPreference.H264,
                    fallbackNotice = "安卓观看端不支持硬件 H.265 解码，已自动回退至 H.264"
                )
            }
            return ReceiverCheckResult.Matched(
                negotiatedCodec = VideoCodecPreference.H265,
                fallbackNotice = null
            )
        }

        return ReceiverCheckResult.Matched(
            negotiatedCodec = VideoCodecPreference.H264,
            fallbackNotice = null
        )
    }
}
