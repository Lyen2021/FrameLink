package com.framelink.app.ui.theme.glass

import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Tier 1（API 33+）轻量级 AGSL 圆角边缘微折射着色器。
 *
 * 严格约束：
 * - 仅在圆角边缘过渡带（大卡片 10dp / 胶囊 6dp）内按 SDF 外法线做轻度向内折射（最大 3.5dp / 2.0dp）；
 * - 卡片中心区域 100% 零畸变、零额外计算；
 * - 严禁在 AGSL 内编写 9×9 等多重模糊循环（单像素严格 1 次 uBackdrop.eval 采样）。
 */
internal object LiquidGlassRefractionShaderSource {

    const val AGSL: String = """
        uniform shader uBackdrop;
        uniform float2 uSize;
        uniform float uCornerRadius;
        uniform float uEdgeBand;
        uniform float uMaxRefract;

        float roundedRectSdf(float2 p, float2 halfSize, float r) {
            float2 q = abs(p) - (halfSize - float2(r));
            return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSize = uSize * 0.5;
            float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
            float2 p = fragCoord - halfSize;

            float d = roundedRectSdf(p, halfSize, r);
            float distToEdge = max(-d, 0.0);

            // 中心区域完全零畸变
            if (distToEdge >= uEdgeBand || uEdgeBand <= 0.001 || uMaxRefract <= 0.001) {
                return uBackdrop.eval(clamp(fragCoord, float2(0.5), uSize - float2(0.5)));
            }

            // 沿圆角矩形 SDF 外法线向内微折射（仅在边缘过渡带生效，不越界不产生黑边）
            float eps = 1.0;
            float gx = roundedRectSdf(p + float2(eps, 0.0), halfSize, r)
                     - roundedRectSdf(p - float2(eps, 0.0), halfSize, r);
            float gy = roundedRectSdf(p + float2(0.0, eps), halfSize, r)
                     - roundedRectSdf(p - float2(0.0, eps), halfSize, r);
            float gLen = length(float2(gx, gy));
            float2 outwardNormal = gLen > 0.0001 ? (float2(gx, gy) / gLen) : float2(0.0);

            float t = 1.0 - smoothstep(0.0, uEdgeBand, distToEdge);
            float bendPx = t * t * uMaxRefract;
            float2 samplePos = clamp(
                fragCoord - outwardNormal * bendPx,
                float2(0.5),
                uSize - float2(0.5)
            );
            return uBackdrop.eval(samplePos);
        }
    """
}

/**
 * Tier 1 单张卡片/胶囊复用的边缘微折射 RenderNode 容器：
 * - 从共享模糊源按卡片偏移裁剪读取已模糊纹理；
 * - 叠加 1 次轻量 AGSL 边缘微折射后绘制到主画布（完全位于文字/图标之下）。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class EdgeRefractionGlassNode {

    private val shader = RuntimeShader(LiquidGlassRefractionShaderSource.AGSL)
    private val node = RenderNode("FrameLinkGlassEdgeRefract")

    private var cachedW: Int = 0
    private var cachedH: Int = 0
    private var cachedCornerPx: Float = -1f
    private var cachedEdgeBandPx: Float = -1f
    private var cachedMaxRefractPx: Float = -1f

    fun drawRefractedCrop(
        targetCanvas: Canvas,
        sharedBlurredNode: RenderNode,
        cardWidthPx: Int,
        cardHeightPx: Int,
        cardLeftInRoot: Float,
        cardTopInRoot: Float,
        scaleToScreenX: Float,
        scaleToScreenY: Float,
        cornerRadiusPx: Float,
        edgeBandPx: Float,
        maxRefractPx: Float
    ) {
        if (cardWidthPx <= 0 || cardHeightPx <= 0) return

        val effectDirty = cardWidthPx != cachedW ||
            cardHeightPx != cachedH ||
            cornerRadiusPx != cachedCornerPx ||
            edgeBandPx != cachedEdgeBandPx ||
            maxRefractPx != cachedMaxRefractPx

        if (effectDirty) {
            cachedW = cardWidthPx
            cachedH = cardHeightPx
            cachedCornerPx = cornerRadiusPx
            cachedEdgeBandPx = edgeBandPx
            cachedMaxRefractPx = maxRefractPx

            node.setPosition(0, 0, cardWidthPx, cardHeightPx)
            shader.setFloatUniform("uSize", cardWidthPx.toFloat(), cardHeightPx.toFloat())
            shader.setFloatUniform("uCornerRadius", cornerRadiusPx)
            shader.setFloatUniform("uEdgeBand", edgeBandPx)
            shader.setFloatUniform("uMaxRefract", maxRefractPx)
            node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uBackdrop"))
        }

        val rec = node.beginRecording(cardWidthPx, cardHeightPx)
        try {
            rec.translate(-cardLeftInRoot, -cardTopInRoot)
            rec.scale(scaleToScreenX, scaleToScreenY)
            rec.drawRenderNode(sharedBlurredNode)
        } finally {
            node.endRecording()
        }

        targetCanvas.drawRenderNode(node)
    }

    fun release() {
        node.setRenderEffect(null)
        node.discardDisplayList()
        cachedW = 0
        cachedH = 0
    }
}
