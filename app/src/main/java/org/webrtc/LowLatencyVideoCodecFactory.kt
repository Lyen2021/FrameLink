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

internal enum class LowLatencyFormatTier(val label: String) {
    FULL("maxB=0+priority=0+lowLatency=1+latency=0"),
    LOW_LATENCY_NO_BFRAME("maxB=0+priority=0+lowLatency=1"),
    NO_BFRAME_PRIORITY("maxB=0+priority=0"),
    DECODER_LOW_LATENCY("lowLatency=1+priority=0"),
    DECODER_PRIORITY_ONLY("priority=0"),
    ORIGINAL("original")
}

internal object LowLatencyFormatTuner {
    fun encoderTiersForApi(sdkInt: Int): List<LowLatencyFormatTier> {
        return when {
            sdkInt >= Build.VERSION_CODES.R -> listOf(
                LowLatencyFormatTier.FULL,
                LowLatencyFormatTier.LOW_LATENCY_NO_BFRAME,
                LowLatencyFormatTier.NO_BFRAME_PRIORITY,
                LowLatencyFormatTier.ORIGINAL
            )
            sdkInt >= Build.VERSION_CODES.Q -> listOf(
                LowLatencyFormatTier.NO_BFRAME_PRIORITY,
                LowLatencyFormatTier.ORIGINAL
            )
            else -> listOf(LowLatencyFormatTier.ORIGINAL)
        }
    }

    fun decoderTiersForApi(sdkInt: Int): List<LowLatencyFormatTier> {
        return when {
            sdkInt >= Build.VERSION_CODES.R -> listOf(
                LowLatencyFormatTier.DECODER_LOW_LATENCY,
                LowLatencyFormatTier.DECODER_PRIORITY_ONLY,
                LowLatencyFormatTier.ORIGINAL
            )
            else -> listOf(
                LowLatencyFormatTier.DECODER_PRIORITY_ONLY,
                LowLatencyFormatTier.ORIGINAL
            )
        }
    }

    fun applyTier(source: MediaFormat, tier: LowLatencyFormatTier): MediaFormat {
        if (tier == LowLatencyFormatTier.ORIGINAL) return source
        val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaFormat(source)
        } else {
            source
        }
        when (tier) {
            LowLatencyFormatTier.FULL -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    copy.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    copy.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    copy.setInteger(MediaFormat.KEY_LATENCY, 0)
                }
            }
            LowLatencyFormatTier.LOW_LATENCY_NO_BFRAME -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    copy.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    copy.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }
            LowLatencyFormatTier.NO_BFRAME_PRIORITY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    copy.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            LowLatencyFormatTier.DECODER_LOW_LATENCY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    copy.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            LowLatencyFormatTier.DECODER_PRIORITY_ONLY -> {
                copy.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            LowLatencyFormatTier.ORIGINAL -> Unit
        }
        return copy
    }
}

private class LowLatencyMediaCodecWrapperFactory(
    private val isEncoder: Boolean
) : MediaCodecWrapperFactory {
    private val delegate = MediaCodecWrapperFactoryImpl()

    @Throws(IOException::class)
    override fun createByCodecName(name: String): MediaCodecWrapper {
        return LowLatencyMediaCodecWrapper(
            factory = delegate,
            initialDelegate = delegate.createByCodecName(name),
            codecName = name,
            isEncoder = isEncoder
        )
    }
}

private class LowLatencyMediaCodecWrapper(
    private val factory: MediaCodecWrapperFactory,
    initialDelegate: MediaCodecWrapper,
    private val codecName: String,
    private val isEncoder: Boolean
) : MediaCodecWrapper {

    @Volatile
    private var delegate: MediaCodecWrapper = initialDelegate

    override fun configure(
        format: MediaFormat,
        surface: Surface?,
        crypto: android.media.MediaCrypto?,
        flags: Int
    ) {
        val tiers = if (isEncoder) {
            LowLatencyFormatTuner.encoderTiersForApi(Build.VERSION.SDK_INT)
        } else {
            LowLatencyFormatTuner.decoderTiersForApi(Build.VERSION.SDK_INT)
        }
        val roleLabel = if (isEncoder) "编码器" else "解码器"
        var lastError: Throwable? = null
        for ((idx, tier) in tiers.withIndex()) {
            val candidate = LowLatencyFormatTuner.applyTier(format, tier)
            try {
                delegate.configure(candidate, surface, crypto, flags)
                FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                    "MediaCodec $roleLabel($codecName) 低延迟配置生效: ${tier.label}"
                }
                return
            } catch (t: Throwable) {
                lastError = t
                if (tier != LowLatencyFormatTier.ORIGINAL) {
                    FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                        "MediaCodec $roleLabel($codecName) 不接受 ${tier.label}，重建实例并降级重试: ${t.message}"
                    }
                }
                // Recreate a clean MediaCodec instance before the next tier so an errored codec state never poisons retries
                if (idx < tiers.lastIndex) {
                    runCatching { delegate.release() }
                    delegate = factory.createByCodecName(codecName)
                }
            }
        }
        if (lastError != null) throw lastError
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

/**
 * Hardware-preferred video encoder factory supporting H.265 (HEVC) and H.264 High Profile
 * with low-latency MediaCodec configuration (KEY_MAX_B_FRAMES=0, KEY_LOW_LATENCY=1, KEY_PRIORITY=0)
 * and zero-copy EGL Surface input.
 */
class LowLatencyHardwareVideoEncoderFactory(
    eglContext: EglBase.Context
) : VideoEncoderFactory {

    companion object {
        private const val PERIODIC_KEY_FRAME_INTERVAL_S = 3600
        private const val FORCE_KEY_FRAME_INTERVAL_MS = 0
    }

    private val sharedContext: EglBase14.Context? = eglContext as? EglBase14.Context
    private val wrapperFactory: MediaCodecWrapperFactory = LowLatencyMediaCodecWrapperFactory(isEncoder = true)
    private val hardwareFactory = HardwareVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8Encoder = */ false,
        /* enableH264HighProfile = */ true
    )
    private val fallbackFactory = DefaultVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8Encoder = */ false,
        /* enableH264HighProfile = */ true
    )

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val mimeType = resolveTargetMime(info.name)
        if (mimeType != null) {
            val hwInfo = findHardwareCodec(mimeType.mimeType(), requireEncoder = true)
            if (hwInfo != null) {
                val caps = runCatching { hwInfo.getCapabilitiesForType(mimeType.mimeType()) }.getOrNull()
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
                        val validProfile = if (mimeType == VideoCodecMimeType.H264) {
                            val isHigh = H264Utils.isSameH264Profile(
                                info.params,
                                MediaCodecUtils.getCodecProperties(mimeType, true)
                            )
                            val isBase = H264Utils.isSameH264Profile(
                                info.params,
                                MediaCodecUtils.getCodecProperties(mimeType, false)
                            )
                            isHigh || isBase
                        } else {
                            true
                        }
                        if (validProfile) {
                            return HardwareVideoEncoder(
                                wrapperFactory,
                                hwInfo.name,
                                mimeType,
                                surfaceColor,
                                yuvColor,
                                info.params,
                                PERIODIC_KEY_FRAME_INTERVAL_S,
                                FORCE_KEY_FRAME_INTERVAL_MS,
                                BaseBitrateAdjuster(),
                                sharedContext
                            )
                        }
                    }
                }
            }
        }
        return hardwareFactory.createEncoder(info) ?: fallbackFactory.createEncoder(info)
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val hw = hardwareFactory.supportedCodecs
        return if (hw.isNotEmpty()) hw else fallbackFactory.supportedCodecs
    }
}

/**
 * Hardware-preferred video decoder factory supporting H.265 (HEVC) and H.264 with
 * low-latency MediaCodec configuration (KEY_LOW_LATENCY=1, KEY_PRIORITY=0) and
 * zero-copy EGL texture output.
 */
class LowLatencyHardwareVideoDecoderFactory(
    private val eglContext: EglBase.Context
) : VideoDecoderFactory {

    private val wrapperFactory: MediaCodecWrapperFactory = LowLatencyMediaCodecWrapperFactory(isEncoder = false)
    private val fallbackFactory: VideoDecoderFactory = DefaultVideoDecoderFactory(eglContext)

    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? {
        val mimeType = resolveTargetMime(info.name)
        if (mimeType != null) {
            val hwInfo = findHardwareCodec(mimeType.mimeType(), requireEncoder = false)
            if (hwInfo != null) {
                val caps = runCatching { hwInfo.getCapabilitiesForType(mimeType.mimeType()) }.getOrNull()
                val colorFormat = caps?.let {
                    MediaCodecUtils.selectColorFormat(MediaCodecUtils.DECODER_COLOR_FORMATS, it)
                }
                if (colorFormat != null) {
                    return AndroidVideoDecoder(
                        wrapperFactory,
                        hwInfo.name,
                        mimeType,
                        colorFormat,
                        eglContext
                    )
                }
            }
        }
        return fallbackFactory.createDecoder(info)
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        return fallbackFactory.supportedCodecs
    }
}

private fun resolveTargetMime(codecName: String): VideoCodecMimeType? {
    return when {
        codecName.equals("H265", ignoreCase = true) || codecName.equals("HEVC", ignoreCase = true) ->
            VideoCodecMimeType.H265
        codecName.equals("H264", ignoreCase = true) ->
            VideoCodecMimeType.H264
        else -> null
    }
}

private fun findHardwareCodec(mime: String, requireEncoder: Boolean): MediaCodecInfo? {
    val list = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
    }.getOrNull() ?: return null

    val candidates = list.filter { info ->
        if (info.isEncoder != requireEncoder) return@filter false
        if (!isHardwareAcceleratedCodec(info)) return@filter false
        val lowerName = info.name.lowercase()
        // Never select DRM .secure codecs or constant-quality (.cq) photo encoders
        if (lowerName.contains(".secure") || lowerName.endsWith(".cq") || lowerName.contains(".cq.")) {
            return@filter false
        }
        info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
    }
    if (candidates.isEmpty()) return null

    if (!requireEncoder && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        // Prefer decoders that explicitly advertise FEATURE_LowLatency (e.g. c2.qti.hevc.decoder.low_latency)
        val lowLatencyPreferred = candidates.firstOrNull { info ->
            val supportsFeature = runCatching {
                info.getCapabilitiesForType(mime)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            }.getOrDefault(false)
            supportsFeature && info.name.contains("low_latency", ignoreCase = true)
        } ?: candidates.firstOrNull { info ->
            runCatching {
                info.getCapabilitiesForType(mime)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            }.getOrDefault(false)
        }
        if (lowLatencyPreferred != null) return lowLatencyPreferred
    }

    return candidates.firstOrNull()
}

private fun isHardwareAcceleratedCodec(info: MediaCodecInfo): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        return info.isHardwareAccelerated && !info.isSoftwareOnly
    }
    val lower = info.name.lowercase()
    return !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
}
