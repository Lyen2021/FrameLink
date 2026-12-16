package com.framelink.app.webrtc

import kotlin.math.roundToInt

data class CaptureSize(val width: Int, val height: Int) {
    val label: String get() = "${width}×${height}"
}

object CaptureSizeCalculator {

    /**
     * Preserves source orientation and aspect ratio while scaling the short edge to
     * [targetShortEdge] (never upscaling above the physical screen short edge).
     * Short edge keeps exact 1080/720 when available; long edge rounds to an 8px multiple
     * for maximum hardware MediaCodec compatibility.
     */
    fun calculate(sourceWidth: Int, sourceHeight: Int, targetShortEdge: Int): CaptureSize {
        val safeW = sourceWidth.coerceAtLeast(16)
        val safeH = sourceHeight.coerceAtLeast(16)
        val isLandscape = safeW >= safeH

        val srcShort = minOf(safeW, safeH)
        val srcLong = maxOf(safeW, safeH)

        val desiredShort = minOf(srcShort, targetShortEdge)
        val alignedShort = alignEven(desiredShort)

        val scale = alignedShort.toDouble() / srcShort.toDouble()
        val rawLong = (srcLong * scale).roundToInt()
        val alignedLong = alignToEight(rawLong).coerceAtLeast(16)

        return if (isLandscape) {
            CaptureSize(width = alignedLong, height = alignedShort)
        } else {
            CaptureSize(width = alignedShort, height = alignedLong)
        }
    }

    private fun alignEven(value: Int): Int {
        return (value and 1.inv()).coerceAtLeast(16)
    }

    private fun alignToEight(value: Int): Int {
        val rounded = ((value + 4) / 8) * 8
        return rounded.coerceAtLeast(16)
    }
}
