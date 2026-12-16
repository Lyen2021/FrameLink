package org.webrtc

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Surface
import com.framelink.app.logging.FrameLinkLog
import java.io.IOException
import java.nio.ByteBuffer

/**
 * H.264-only hardware video encoder factory tuned for ultra-low-latency game streaming
 * across Android and iOS Safari / Web viewers:
 * 1. Exposes H.264 Constrained Baseline (42e01f) ONLY — no H.265/VP8/VP9/AV1, and no
 *    High Profile B-slice reordering delay.
 * 2. Intercepts MediaCodec.configure() to enforce KEY_MAX_B_FRAMES = 0 (API 29+),
 *    KEY_PRIORITY = 0 (realtime), and KEY_LATENCY = 0 (API 30+, with graceful fallback
 *    if a vendor MediaCodec rejects optional low-latency keys).
 */
class LowLatencyH264EncoderFactory(
    eglContext: EglBase.Context
) : VideoEncoderFactory {

    companion object {
        private const val PERIODIC_KEY_FRAME_INTERVAL_S = 20
        private const val FORCE_KEY_FRAME_INTERVAL_MS = 0
        private const val MIME_H264 = "video/avc"
    }

    private val sharedContext: EglBase14.Context? = eglContext as? EglBase14.Context
    private val wrapperFactory: MediaCodecWrapperFactory = LowLatencyMediaCodecWrapperFactory()
    private val fallbackFactory: VideoEncoderFactory = DefaultVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8Encoder = */ false,
        /* enableH264HighProfile = */ false
    )

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        if (!info.name.equals("H264", ignoreCase = true)) return null

        val hwInfo = findHardwareH264Encoder()
        if (hwInfo != null) {
            val caps = runCatching { hwInfo.getCapabilitiesForType(MIME_H264) }.getOrNull()
            if (caps != null) {
                val surfaceColor = MediaCodecUtils.selectColorFormat(
                    MediaCodecUtils.TEXTURE_COLOR_FORMATS,
                    caps
                )
                val yuvColor = MediaCodecUtils.selectColorFormat(
                    MediaCodecUtils.ENCODER_COLOR_FORMATS,
                    caps
                )
                if (surfaceColor != null && yuvColor != null) {
                    val baselineParams = MediaCodecUtils.getCodecProperties(
                        VideoCodecMimeType.H264,
                        /* highProfile = */ false
                    )
                    FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                        "启用低延迟硬件 H.264 编码器: ${hwInfo.name} (maxBFrames=0, Constrained Baseline 42e01f)"
                    }
                    return HardwareVideoEncoder(
                        wrapperFactory,
                        hwInfo.name,
                        VideoCodecMimeType.H264,
                        surfaceColor,
                        yuvColor,
                        baselineParams,
                        PERIODIC_KEY_FRAME_INTERVAL_S,
                        FORCE_KEY_FRAME_INTERVAL_MS,
                        BaseBitrateAdjuster(),
                        sharedContext
                    )
                }
            }
        }

        FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
            "未匹配到自定义硬件 H.264 编码器，回退至默认 H.264 编码器（关 High Profile）"
        }
        return fallbackFactory.createEncoder(info)
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val hwInfo = findHardwareH264Encoder()
        if (hwInfo != null) {
            val params = MediaCodecUtils.getCodecProperties(
                VideoCodecMimeType.H264,
                /* highProfile = */ false
            )
            return arrayOf(VideoCodecInfo(VideoCodecMimeType.H264.name, params, emptyList()))
        }
        val fallbackH264 = fallbackFactory.supportedCodecs.filter {
            it.name.equals("H264", ignoreCase = true)
        }
        return fallbackH264.toTypedArray()
    }

    private fun findHardwareH264Encoder(): MediaCodecInfo? {
        val list = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        }.getOrNull() ?: return null

        return list.firstOrNull { info ->
            info.isEncoder &&
                isHardwareAccelerated(info) &&
                info.supportedTypes.any { it.equals(MIME_H264, ignoreCase = true) }
        }
    }

    private fun isHardwareAccelerated(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        val lower = info.name.lowercase()
        return !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
    }
}

private class LowLatencyMediaCodecWrapperFactory : MediaCodecWrapperFactory {
    private val delegate = MediaCodecWrapperFactoryImpl()

    @Throws(IOException::class)
    override fun createByCodecName(name: String): MediaCodecWrapper {
        return LowLatencyMediaCodecWrapper(delegate.createByCodecName(name), name)
    }
}

private class LowLatencyMediaCodecWrapper(
    private val delegate: MediaCodecWrapper,
    private val codecName: String
) : MediaCodecWrapper {

    override fun configure(
        format: MediaFormat,
        surface: Surface?,
        crypto: android.media.MediaCrypto?,
        flags: Int
    ) {
        // Attempt 1: max-bframes=0 + realtime priority + low-latency (API 30+)
        val fullLowLatency = copyFormatWithLowLatency(format, includeLatencyKey = true)
        try {
            delegate.configure(fullLowLatency, surface, crypto, flags)
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                "MediaCodec($codecName) 低延迟配置生效: max-bframes=0 priority=0 latency=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "0" else "n/a"}"
            }
            return
        } catch (firstErr: Throwable) {
            FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                "MediaCodec($codecName) 完整低延迟键不被接受，降级重试仅关 B 帧: ${firstErr.message}"
            }
        }

        // Attempt 2: max-bframes=0 + realtime priority (without KEY_LATENCY)
        val noBFrameOnly = copyFormatWithLowLatency(format, includeLatencyKey = false)
        try {
            delegate.configure(noBFrameOnly, surface, crypto, flags)
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                "MediaCodec($codecName) 关 B 帧配置生效: max-bframes=0 priority=0"
            }
            return
        } catch (secondErr: Throwable) {
            FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                "MediaCodec($codecName) 显式关 B 帧键不被接受，回退至原始 Baseline 配置: ${secondErr.message}"
            }
        }

        // Attempt 3: original Constrained Baseline MediaFormat (already forbids B-frames by spec)
        delegate.configure(format, surface, crypto, flags)
    }

    private fun copyFormatWithLowLatency(
        source: MediaFormat,
        includeLatencyKey: Boolean
    ): MediaFormat {
        val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaFormat(source)
        } else {
            source
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copy.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (includeLatencyKey && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            copy.setInteger(MediaFormat.KEY_LATENCY, 0)
        }
        return copy
    }

    override fun start() = delegate.start()
    override fun flush() = delegate.flush()
    override fun stop() = delegate.stop()
    override fun release() = delegate.release()
    override fun dequeueInputBuffer(timeoutUs: Long): Int = delegate.dequeueInputBuffer(timeoutUs)
    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) =
        delegate.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
    override fun dequeueOutputBuffer(info: android.media.MediaCodec.BufferInfo, timeoutUs: Long): Int =
        delegate.dequeueOutputBuffer(info, timeoutUs)
    override fun releaseOutputBuffer(index: Int, render: Boolean) = delegate.releaseOutputBuffer(index, render)
    override fun getInputFormat(): MediaFormat = delegate.inputFormat
    override fun getOutputFormat(): MediaFormat = delegate.outputFormat
    override fun getOutputFormat(index: Int): MediaFormat = delegate.getOutputFormat(index)
    override fun getInputBuffer(index: Int): ByteBuffer? = delegate.getInputBuffer(index)
    override fun getOutputBuffer(index: Int): ByteBuffer? = delegate.getOutputBuffer(index)
    override fun createInputSurface(): Surface = delegate.createInputSurface()
    override fun setParameters(params: Bundle) = delegate.setParameters(params)
    override fun getCodecInfo(): MediaCodecInfo = delegate.codecInfo
}
