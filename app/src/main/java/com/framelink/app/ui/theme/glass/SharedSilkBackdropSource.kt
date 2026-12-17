package com.framelink.app.ui.theme.glass

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.ceil

/**
 * 首页根容器持有的「共享低开销离屏磨砂背景源」（仅首页创建，其他页面为 null）。
 *
 * 架构核心：
 * 1. 与冷调丝绸背景共享同一份 0.5x（Tier 1）/ 0.4x（Tier 2）离屏丝绸图层 rawSilkNode，零重复渲染丝绸；
 * 2. 在共享源上统一执行 RenderEffect.createBlurEffect + ColorMatrix 饱和度提升；
 * 3. 所有首页磨砂大卡片与小胶囊读取自身相对根容器偏移后，直接裁剪绘制这份已模糊好的共享纹理，
 *    严禁每张卡片各自做全屏模糊；
 * 4. 在「柔和静态」模式下仅录制并模糊 1 帧后缓存复用，静置期间 0 帧重算。
 */
@Stable
class SharedSilkBackdropSource(
    private val density: Float
) {
    var tier: LiquidGlassTier by mutableStateOf(LiquidGlassTier.TIER_3_SIMULATED_FROZEN)
        internal set

    var frameVersion: Long by mutableLongStateOf(0L)
        private set

    var rootPositionInWindow: Offset = Offset.Zero
        internal set

    var screenWidthPx: Float = 0f
        private set

    var screenHeightPx: Float = 0f
        private set

    var offscreenWidth: Int = 0
        private set

    var offscreenHeight: Int = 0
        private set

    private val impl: Api31BlurSourceImpl? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31BlurSourceImpl(density) else null

    val hasBlurredBackdrop: Boolean
        get() = (tier == LiquidGlassTier.TIER_1_FULL_LIQUID || tier == LiquidGlassTier.TIER_2_STANDARD_FROSTED) &&
            offscreenWidth > 0 && offscreenHeight > 0 && impl?.hasValidRecording == true

    /**
     * 每当丝绸背景在首页绘制时调用：
     * - API 31+ Tier 1/2：若需要更新帧（或首次录制静态帧），录制 1 次离屏丝绸并刷新共享模糊源，
     *   然后把清晰的离屏丝绸放大贴到首页主背景；
     * - 柔和静态模式下：首次录制后直接复用已缓存的 GPU 离屏纹理，0 次重算！
     */
    fun drawBackdropAndSyncSharedBlur(
        nativeCanvas: Canvas,
        screenW: Float,
        screenH: Float,
        currentTier: LiquidGlassTier,
        isDynamicFrame: Boolean,
        recordRawSilk: (offCanvas: Canvas, offW: Int, offH: Int) -> Unit
    ): Boolean {
        tier = currentTier
        screenWidthPx = screenW
        screenHeightPx = screenH

        val apiImpl = impl
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            apiImpl == null ||
            !nativeCanvas.isHardwareAccelerated ||
            (currentTier != LiquidGlassTier.TIER_1_FULL_LIQUID && currentTier != LiquidGlassTier.TIER_2_STANDARD_FROSTED)
        ) {
            return false
        }

        val scale = LiquidGlassTierResolver.offscreenScaleForTier(currentTier)
        val targetOffW = ceil(screenW * scale).toInt().coerceAtLeast(32)
        val targetOffH = ceil(screenH * scale).toInt().coerceAtLeast(32)

        val updated = apiImpl.updateAndDrawBackdrop(
            nativeCanvas = nativeCanvas,
            screenW = screenW,
            screenH = screenH,
            targetOffW = targetOffW,
            targetOffH = targetOffH,
            offscreenScale = scale,
            isDynamicFrame = isDynamicFrame,
            recordRawSilk = recordRawSilk
        )
        offscreenWidth = targetOffW
        offscreenHeight = targetOffH
        if (updated) {
            frameVersion++
        }
        return true
    }

    /**
     * 当切入「柔和静态」后尺寸不变时，标记下次需补录一帧（如用户切换了三档开关）。
     */
    fun invalidateStaticCache() {
        impl?.invalidateCache()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    internal fun blurredNodeFor(style: LiquidGlassStyle): RenderNode? {
        return impl?.blurredNodeFor(style)
    }

    fun release() {
        impl?.release()
        offscreenWidth = 0
        offscreenHeight = 0
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private class Api31BlurSourceImpl(
    private val density: Float
) {
    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    private val rawSilkNode = RenderNode("FrameLinkSharedRawSilk")
    private val cardBlurNode = RenderNode("FrameLinkSharedCardBlur")
    private val pillBlurNode = RenderNode("FrameLinkSharedPillBlur")

    private var offW: Int = 0
    private var offH: Int = 0
    private var appliedScale: Float = -1f
    private var cacheDirty: Boolean = true

    var hasValidRecording: Boolean = false
        private set

    fun invalidateCache() {
        cacheDirty = true
    }

    fun updateAndDrawBackdrop(
        nativeCanvas: Canvas,
        screenW: Float,
        screenH: Float,
        targetOffW: Int,
        targetOffH: Int,
        offscreenScale: Float,
        isDynamicFrame: Boolean,
        recordRawSilk: (offCanvas: Canvas, offW: Int, offH: Int) -> Unit
    ): Boolean {
        val geometryChanged = targetOffW != offW || targetOffH != offH || offscreenScale != appliedScale
        if (geometryChanged) {
            offW = targetOffW
            offH = targetOffH
            appliedScale = offscreenScale
            cacheDirty = true

            rawSilkNode.setPosition(0, 0, offW, offH)
            rawSilkNode.setUseCompositingLayer(true, layerPaint)

            cardBlurNode.setPosition(0, 0, offW, offH)
            cardBlurNode.setUseCompositingLayer(true, layerPaint)
            cardBlurNode.setRenderEffect(
                buildBlurAndSaturationEffect(
                    equivalentBlurDp = LiquidGlassConfig.Card.equivalentBlurRadius.value,
                    offscreenScale = offscreenScale,
                    saturation = LiquidGlassConfig.Card.saturationBoost
                )
            )

            pillBlurNode.setPosition(0, 0, offW, offH)
            pillBlurNode.setUseCompositingLayer(true, layerPaint)
            pillBlurNode.setRenderEffect(
                buildBlurAndSaturationEffect(
                    equivalentBlurDp = LiquidGlassConfig.Pill.equivalentBlurRadius.value,
                    offscreenScale = offscreenScale,
                    saturation = LiquidGlassConfig.Pill.saturationBoost
                )
            )
        }

        val mustRecord = isDynamicFrame || cacheDirty || !hasValidRecording
        if (mustRecord) {
            // 1. 仅渲染 1 次 0.5x/0.4x 丝绸底图
            val rawCanvas = rawSilkNode.beginRecording(offW, offH)
            try {
                recordRawSilk(rawCanvas, offW, offH)
            } finally {
                rawSilkNode.endRecording()
            }

            // 2. 统一在共享源上执行离屏模糊 + 饱和度提升（复用同一份 rawSilkNode GPU 纹理）
            val cardCanvas = cardBlurNode.beginRecording(offW, offH)
            try {
                cardCanvas.drawRenderNode(rawSilkNode)
            } finally {
                cardBlurNode.endRecording()
            }

            val pillCanvas = pillBlurNode.beginRecording(offW, offH)
            try {
                pillCanvas.drawRenderNode(rawSilkNode)
            } finally {
                pillBlurNode.endRecording()
            }

            hasValidRecording = true
            cacheDirty = false
        }

        // 3. 把清晰的离屏丝绸放大回全屏作为首页主背景
        val scaleX = screenW / offW.toFloat()
        val scaleY = screenH / offH.toFloat()
        nativeCanvas.save()
        nativeCanvas.scale(scaleX, scaleY)
        nativeCanvas.drawRenderNode(rawSilkNode)
        nativeCanvas.restore()

        return mustRecord
    }

    private fun buildBlurAndSaturationEffect(
        equivalentBlurDp: Float,
        offscreenScale: Float,
        saturation: Float
    ): RenderEffect {
        val blurPx = (equivalentBlurDp * density * offscreenScale).coerceAtLeast(1f)
        val blur = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
        val cm = ColorMatrix().apply { setSaturation(saturation) }
        val sat = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm))
        // 先模糊（inner），再提升冷调透出饱和度（outer）
        return RenderEffect.createChainEffect(sat, blur)
    }

    fun blurredNodeFor(style: LiquidGlassStyle): RenderNode? {
        if (!hasValidRecording) return null
        return when (style) {
            LiquidGlassStyle.CARD -> cardBlurNode
            LiquidGlassStyle.PILL -> pillBlurNode
        }
    }

    fun release() {
        cardBlurNode.setRenderEffect(null)
        pillBlurNode.setRenderEffect(null)
        rawSilkNode.discardDisplayList()
        cardBlurNode.discardDisplayList()
        pillBlurNode.discardDisplayList()
        offW = 0
        offH = 0
        appliedScale = -1f
        hasValidRecording = false
        cacheDirty = true
    }
}

val LocalSharedSilkBackdropSource = compositionLocalOf<SharedSilkBackdropSource?> { null }
