package com.framelink.app.webrtc

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

object VideoCodecCapability {

    private const val MIME_HEVC = "video/hevc"

    fun supportsHardwareH265Encode(): Boolean {
        return hasHardwareCodec(MIME_HEVC, requireEncoder = true)
    }

    fun supportsHardwareH265Decode(): Boolean {
        return hasHardwareCodec(MIME_HEVC, requireEncoder = false)
    }

    private fun hasHardwareCodec(mime: String, requireEncoder: Boolean): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            list.any { info ->
                info.isEncoder == requireEncoder &&
                    isHardwareAccelerated(info) &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    private fun isHardwareAccelerated(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
    }
}
