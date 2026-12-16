package com.framelink.app.webrtc

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.ThreadUtils
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * Custom hardware-accelerated MediaProjection VideoCapturer:
 * - Reuses an already-authorized MediaProjection (so AudioPlaybackCapture shares the same token).
 * - Feeds GPU textures directly (MediaProjection -> VirtualDisplay -> Surface -> HardwareVideoEncoder).
 * - Dynamically handles portrait <-> landscape game rotation via both DisplayListener and
 *   Android 14+ MediaProjection.Callback.onCapturedContentResize without stretching or freezing.
 * - Detects Android 14+ single-app capture visibility loss to warn the user gently.
 */
class FrameLinkScreenCapturer(
    private val mediaProjection: MediaProjection,
    private val targetShortEdge: Int,
    private val onResolutionChanged: (CaptureSize) -> Unit,
    private val onSingleAppWarning: (String?) -> Unit,
    private val onProjectionStopped: () -> Unit
) : VideoCapturer, VideoSink {

    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var capturerObserver: CapturerObserver? = null
    private var displayManager: DisplayManager? = null
    private var windowManager: WindowManager? = null

    private var virtualDisplay: VirtualDisplay? = null
    private var captureSurface: Surface? = null

    @Volatile
    private var isDisposed = false
    private var currentSize = CaptureSize(1080, 1920)
    private var displayDpi = DisplayMetrics.DENSITY_DEFAULT
    private var callbackRegistered = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            onProjectionStopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (isDisposed || width <= 0 || height <= 0) return
            val desired = CaptureSizeCalculator.calculate(width, height, targetShortEdge)
            applyResizeOnCaptureThread(desired)
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (isDisposed) return
            if (!isVisible) {
                onSingleAppWarning("当前似乎仅共享了单个应用，切出该应用会出现黑屏；建议停止共享后改选“整个屏幕”")
            } else {
                onSingleAppWarning(null)
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (isDisposed || displayId != Display.DEFAULT_DISPLAY) return
            val physical = readPhysicalDisplaySize()
            val desired = CaptureSizeCalculator.calculate(physical.width, physical.height, targetShortEdge)
            if (desired != currentSize) {
                applyResizeOnCaptureThread(desired)
            }
        }
    }

    override fun initialize(
        surfaceTextureHelper: SurfaceTextureHelper,
        applicationContext: Context,
        capturerObserver: CapturerObserver
    ) {
        this.surfaceTextureHelper = surfaceTextureHelper
        this.capturerObserver = capturerObserver
        this.displayManager = applicationContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        this.windowManager = applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        this.displayDpi = applicationContext.resources.displayMetrics.densityDpi
            .coerceAtLeast(DisplayMetrics.DENSITY_MEDIUM)
    }

    override fun startCapture(width: Int, height: Int, framerate: Int) {
        val helper = surfaceTextureHelper ?: return
        if (isDisposed) return

        val physical = readPhysicalDisplaySize()
        currentSize = CaptureSizeCalculator.calculate(physical.width, physical.height, targetShortEdge)

        ThreadUtils.invokeAtFrontUninterruptibly(helper.handler) {
            if (isDisposed) return@invokeAtFrontUninterruptibly
            mediaProjection.registerCallback(projectionCallback, helper.handler)
            callbackRegistered = true
            displayManager?.registerDisplayListener(displayListener, helper.handler)

            createVirtualDisplayInternal(helper, currentSize)
            helper.startListening(this@FrameLinkScreenCapturer)
            capturerObserver?.onCapturerStarted(true)
            onResolutionChanged(currentSize)
        }
    }

    private fun createVirtualDisplayInternal(helper: SurfaceTextureHelper, size: CaptureSize) {
        helper.setTextureSize(size.width, size.height)
        val surface = Surface(helper.surfaceTexture)
        captureSurface = surface
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "FrameLinkVirtualDisplay",
            size.width,
            size.height,
            displayDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            null
        )
    }

    private fun applyResizeOnCaptureThread(newSize: CaptureSize) {
        val helper = surfaceTextureHelper ?: return
        helper.handler.post {
            if (isDisposed || newSize == currentSize) return@post
            val vd = virtualDisplay ?: return@post
            currentSize = newSize

            try {
                // Detach surface before updating buffer size to prevent stretched/stuck frames on Android 14/15
                vd.surface = null
                runCatching { captureSurface?.release() }
                captureSurface = null

                helper.setTextureSize(newSize.width, newSize.height)
                val newSurface = Surface(helper.surfaceTexture)
                captureSurface = newSurface

                vd.resize(newSize.width, newSize.height, displayDpi)
                vd.surface = newSurface
            } catch (_: Throwable) {
                // Fallback: recreate VirtualDisplay cleanly if vendor ROM fails resize()
                runCatching { vd.release() }
                runCatching { captureSurface?.release() }
                virtualDisplay = null
                captureSurface = null
                runCatching { createVirtualDisplayInternal(helper, newSize) }
            }

            onResolutionChanged(newSize)
        }
    }

    override fun onFrame(frame: VideoFrame) {
        capturerObserver?.onFrameCaptured(frame)
    }

    override fun stopCapture() {
        val helper = surfaceTextureHelper ?: return
        ThreadUtils.invokeAtFrontUninterruptibly(helper.handler) {
            helper.stopListening()
            capturerObserver?.onCapturerStopped()

            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            if (callbackRegistered) {
                runCatching { mediaProjection.unregisterCallback(projectionCallback) }
                callbackRegistered = false
            }

            runCatching { virtualDisplay?.surface = null }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null

            runCatching { captureSurface?.release() }
            captureSurface = null
        }
    }

    override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
        val desired = CaptureSizeCalculator.calculate(width, height, targetShortEdge)
        applyResizeOnCaptureThread(desired)
    }

    override fun dispose() {
        isDisposed = true
    }

    override fun isScreencast(): Boolean = true

    private fun readPhysicalDisplaySize(): CaptureSize {
        val wm = windowManager ?: return currentSize
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            CaptureSize(bounds.width().coerceAtLeast(16), bounds.height().coerceAtLeast(16))
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            CaptureSize(metrics.widthPixels.coerceAtLeast(16), metrics.heightPixels.coerceAtLeast(16))
        }
    }
}
