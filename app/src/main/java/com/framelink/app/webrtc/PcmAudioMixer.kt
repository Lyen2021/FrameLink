package com.framelink.app.webrtc

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pure PCM16 little-endian audio mixer that blends stereo internal playback audio
 * with mono microphone samples cleanly using:
 * 1. Per-sample linear gain ramping across each 10ms frame (eliminates clicks/zipper noise
 *    when the viewer drags volume sliders rapidly between 0% and 150%);
 * 2. Soft-knee headroom limiting above 85% full scale (prevents harsh clipping or 16-bit
 *    wrap-around distortion even when boosting to 150%).
 */
object PcmAudioMixer {

    const val MIN_VOLUME_PERCENT = 0
    const val MAX_VOLUME_PERCENT = 150
    const val DEFAULT_VOLUME_PERCENT = 100

    fun percentToGain(percent: Int): Float {
        return percent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT) / 100f
    }

    fun mixStereoWithMonoInPlace(
        stereoBuffer: ByteBuffer,
        monoMicSamples: ShortArray,
        monoSampleCount: Int,
        startGameGain: Float = 1.0f,
        endGameGain: Float = startGameGain,
        startMicGain: Float = 1.0f,
        endMicGain: Float = startMicGain
    ) {
        val totalBytes = stereoBuffer.capacity()
        val stereoFrames = totalBytes / 4
        if (stereoFrames <= 0) return

        val ordered = stereoBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val invFrames = if (stereoFrames > 1) 1f / (stereoFrames - 1) else 0f

        for (i in 0 until stereoFrames) {
            val t = i * invFrames
            val gGain = startGameGain + (endGameGain - startGameGain) * t
            val mGain = startMicGain + (endMicGain - startMicGain) * t

            val byteIndex = i * 4
            val leftGame = ordered.getShort(byteIndex).toFloat() * gGain
            val rightGame = ordered.getShort(byteIndex + 2).toFloat() * gGain
            val mic = if (i < monoSampleCount) monoMicSamples[i].toFloat() * mGain else 0f

            ordered.putShort(byteIndex, softLimitPcm16(leftGame + mic))
            ordered.putShort(byteIndex + 2, softLimitPcm16(rightGame + mic))
        }
    }

    fun scaleStereoInPlace(
        stereoBuffer: ByteBuffer,
        startGameGain: Float,
        endGameGain: Float = startGameGain
    ) {
        // Fast path: unity gain requires zero work
        if (startGameGain == 1.0f && endGameGain == 1.0f) return

        val totalBytes = stereoBuffer.capacity()
        val stereoFrames = totalBytes / 4
        if (stereoFrames <= 0) return

        val ordered = stereoBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (startGameGain == 0f && endGameGain == 0f) {
            for (i in 0 until stereoFrames) {
                val byteIndex = i * 4
                ordered.putShort(byteIndex, 0)
                ordered.putShort(byteIndex + 2, 0)
            }
            return
        }

        val invFrames = if (stereoFrames > 1) 1f / (stereoFrames - 1) else 0f
        for (i in 0 until stereoFrames) {
            val gGain = startGameGain + (endGameGain - startGameGain) * (i * invFrames)
            val byteIndex = i * 4
            ordered.putShort(byteIndex, softLimitPcm16(ordered.getShort(byteIndex).toFloat() * gGain))
            ordered.putShort(byteIndex + 2, softLimitPcm16(ordered.getShort(byteIndex + 2).toFloat() * gGain))
        }
    }

    fun writeMonoAsStereo(
        stereoBuffer: ByteBuffer,
        monoMicSamples: ShortArray,
        monoSampleCount: Int,
        startMicGain: Float = 1.0f,
        endMicGain: Float = startMicGain
    ) {
        val totalBytes = stereoBuffer.capacity()
        val stereoFrames = totalBytes / 4
        if (stereoFrames <= 0) return

        val ordered = stereoBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val invFrames = if (stereoFrames > 1) 1f / (stereoFrames - 1) else 0f
        for (i in 0 until stereoFrames) {
            val mGain = startMicGain + (endMicGain - startMicGain) * (i * invFrames)
            val sample = if (i < monoSampleCount) {
                softLimitPcm16(monoMicSamples[i].toFloat() * mGain)
            } else {
                0
            }
            val byteIndex = i * 4
            ordered.putShort(byteIndex, sample)
            ordered.putShort(byteIndex + 2, sample)
        }
    }

    /**
     * Linear below 85% full scale; smooth asymptotic compression above 85% so loud game
     * effects + boosted 150% voice stay clear without crackling or 16-bit wrap-around.
     */
    internal fun softLimitPcm16(sample: Float): Short {
        val maxVal = 32767f
        val threshold = 27852f // ~85% of full scale
        val absVal = if (sample < 0f) -sample else sample
        val limited = if (absVal <= threshold) {
            sample
        } else {
            val excess = absVal - threshold
            val headroom = maxVal - threshold
            val compressed = threshold + headroom * (excess / (excess + headroom))
            if (sample < 0f) -compressed else compressed
        }
        return limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}
