package com.framelink.app.ui.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.ceil

/**
 * API 33+ 单 Pass AGSL 冷调极光丝绸 + 14 槽胶囊线段轻盈薄波纹着色器源码。
 *
 * 调优要点：
 * - 14 槽胶囊线段距离场（点击退化为点，划动首尾相接零断续）；
 * - 5 重去黑点保护：centerMask=smoothstep(0,0.045,dist)、fadeIn=smoothstep(0,0.08,age)、
 *   负波谷 0.25x、clamp(hDelta,-0.025,0.11)、hFinal=max(hSilk*0.90, hSilk+hDelta)；
 * - 轻盈薄波：波数 26、sigma 0.068、扩散 0.50、衰减 1.85、折射 0.018、剪切 0.022、hDelta 0.085；
 * - 法线 4.2 + 波纹解析微扰 0.14，高光 pow 8.5 权重 0.12，IGN 抖动 ±1.5/255；
 * - 0.5x GPU 离屏降采样放大 2.0 倍绘制，严禁叠加 RenderEffect 模糊。
 */
internal object SilkAuroraShaderSource {

    const val AGSL: String = """
        uniform float2 uResolution;
        uniform float3 uPhases;
        uniform float4 uSeg0;
        uniform float4 uSeg1;
        uniform float4 uSeg2;
        uniform float4 uSeg3;
        uniform float4 uSeg4;
        uniform float4 uSeg5;
        uniform float4 uSeg6;
        uniform float4 uSeg7;
        uniform float4 uSeg8;
        uniform float4 uSeg9;
        uniform float4 uSeg10;
        uniform float4 uSeg11;
        uniform float4 uSeg12;
        uniform float4 uSeg13;
        uniform float4 uMeta0;
        uniform float4 uMeta1;
        uniform float4 uMeta2;
        uniform float4 uMeta3;
        uniform float4 uMeta4;
        uniform float4 uMeta5;
        uniform float4 uMeta6;
        uniform float4 uMeta7;
        uniform float4 uMeta8;
        uniform float4 uMeta9;
        uniform float4 uMeta10;
        uniform float4 uMeta11;
        uniform float4 uMeta12;
        uniform float4 uMeta13;

        const float3 C_BASE   = float3(5.0, 9.0, 20.0) / 255.0;
        const float3 C_SHADOW = float3(11.0, 26.0, 56.0) / 255.0;
        const float3 C_COBALT = float3(20.0, 66.0, 122.0) / 255.0;
        const float3 C_VIOLET = float3(59.0, 45.0, 138.0) / 255.0;
        const float3 C_CYAN   = float3(18.0, 168.0, 194.0) / 255.0;
        const float3 C_CREST  = float3(184.0, 244.0, 255.0) / 255.0;

        float2 toSilkSpace(float2 p) {
            // 旋转 28° + scale(1.15, 2.65) 斜向绸带
            float2 rot = float2(
                0.88294759 * p.x - 0.46947156 * p.y,
                0.46947156 * p.x + 0.88294759 * p.y
            );
            return rot * float2(1.15, 2.65);
        }

        // 单胶囊线段薄波纹（seg = (ax,ay,bx,by), meta = (age, refractStrength, shearX, shearY)）
        void accumCapsuleRipple(
            float2 uv,
            float4 seg,
            float4 meta,
            inout float2 disp,
            inout float2 perturb,
            inout float hDelta
        ) {
            float refractStr = meta.y;
            if (refractStr <= 0.0001) return;
            float age = meta.x;
            if (age < 0.0 || age >= 2.25) return;

            // 胶囊线段距离场：退化点 (A==B) 与连续划动段 (A->B) 统一处理
            float2 ab = seg.zw - seg.xy;
            float abLenSq = dot(ab, ab);
            float t = abLenSq > 0.000001 ? clamp(dot(uv - seg.xy, ab) / abLenSq, 0.0, 1.0) : 0.0;
            float2 closest = seg.xy + ab * t;
            float2 d = uv - closest;
            float dist = length(d);

            // 扩散速度 0.50 短边/s；窄高斯包络 sigma = 0.068 (2*sigma^2 = 0.009248)
            float front = 0.50 * age;
            float delta = dist - front;
            if (abs(delta) > 0.24) return;

            float env = exp(-(delta * delta) / 0.009248);
            float fadeIn = smoothstep(0.0, 0.08, age);
            float tail = smoothstep(2.25, 1.75, age);
            float att = exp(-1.85 * age) * fadeIn * tail;
            float centerMask = smoothstep(0.0, 0.045, dist);
            float weight = env * att * centerMask;
            if (weight < 0.0005) return;

            // 波数 k = 26.0；负波谷压制 0.25x，彻底消除中心小黑点
            float wavePhase = delta * 26.0;
            float rawWave = cos(wavePhase);
            float slopeWave = -sin(wavePhase);
            float shapedWave = rawWave >= 0.0 ? rawWave : (rawWave * 0.25);

            float2 dir = dist > 0.0001 ? (d / dist) : float2(0.0);
            float shearWave = 0.5 + 0.5 * rawWave;

            // 轻盈折射 0.018 + 速度剪切 0.022
            disp += dir * (slopeWave * refractStr * weight)
                + meta.zw * (0.022 * shearWave * weight);

            // 解析波坡用于法线微扰（无缝平滑，不产生锯齿和黑点）
            perturb += dir * (slopeWave * weight)
                + meta.zw * (0.35 * shearWave * weight);

            // 薄波高增量 0.085
            hDelta += shapedWave * weight * 0.085;
        }

        // 返回 float3(hSilk, auroraViolet, silkRibbon)；所有时间项均为 uPhases ±1 整数倍
        float3 evalSilkBase(float2 uv) {
            float2 p = toSilkSpace(uv);

            // 二阶域扭曲：A1 = 0.30, A2 = 0.14
            float2 q = float2(
                sin(p.y * 1.15 + uPhases.x) * 0.58 + cos(p.x * 0.90 - uPhases.y) * 0.42,
                cos(p.x * 1.10 + uPhases.y) * 0.56 + sin(p.y * 0.85 + uPhases.z) * 0.44
            );
            float2 p1 = p + 0.30 * q;

            float2 r = float2(
                sin(p1.y * 1.85 - uPhases.y + 1.05) * 0.60 + cos(p1.x * 1.45 + uPhases.z) * 0.40,
                cos(p1.x * 1.70 + uPhases.z - 0.75) * 0.58 + sin(p1.y * 1.30 - uPhases.x) * 0.42
            );
            float2 p2 = p1 + 0.14 * r;

            float fold1 = sin(p2.y * 1.55 + sin(p2.x * 1.05 + uPhases.x) * 0.55 + uPhases.x);
            float fold2 = cos(p2.y * 2.75 - p2.x * 0.72 - uPhases.y) * 0.46;
            float fold3 = sin(p2.x * 1.65 + p2.y * 1.15 + uPhases.z) * 0.24;
            float hSilk = clamp(0.50 + 0.28 * fold1 + 0.15 * fold2 + 0.08 * fold3, 0.04, 1.05);

            float vWave = 0.5 + 0.5 * sin(p1.x * 0.82 - p1.y * 0.44 + uPhases.y + cos(p.y * 0.62 - uPhases.z) * 0.68);
            float auroraViolet = smoothstep(0.28, 0.85, vWave);

            float cWave = 0.5 + 0.5 * cos(p2.y * 1.22 + p1.x * 0.64 - uPhases.x + sin(p1.y * 0.78 + uPhases.z) * 0.48);
            float silkRibbon = smoothstep(0.42, 0.92, cWave);

            return float3(hSilk, auroraViolet, silkRibbon);
        }

        half4 main(float2 fragCoord) {
            float shortSide = max(min(uResolution.x, uResolution.y), 1.0);
            float2 uv = (fragCoord - 0.5 * uResolution) / shortSide;

            // 1. 一次遍历 14 槽胶囊线段薄波纹
            float2 disp = float2(0.0);
            float2 perturb = float2(0.0);
            float hDeltaRaw = 0.0;
            accumCapsuleRipple(uv, uSeg0, uMeta0, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg1, uMeta1, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg2, uMeta2, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg3, uMeta3, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg4, uMeta4, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg5, uMeta5, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg6, uMeta6, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg7, uMeta7, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg8, uMeta8, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg9, uMeta9, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg10, uMeta10, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg11, uMeta11, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg12, uMeta12, disp, perturb, hDeltaRaw);
            accumCapsuleRipple(uv, uSeg13, uMeta13, disp, perturb, hDeltaRaw);

            // 平滑防多段交界重叠过饱和
            disp = disp / (1.0 + length(disp) * 5.0);
            perturb = perturb / (1.0 + length(perturb) * 0.85);
            float hDelta = clamp(hDeltaRaw, -0.025, 0.11);

            // 2. 丝绸高度场 + 底线保护 hFinal = max(hSilk * 0.90, hSilk + hDelta)
            float2 uvRefract = uv + disp;
            float3 silkCenter = evalSilkBase(uvRefract);
            float hSilk = silkCenter.x;
            float auroraViolet = silkCenter.y;
            float silkRibbon = silkCenter.z;
            float hFinal = max(hSilk * 0.90, hSilk + hDelta);

            // 3. 丝绸中心差分法线 (4.2) + 轻薄波纹解析法线微扰 (0.14)
            float eps = 0.022;
            float hR = evalSilkBase(uvRefract + float2(eps, 0.0)).x;
            float hL = evalSilkBase(uvRefract - float2(eps, 0.0)).x;
            float hU = evalSilkBase(uvRefract + float2(0.0, eps)).x;
            float hD = evalSilkBase(uvRefract - float2(0.0, eps)).x;

            float2 silkNormalXY = float2(hL - hR, hD - hU) * 4.2;
            float2 rippleNormalXY = perturb * 0.14;
            float3 N = normalize(float3(silkNormalXY + rippleNormalXY, 1.0));

            float3 V = float3(0.0, 0.0, 1.0);
            float3 L1 = normalize(float3(-0.34, -0.52, 0.78));
            float3 L2 = normalize(float3(0.50, 0.36, 0.79));
            float3 H1 = normalize(L1 + V);
            float3 H2 = normalize(L2 + V);

            float ndotl = max(dot(N, L1), 0.0);
            // 高光 pow 8.5，轻盈锐利丝绸光泽
            float spec1 = pow(max(dot(N, H1), 0.0), 8.5);
            float spec2 = pow(max(dot(N, H2), 0.0), 8.5);
            float fresnel = pow(clamp(1.0 - max(dot(N, V), 0.0), 0.0, 1.0), 2.5);

            // 4. 冷调极光 6 色分层（大面积亮度压暗，保障液态玻璃卡片文字高对比度）
            float hNorm = clamp(hFinal, 0.0, 1.18);
            float3 col = mix(C_BASE, C_SHADOW, smoothstep(0.10, 0.54, hNorm));
            col = mix(col, C_COBALT, smoothstep(0.36, 0.88, hNorm) * (0.56 + 0.24 * ndotl));

            float violetMask = auroraViolet * smoothstep(0.18, 0.80, hNorm) * 0.44;
            col = mix(col, C_VIOLET, violetMask);

            float waveLift = max(hDelta, 0.0);
            float cyanMask = clamp(
                silkRibbon * smoothstep(0.46, 0.96, hNorm) * 0.26 +
                fresnel * 0.44 +
                spec2 * 0.10 +
                waveLift * 1.35,
                0.0,
                0.52
            );
            col = mix(col, C_CYAN, cyanMask);

            // 绸峰冷白 #B8F4FF：pow 8.5，权重 0.12（轻盈一缕高光，绝不泛白厚重）
            float crestPeak = spec1 * 0.12 * (0.85 + 0.45 * fresnel + clamp(waveLift * 4.0, 0.0, 0.55));
            col += C_CREST * clamp(crestPeak, 0.0, 0.15);

            // 柔和周边压暗与整体亮度收敛
            float radial = length(uv);
            float vignette = mix(1.0, 0.65, smoothstep(0.32, 1.15, radial));
            col *= vignette * 0.88;

            // IGN 抖动 ±1.5/255 消除 8-bit 暗蓝渐变色带
            float ign = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
            col += (ign - 0.5) * (3.0 / 255.0);

            return half4(clamp(col, 0.0, 1.0), 1.0);
        }
    """
}

/**
 * API 33+ GPU 离屏降采样（0.5x 渲染 → 2.0x 双线性放大）丝绸着色器持有者。
 * 严禁叠加 RenderEffect 模糊；所有对象复用，零每帧分配。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AgslSilkOffscreenRenderer {

    companion object {
        private val SEG_UNIFORMS = Array(SilkBackdropConfig.MAX_RIPPLES) { "uSeg$it" }
        private val META_UNIFORMS = Array(SilkBackdropConfig.MAX_RIPPLES) { "uMeta$it" }
    }

    private val shader = RuntimeShader(SilkAuroraShaderSource.AGSL)
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val offscreenNode = RenderNode("FrameLinkSilkOffscreen")

    private var offWidth: Int = 0
    private var offHeight: Int = 0

    fun draw(
        nativeCanvas: Canvas,
        screenWidth: Float,
        screenHeight: Float,
        phases: SilkPhases,
        ripplePool: SilkRipplePool
    ) {
        if (screenWidth <= 1f || screenHeight <= 1f) return

        val targetOffW = ceil(screenWidth * SilkBackdropConfig.OFFSCREEN_SCALE).toInt().coerceAtLeast(32)
        val targetOffH = ceil(screenHeight * SilkBackdropConfig.OFFSCREEN_SCALE).toInt().coerceAtLeast(32)

        if (!nativeCanvas.isHardwareAccelerated) {
            updateUniforms(screenWidth, screenHeight, phases, ripplePool)
            nativeCanvas.drawRect(0f, 0f, screenWidth, screenHeight, shaderPaint)
            return
        }

        if (targetOffW != offWidth || targetOffH != offHeight) {
            offWidth = targetOffW
            offHeight = targetOffH
            offscreenNode.setPosition(0, 0, offWidth, offHeight)
            offscreenNode.setUseCompositingLayer(true, layerPaint)
        }

        updateUniforms(offWidth.toFloat(), offHeight.toFloat(), phases, ripplePool)

        val recording = offscreenNode.beginRecording(offWidth, offHeight)
        try {
            recording.drawRect(0f, 0f, offWidth.toFloat(), offHeight.toFloat(), shaderPaint)
        } finally {
            offscreenNode.endRecording()
        }

        val scaleX = screenWidth / offWidth.toFloat()
        val scaleY = screenHeight / offHeight.toFloat()
        nativeCanvas.save()
        nativeCanvas.scale(scaleX, scaleY)
        nativeCanvas.drawRenderNode(offscreenNode)
        nativeCanvas.restore()
    }

    /**
     * 直接绘制到外部共享离屏画布（供 SharedSilkBackdropSource 统一生成清晰丝绸 + 共享模糊源，零重复计算）。
     */
    fun drawDirectToOffscreen(
        offCanvas: Canvas,
        offWidth: Int,
        offHeight: Int,
        phases: SilkPhases,
        ripplePool: SilkRipplePool
    ) {
        if (offWidth <= 0 || offHeight <= 0) return
        updateUniforms(offWidth.toFloat(), offHeight.toFloat(), phases, ripplePool)
        offCanvas.drawRect(0f, 0f, offWidth.toFloat(), offHeight.toFloat(), shaderPaint)
    }

    private fun updateUniforms(
        renderW: Float,
        renderH: Float,
        phases: SilkPhases,
        ripplePool: SilkRipplePool
    ) {
        shader.setFloatUniform("uResolution", renderW, renderH)
        shader.setFloatUniform("uPhases", phases.p1, phases.p2, phases.p3)

        val slots = ripplePool.slots
        val count = minOf(slots.size, SEG_UNIFORMS.size)
        for (i in 0 until count) {
            val slot = slots[i]
            if (slot.active && slot.strength > 0f) {
                shader.setFloatUniform(SEG_UNIFORMS[i], slot.ax, slot.ay, slot.bx, slot.by)
                shader.setFloatUniform(META_UNIFORMS[i], slot.ageSec, slot.strength, slot.shearX, slot.shearY)
            } else {
                shader.setFloatUniform(SEG_UNIFORMS[i], 0f, 0f, 0f, 0f)
                shader.setFloatUniform(META_UNIFORMS[i], 99f, 0f, 0f, 0f)
            }
        }

        // 重新绑定以确保 Skia 本帧获取最新 uniform 快照
        shaderPaint.shader = shader
    }

    fun release() {
        offscreenNode.discardDisplayList()
        offWidth = 0
        offHeight = 0
    }
}
