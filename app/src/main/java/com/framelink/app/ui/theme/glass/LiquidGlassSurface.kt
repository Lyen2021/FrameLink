package com.framelink.app.ui.theme.glass

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 首页主入口大卡片冷调透明磨砂玻璃容器（默认 26.dp 圆角，等效 20.dp 模糊，+18% 饱和度）。
 */
@Composable
fun HomeLiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LiquidGlassConfig.Card.cornerRadius,
    accentBorderColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    LiquidGlassSurface(
        style = LiquidGlassStyle.CARD,
        modifier = modifier,
        cornerRadius = cornerRadius,
        accentBorderColor = accentBorderColor,
        onClick = onClick,
        content = content
    )
}

/**
 * 首页顶部小按钮 / 状态胶囊冷调透明磨砂玻璃容器（全圆角胶囊，等效 14.dp 模糊，+22% 饱和度）。
 */
@Composable
fun HomeLiquidGlassPill(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LiquidGlassConfig.Pill.cornerRadius,
    accentBorderColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    LiquidGlassSurface(
        style = LiquidGlassStyle.PILL,
        modifier = modifier,
        cornerRadius = cornerRadius,
        accentBorderColor = accentBorderColor,
        onClick = onClick,
        contentAlignment = Alignment.Center,
        content = content
    )
}

/**
 * 首页专用真实液态磨砂玻璃容器（仅限首页静态大卡片与小按钮/状态胶囊使用）。
 *
 * 绘制层次（严格由下到上，文字与图标永远清晰不被模糊）：
 * 1. 外阴影（clipOutPath 仅画轮廓外侧，绝不染脏半透明玻璃）；
 * 2. 共享模糊丝绸源裁剪（Tier 1 附带圆角边缘轻度 AGSL 向内折射；Tier 2 直接裁剪；Tier 3/4 零模糊）；
 * 3. 冷调底膜 + 顶部提亮渐变；
 * 4. 静态复用 1px 灰度噪点平铺；
 * 5. 内高光 / 底部内暗边 + 双层非对称外高光描边；
 * 6. 上层 Composable 文字、图标与点击热区。
 */
@Composable
fun LiquidGlassSurface(
    style: LiquidGlassStyle,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = if (style == LiquidGlassStyle.CARD) {
        LiquidGlassConfig.Card.cornerRadius
    } else {
        LiquidGlassConfig.Pill.cornerRadius
    },
    accentBorderColor: Color? = null,
    contentAlignment: Alignment = Alignment.TopStart,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val sharedSource = LocalSharedSilkBackdropSource.current
    val tier = sharedSource?.tier ?: LiquidGlassTier.TIER_3_SIMULATED_FROZEN

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val animDuration = if (style == LiquidGlassStyle.CARD) {
        LiquidGlassConfig.Card.pressAnimDurationMs
    } else {
        LiquidGlassConfig.Pill.pressAnimDurationMs
    }
    val targetScale = when {
        !isPressed || onClick == null -> 1f
        style == LiquidGlassStyle.CARD -> LiquidGlassConfig.Card.pressedScale
        else -> LiquidGlassConfig.Pill.pressedScale
    }
    val pressScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = animDuration),
        label = "glassPressScale"
    )
    val pressProgress by animateFloatAsState(
        targetValue = if (isPressed && onClick != null) 1f else 0f,
        animationSpec = tween(durationMillis = animDuration),
        label = "glassPressBoost"
    )

    // 记录卡片在窗口中的坐标，用于精确计算相对首页根容器的裁剪偏移
    var positionInWindow by remember { mutableStateOf(Offset.Zero) }

    // 复用绘制对象，零每帧分配
    val clipPath = remember { Path() }
    val cardRect = remember { RectF() }
    val shadowRect = remember { RectF() }
    val shadowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val cachedShadowBlur = remember { floatArrayOf(-1f) }
    val noisePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = GlassNoiseTexture.tileShader
        }
    }

    // Tier 1（API 33+）每张卡片复用的轻量化边缘微折射节点
    val refractionNode = remember(tier) {
        if (tier == LiquidGlassTier.TIER_1_FULL_LIQUID && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            EdgeRefractionGlassNode()
        } else {
            null
        }
    }
    DisposableEffect(refractionNode) {
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                refractionNode?.release()
            }
        }
    }

    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                positionInWindow = coords.positionInWindow()
            }
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .drawBehind {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@drawBehind

                val r = min(cornerRadius.toPx(), min(w, h) * 0.5f)
                val corner = CornerRadius(r, r)

                // ---- Tier 4：深色省电 / 温控 >= SEVERE（零模糊、零噪点、零动画） ----
                if (tier == LiquidGlassTier.TIER_4_DARK_POWER_SAVE) {
                    val fillColor = LiquidGlassConfig.Tier4SurfaceColor.copy(
                        alpha = (0.94f + 0.04f * pressProgress).coerceAtMost(1f)
                    )
                    drawRoundRect(color = fillColor, cornerRadius = corner)
                    val borderCol = (accentBorderColor?.copy(alpha = 0.55f) ?: LiquidGlassConfig.Tier4BorderColor)
                    drawRoundRect(
                        color = borderCol,
                        cornerRadius = corner,
                        style = Stroke(width = LiquidGlassConfig.Tier4BorderWidth.toPx())
                    )
                    return@drawBehind
                }

                // 准备圆角裁剪路径与外阴影参数
                cardRect.set(0f, 0f, w, h)
                clipPath.reset()
                clipPath.addRoundRect(cardRect, r, r, Path.Direction.CW)

                val shadowColor: Color
                val shadowAlpha: Float
                val shadowOffsetYPx: Float
                val shadowBlurPx: Float
                if (style == LiquidGlassStyle.CARD) {
                    shadowColor = LiquidGlassConfig.Card.shadowColor
                    shadowAlpha = LiquidGlassConfig.Card.shadowAlpha
                    shadowOffsetYPx = LiquidGlassConfig.Card.shadowOffsetY.toPx()
                    shadowBlurPx = LiquidGlassConfig.Card.shadowBlurRadius.toPx()
                } else {
                    shadowColor = LiquidGlassConfig.Pill.shadowColor
                    shadowAlpha = LiquidGlassConfig.Pill.shadowAlpha
                    shadowOffsetYPx = LiquidGlassConfig.Pill.shadowOffsetY.toPx()
                    shadowBlurPx = LiquidGlassConfig.Pill.shadowBlurRadius.toPx()
                }

                // 1. 外阴影（先 clipOutPath 扣掉卡片内部，绝不染脏磨砂玻璃）
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val effectiveBlur = if (tier == LiquidGlassTier.TIER_3_SIMULATED_FROZEN) {
                        shadowBlurPx * 0.65f
                    } else {
                        shadowBlurPx
                    }
                    if (effectiveBlur > 0.5f) {
                        shadowPaint.color = shadowColor.copy(alpha = shadowAlpha).toArgb()
                        if (cachedShadowBlur[0] != effectiveBlur) {
                            cachedShadowBlur[0] = effectiveBlur
                            shadowPaint.maskFilter = BlurMaskFilter(effectiveBlur, BlurMaskFilter.Blur.NORMAL)
                        }
                        shadowRect.set(0f, shadowOffsetYPx, w, h + shadowOffsetYPx)
                        nc.save()
                        nc.clipOutPath(clipPath)
                        nc.drawRoundRect(shadowRect, r, r, shadowPaint)
                        nc.restore()
                    }
                }

                // 2. 共享模糊背景纹理裁剪（Tier 1 附带圆角边缘轻度 AGSL 折射；Tier 2 直接裁剪）
                var drewSharedBlur = false
                if (sharedSource != null && sharedSource.hasBlurredBackdrop &&
                    (tier == LiquidGlassTier.TIER_1_FULL_LIQUID || tier == LiquidGlassTier.TIER_2_STANDARD_FROSTED) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ) {
                    // 读取 frameVersion 以在丝绸动画推进时仅触发 Draw 阶段更新，零重组开销
                    @Suppress("UNUSED_VARIABLE")
                    val v = sharedSource.frameVersion
                    val blurredNode = sharedSource.blurredNodeFor(style)
                    val offW = sharedSource.offscreenWidth
                    val offH = sharedSource.offscreenHeight
                    val rootW = sharedSource.screenWidthPx
                    val rootH = sharedSource.screenHeightPx

                    if (blurredNode != null && offW > 0 && offH > 0 && rootW > 1f && rootH > 1f) {
                        val rootPos = sharedSource.rootPositionInWindow
                        val cardLeftInRoot = positionInWindow.x - rootPos.x
                        val cardTopInRoot = positionInWindow.y - rootPos.y
                        val scaleX = rootW / offW.toFloat()
                        val scaleY = rootH / offH.toFloat()

                        drawIntoCanvas { canvas ->
                            val nc = canvas.nativeCanvas
                            if (nc.isHardwareAccelerated) {
                                nc.save()
                                nc.clipPath(clipPath)
                                if (tier == LiquidGlassTier.TIER_1_FULL_LIQUID &&
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    refractionNode != null
                                ) {
                                    val edgeBandPx = if (style == LiquidGlassStyle.CARD) {
                                        LiquidGlassConfig.Card.refractEdgeBand.toPx()
                                    } else {
                                        LiquidGlassConfig.Pill.refractEdgeBand.toPx()
                                    }
                                    val maxRefractPx = if (style == LiquidGlassStyle.CARD) {
                                        LiquidGlassConfig.Card.refractMaxOffset.toPx()
                                    } else {
                                        LiquidGlassConfig.Pill.refractMaxOffset.toPx()
                                    }
                                    refractionNode.drawRefractedCrop(
                                        targetCanvas = nc,
                                        sharedBlurredNode = blurredNode,
                                        cardWidthPx = w.roundToInt().coerceAtLeast(1),
                                        cardHeightPx = h.roundToInt().coerceAtLeast(1),
                                        cardLeftInRoot = cardLeftInRoot,
                                        cardTopInRoot = cardTopInRoot,
                                        scaleToScreenX = scaleX,
                                        scaleToScreenY = scaleY,
                                        cornerRadiusPx = r,
                                        edgeBandPx = edgeBandPx,
                                        maxRefractPx = maxRefractPx
                                    )
                                } else {
                                    nc.translate(-cardLeftInRoot, -cardTopInRoot)
                                    nc.scale(scaleX, scaleY)
                                    nc.drawRenderNode(blurredNode)
                                }
                                nc.restore()
                                drewSharedBlur = true
                            }
                        }
                    }
                }

                // 3. 内部冷调底膜 + 顶部提亮渐变
                if (style == LiquidGlassStyle.CARD) {
                    if (drewSharedBlur) {
                        drawRoundRect(
                            color = LiquidGlassConfig.Card.tintColor.copy(alpha = LiquidGlassConfig.Card.tintAlpha),
                            cornerRadius = corner
                        )
                    } else {
                        // Tier 3 纯绘制模拟磨砂底膜
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    LiquidGlassConfig.Card.tintColor.copy(alpha = LiquidGlassConfig.Card.tier3TopTintAlpha),
                                    Color(0xFF081327).copy(alpha = LiquidGlassConfig.Card.tier3BottomTintAlpha)
                                )
                            ),
                            cornerRadius = corner
                        )
                    }

                    // 顶部提亮渐变：#B8E9FF @ 10% -> 中部 2% -> 底部 0%
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to LiquidGlassConfig.Card.topHighlightColor.copy(
                                    alpha = LiquidGlassConfig.Card.topHighlightStartAlpha
                                ),
                                0.45f to LiquidGlassConfig.Card.topHighlightColor.copy(
                                    alpha = LiquidGlassConfig.Card.topHighlightMidAlpha
                                ),
                                1.0f to LiquidGlassConfig.Card.topHighlightColor.copy(
                                    alpha = LiquidGlassConfig.Card.topHighlightEndAlpha
                                )
                            )
                        ),
                        cornerRadius = corner
                    )
                } else {
                    if (drewSharedBlur) {
                        drawRoundRect(
                            color = LiquidGlassConfig.Pill.tintColor.copy(alpha = LiquidGlassConfig.Pill.tintAlpha),
                            cornerRadius = corner
                        )
                    } else {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    LiquidGlassConfig.Pill.tintColor.copy(alpha = LiquidGlassConfig.Pill.tier3TopTintAlpha),
                                    Color(0xFF0A1730).copy(alpha = LiquidGlassConfig.Pill.tier3BottomTintAlpha)
                                )
                            ),
                            cornerRadius = corner
                        )
                    }

                    // 顶部提亮渐变：#D0F2FF @ 16% -> 底部 4%（按压态提亮叠层 +10%）
                    val pressBoost = LiquidGlassConfig.Pill.pressedHighlightAlphaBoost * pressProgress
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                LiquidGlassConfig.Pill.topHighlightColor.copy(
                                    alpha = (LiquidGlassConfig.Pill.topHighlightStartAlpha + pressBoost).coerceAtMost(0.40f)
                                ),
                                LiquidGlassConfig.Pill.topHighlightColor.copy(
                                    alpha = (LiquidGlassConfig.Pill.topHighlightEndAlpha + pressBoost * 0.65f).coerceAtMost(0.24f)
                                )
                            )
                        ),
                        cornerRadius = corner
                    )
                }

                // 4. 静态复用 1px 灰度噪点平铺（大卡片 2.8% / 小胶囊 2.2%）
                val noiseAlpha = if (style == LiquidGlassStyle.CARD) {
                    LiquidGlassConfig.Card.noiseAlpha
                } else {
                    LiquidGlassConfig.Pill.noiseAlpha
                }
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    noisePaint.alpha = (noiseAlpha * 255f).roundToInt().coerceIn(1, 255)
                    nc.save()
                    nc.clipPath(clipPath)
                    nc.drawRect(0f, 0f, w, h, noisePaint)
                    nc.restore()
                }

                // 5. 内高光（顶部内缘）与底部内暗边（大卡片）
                if (style == LiquidGlassStyle.CARD) {
                    val innerW = LiquidGlassConfig.Card.innerTopStrokeWidth.toPx()
                    val inset = innerW * 1.15f
                    val innerR = (r - inset).coerceAtLeast(0f)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to LiquidGlassConfig.Card.innerTopHighlightColor.copy(
                                    alpha = LiquidGlassConfig.Card.innerTopHighlightAlpha
                                ),
                                0.30f to Color.Transparent,
                                0.72f to Color.Transparent,
                                1.0f to LiquidGlassConfig.Card.innerBottomShadowColor.copy(
                                    alpha = LiquidGlassConfig.Card.innerBottomShadowAlpha
                                )
                            )
                        ),
                        topLeft = Offset(inset, inset),
                        size = Size((w - inset * 2f).coerceAtLeast(0f), (h - inset * 2f).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius(innerR, innerR),
                        style = Stroke(width = innerW)
                    )
                } else {
                    val innerW = LiquidGlassConfig.Pill.innerTopStrokeWidth.toPx()
                    val inset = innerW * 1.15f
                    val innerR = (r - inset).coerceAtLeast(0f)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to LiquidGlassConfig.Pill.innerTopHighlightColor.copy(
                                    alpha = LiquidGlassConfig.Pill.innerTopHighlightAlpha
                                ),
                                0.45f to Color.Transparent,
                                1.0f to Color.Transparent
                            )
                        ),
                        topLeft = Offset(inset, inset),
                        size = Size((w - inset * 2f).coerceAtLeast(0f), (h - inset * 2f).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius(innerR, innerR),
                        style = Stroke(width = innerW)
                    )
                }

                // 6. 非对称外高光描边（左上高光 -> 侧边过渡 -> 右下柔边；大卡片按压时透明度 +18%）
                if (style == LiquidGlassStyle.CARD) {
                    val boost = LiquidGlassConfig.Card.pressedBorderAlphaBoost * pressProgress
                    val c0 = accentBorderColor?.copy(alpha = (0.62f + boost).coerceAtMost(0.92f))
                        ?: LiquidGlassConfig.Card.borderTopLeftColor.copy(
                            alpha = (LiquidGlassConfig.Card.borderTopLeftAlpha + boost).coerceAtMost(0.85f)
                        )
                    val c1 = LiquidGlassConfig.Card.borderMidColor.copy(
                        alpha = (LiquidGlassConfig.Card.borderMidAlpha + boost * 0.65f).coerceAtMost(0.55f)
                    )
                    val c2 = (accentBorderColor ?: LiquidGlassConfig.Card.borderBottomRightColor).copy(
                        alpha = (LiquidGlassConfig.Card.borderBottomRightAlpha + boost * 0.45f).coerceAtMost(0.40f)
                    )
                    val strokeW = LiquidGlassConfig.Card.outerBorderWidth.toPx()
                    val halfStroke = strokeW * 0.5f
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colorStops = arrayOf(0.0f to c0, 0.48f to c1, 1.0f to c2),
                            start = Offset(0f, 0f),
                            end = Offset(w, h)
                        ),
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size((w - strokeW).coerceAtLeast(0f), (h - strokeW).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius((r - halfStroke).coerceAtLeast(0f), (r - halfStroke).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW)
                    )
                } else {
                    val c0 = accentBorderColor?.copy(alpha = 0.68f)
                        ?: LiquidGlassConfig.Pill.borderTopLeftColor.copy(
                            alpha = LiquidGlassConfig.Pill.borderTopLeftAlpha
                        )
                    val c1 = LiquidGlassConfig.Pill.borderMidColor.copy(
                        alpha = LiquidGlassConfig.Pill.borderMidAlpha
                    )
                    val c2 = (accentBorderColor ?: LiquidGlassConfig.Pill.borderBottomRightColor).copy(
                        alpha = LiquidGlassConfig.Pill.borderBottomRightAlpha
                    )
                    val strokeW = LiquidGlassConfig.Pill.outerBorderWidth.toPx()
                    val halfStroke = strokeW * 0.5f
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colorStops = arrayOf(0.0f to c0, 0.50f to c1, 1.0f to c2),
                            start = Offset(0f, 0f),
                            end = Offset(w, h)
                        ),
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size((w - strokeW).coerceAtLeast(0f), (h - strokeW).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius((r - halfStroke).coerceAtLeast(0f), (r - halfStroke).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW)
                    )
                }
            }
            .then(clickModifier),
        contentAlignment = contentAlignment,
        content = content
    )
}
