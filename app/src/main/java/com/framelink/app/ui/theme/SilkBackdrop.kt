package com.framelink.app.ui.theme

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.framelink.app.ui.theme.glass.LiquidGlassConfig
import com.framelink.app.ui.theme.glass.LiquidGlassTier
import com.framelink.app.ui.theme.glass.LiquidGlassTierResolver
import com.framelink.app.ui.theme.glass.LocalSharedSilkBackdropSource
import com.framelink.app.ui.theme.glass.SharedSilkBackdropSource
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * 静态页冷调极光丝绸 + 轻盈胶囊薄波纹背景（仅用于静态页，直播画面严格零使用、零模糊）。
 *
 * 特性：
 * - 首页（enableSharedGlassSource = true）统一维护 1 份共享离屏模糊源（Tier 1 为 0.5x，Tier 2 为 0.4x），
 *   供首页主大卡片与顶部胶囊直接裁剪复用，绝不每张卡片全屏模糊；
 * - 离开首页或 App 切后台（ON_PAUSE / ON_STOP）自动停帧并停止共享模糊重绘；
 * - 4 档降级：API 33+ 完整液态玻璃 / API 31–32 标准磨砂 / API 29–30 或省电/温控>=MODERATE 冻结模拟 /
 *   温控>=SEVERE 或深色省电为纯 #050914 零模糊零动画；
 * - 触控严格在 PointerEventPass.Initial 只读不 consume，距离驱动连续注入 + >0.12 二分段。
 */
@Composable
fun SilkBackdrop(
    modifier: Modifier = Modifier,
    animateAllowed: Boolean = true,
    enableSharedGlassSource: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val renderTier = remember { SilkBackdropCapabilities.renderTierForApi() }

    LaunchedEffect(context) {
        SilkBackdropSettings.ensureInitialized(context)
    }

    val userMode by SilkBackdropSettings.modeFlow.collectAsState()

    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var isPowerSave by remember { mutableStateOf(SilkBackdropCapabilities.isPowerSaveMode(context)) }
    var animScale by remember { mutableStateOf(SilkBackdropCapabilities.readAnimatorDurationScale(context)) }
    var thermalStatus by remember { mutableIntStateOf(SilkBackdropCapabilities.readThermalStatus(context)) }

    // 监听前后台生命周期与系统温控（MODERATE -> Tier 3 冻结，SEVERE -> Tier 4 深色省电）
    DisposableEffect(lifecycleOwner, context) {
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isResumed = true
                    isPowerSave = SilkBackdropCapabilities.isPowerSaveMode(context)
                    animScale = SilkBackdropCapabilities.readAnimatorDurationScale(context)
                    thermalStatus = SilkBackdropCapabilities.readThermalStatus(context)
                }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    isResumed = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
            thermalStatus = status
        }
        if (pm != null) {
            runCatching { pm.addThermalStatusListener(thermalListener) }
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            if (pm != null) {
                runCatching { pm.removeThermalStatusListener(thermalListener) }
            }
        }
    }

    val glassTier = LiquidGlassTierResolver.resolveTier(
        userMode = userMode,
        isPowerSaveMode = isPowerSave,
        animatorDurationScale = animScale,
        thermalStatus = thermalStatus
    )

    // Tier 4（深色省电 / 温控 >= SEVERE）完全关闭丝绸渲染与模糊
    val isDarkPowerSave = glassTier == LiquidGlassTier.TIER_4_DARK_POWER_SAVE
    // Tier 3（API 29-30 / 省电 / 动画缩放 0 / 温控 >= MODERATE）或柔和静态档位：冻结单帧丝绸底图
    val isFrozenTier = glassTier == LiquidGlassTier.TIER_3_SIMULATED_FROZEN || isDarkPowerSave

    val shouldAnimate = animateAllowed &&
        userMode == SilkBackdropMode.FULL &&
        isResumed &&
        !isFrozenTier
    val allowTouchRipples = shouldAnimate && renderTier != SilkRenderTier.LEGACY_STATIC_LOW_FPS

    // 仅首页创建共享离屏模糊源，离开首页立即释放
    val sharedGlassSource = remember(enableSharedGlassSource, density.density) {
        if (enableSharedGlassSource) SharedSilkBackdropSource(density.density) else null
    }
    DisposableEffect(sharedGlassSource) {
        onDispose {
            sharedGlassSource?.release()
        }
    }
    // 同步当前降级档位给首页磨砂卡片
    SideEffect {
        if (sharedGlassSource != null && sharedGlassSource.tier != glassTier) {
            sharedGlassSource.tier = glassTier
        }
    }

    val ripplePool = remember { SilkRipplePool() }
    var pointerDown by remember { mutableStateOf(false) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var frameTick by remember { mutableLongStateOf(0L) }

    // Double 型累计动画时长（保证三周期取模长期零漂移、恢复无跳变）
    val elapsedTimeHolder = remember { doubleArrayOf(SilkBackdropConfig.STATIC_PREVIEW_TIME_SEC) }
    // 复用的 CanvasDrawScope，用于 Tier 2（API 31–32）向 0.4x 共享离屏层录制宽羽化丝绸
    val offscreenDrawScope = remember { CanvasDrawScope() }

    // 模式或档位切换时：清空残余波纹，并在静态档位触发一次单帧缓存补录后彻底停帧
    LaunchedEffect(userMode, glassTier, allowTouchRipples) {
        if (!allowTouchRipples) {
            pointerDown = false
            ripplePool.clear()
        }
        sharedGlassSource?.invalidateStaticCache()
        frameTick++
    }

    // 仅在 丝绸灵动 + RESUMED + 首页 + Tier 1/2 时驱动帧时钟；切后台、离首页或静态/冻结立即停帧
    LaunchedEffect(shouldAnimate, renderTier) {
        if (!shouldAnimate) return@LaunchedEffect

        var lastRenderNs = 0L
        while (true) {
            val nowNs = withFrameNanos { it }
            if (lastRenderNs == 0L) {
                lastRenderNs = nowNs
                frameTick++
                continue
            }

            val interactive = pointerDown || ripplePool.hasActiveRipples()
            val minIntervalNs = if (interactive) {
                SilkBackdropConfig.ACTIVE_FRAME_INTERVAL_NS
            } else {
                SilkBackdropConfig.IDLE_FRAME_INTERVAL_NS
            }

            if (nowNs - lastRenderNs < minIntervalNs) continue

            val dtSec = ((nowNs - lastRenderNs) / 1_000_000_000.0)
                .coerceIn(0.001, SilkBackdropConfig.MAX_DT_SEC)
            lastRenderNs = nowNs

            elapsedTimeHolder[0] += dtSec
            ripplePool.advance(dtSec.toFloat())
            frameTick++
        }
    }

    // API 33+ AGSL 丝绸渲染器（Tier 4 时不分配；离页自动释放）
    val agslRenderer = remember(renderTier, isDarkPowerSave) {
        if (renderTier == SilkRenderTier.AGSL_SHADER &&
            !isDarkPowerSave &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            AgslSilkOffscreenRenderer()
        } else {
            null
        }
    }
    DisposableEffect(agslRenderer) {
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                agslRenderer?.release()
            }
        }
    }

    // 触控监听：严格在 PointerEventPass.Initial 只读不 consume，距离驱动胶囊线段注入 + >0.12 二分段
    val touchModifier = if (allowTouchRipples) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                var wasPressed = false
                var lastAnchorNorm = Offset.Unspecified
                var lastInjectNs = 0L

                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.firstOrNull { it.pressed }
                    val w = viewSize.width.toFloat()
                    val h = viewSize.height.toFloat()
                    val shortSide = min(w, h)

                    if (pressed != null && shortSide > 1f) {
                        val pos = pressed.position
                        val normX = (pos.x - 0.5f * w) / shortSide
                        val normY = (pos.y - 0.5f * h) / shortSide
                        val nowNs = System.nanoTime()

                        if (!wasPressed) {
                            wasPressed = true
                            pointerDown = true
                            lastAnchorNorm = Offset(normX, normY)
                            lastInjectNs = nowNs
                            ripplePool.addTap(normX, normY)
                            frameTick++
                        } else if (lastAnchorNorm != Offset.Unspecified) {
                            val dist = hypot(normX - lastAnchorNorm.x, normY - lastAnchorNorm.y)
                            val elapsedMs = (nowNs - lastInjectNs) / 1_000_000L
                            if (ripplePool.shouldInjectMove(dist, elapsedMs)) {
                                ripplePool.addStroke(
                                    ax = lastAnchorNorm.x,
                                    ay = lastAnchorNorm.y,
                                    bx = normX,
                                    by = normY
                                )
                                lastAnchorNorm = Offset(normX, normY)
                                lastInjectNs = nowNs
                                frameTick++
                            }
                        }
                    } else if (wasPressed) {
                        wasPressed = false
                        pointerDown = false
                        lastAnchorNorm = Offset.Unspecified
                    }
                }
            }
        }
    } else {
        Modifier
    }

    val baseBackgroundModifier = if (isDarkPowerSave) {
        Modifier.background(LiquidGlassConfig.Tier4BackgroundColor)
    } else {
        Modifier.background(
            Brush.verticalGradient(
                colors = listOf(
                    SilkBackdropConfig.ColorBase,
                    SilkBackdropConfig.ColorShadowFold,
                    SilkBackdropConfig.ColorBase
                )
            )
        )
    }

    CompositionLocalProvider(LocalSharedSilkBackdropSource provides sharedGlassSource) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    sharedGlassSource?.rootPositionInWindow = coords.positionInWindow()
                }
                .onSizeChanged { viewSize = it }
                .then(baseBackgroundModifier)
                .then(touchModifier)
        ) {
            if (!isDarkPowerSave) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    @Suppress("UNUSED_VARIABLE")
                    val tick = frameTick
                    val phases = SilkPhaseClock.compute(elapsedTimeHolder[0])

                    var handledBySharedSource = false
                    if (sharedGlassSource != null &&
                        (glassTier == LiquidGlassTier.TIER_1_FULL_LIQUID ||
                            glassTier == LiquidGlassTier.TIER_2_STANDARD_FROSTED)
                    ) {
                        drawIntoCanvas { canvas ->
                            handledBySharedSource = sharedGlassSource.drawBackdropAndSyncSharedBlur(
                                nativeCanvas = canvas.nativeCanvas,
                                screenW = size.width,
                                screenH = size.height,
                                currentTier = glassTier,
                                isDynamicFrame = shouldAnimate
                            ) { offCanvas, offW, offH ->
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    agslRenderer != null &&
                                    glassTier == LiquidGlassTier.TIER_1_FULL_LIQUID
                                ) {
                                    agslRenderer.drawDirectToOffscreen(
                                        offCanvas = offCanvas,
                                        offWidth = offW,
                                        offHeight = offH,
                                        phases = phases,
                                        ripplePool = ripplePool
                                    )
                                } else {
                                    // Tier 2（API 31–32）：向 0.4x 共享离屏层录制宽羽化丝绸
                                    offscreenDrawScope.draw(
                                        density = density,
                                        layoutDirection = layoutDirection,
                                        canvas = ComposeCanvas(offCanvas),
                                        size = Size(offW.toFloat(), offH.toFloat())
                                    ) {
                                        drawFeatheredSilkFallback(
                                            phases = phases,
                                            ripplePool = ripplePool,
                                            drawRipples = allowTouchRipples
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!handledBySharedSource) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslRenderer != null) {
                            drawIntoCanvas { canvas ->
                                agslRenderer.draw(
                                    nativeCanvas = canvas.nativeCanvas,
                                    screenWidth = size.width,
                                    screenHeight = size.height,
                                    phases = phases,
                                    ripplePool = ripplePool
                                )
                            }
                        } else {
                            drawFeatheredSilkFallback(
                                phases = phases,
                                ripplePool = ripplePool,
                                drawRipples = renderTier == SilkRenderTier.CANVAS_FEATHERED && allowTouchRipples
                            )
                        }
                    }
                }
            }

            content()
        }
    }
}

/**
 * API 31–32（Canvas 宽羽化渐变丝绸 + 同步轻盈胶囊薄波）与 API 29–30（静态/低频渐变）统一降级绘制。
 * 同步新调优物理参数（14 槽胶囊线段、扩散 0.50、包络 0.068、衰减 1.85、fadeIn 0.08s、centerMask 0.045、不画白圈无黑点）。
 */
private fun DrawScope.drawFeatheredSilkFallback(
    phases: SilkPhases,
    ripplePool: SilkRipplePool,
    drawRipples: Boolean
) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f) return
    val shortSide = min(w, h)
    val cx = w * 0.5f
    val cy = h * 0.5f

    // 1. 深邃夜空基底 (#050914 -> #0B1A38)
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(
                SilkBackdropConfig.ColorBase,
                SilkBackdropConfig.ColorShadowFold,
                SilkBackdropConfig.ColorBase
            ),
            start = Offset(0f, 0f),
            end = Offset(w, h)
        )
    )

    // 28° 斜向丝绸主光带（三周期无缝摆动）
    val cos28 = 0.88294759f
    val sin28 = 0.46947156f

    // 主绸钴蓝宽羽化带 (#14427A)
    val drift1X = sin(phases.p1) * shortSide * 0.14f + cos(phases.p2) * shortSide * 0.06f
    val drift1Y = cos(phases.p1) * shortSide * 0.11f
    val cobaltCenter = Offset(
        x = cx + drift1X * cos28 - drift1Y * sin28 - shortSide * 0.10f,
        y = cy + drift1X * sin28 + drift1Y * cos28 - shortSide * 0.08f
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                SilkBackdropConfig.ColorPrimaryBlue.copy(alpha = 0.54f),
                SilkBackdropConfig.ColorShadowFold.copy(alpha = 0.24f),
                Color.Transparent
            ),
            center = cobaltCenter,
            radius = shortSide * 0.96f
        ),
        radius = shortSide * 0.96f,
        center = cobaltCenter
    )

    // 暮紫极光宽羽化暗涌 (#3B2D8A)
    val drift2X = cos(phases.p2) * shortSide * 0.16f
    val drift2Y = sin(phases.p3) * shortSide * 0.12f
    val violetCenter = Offset(
        x = cx + shortSide * 0.22f + drift2X * cos28 - drift2Y * sin28,
        y = cy - shortSide * 0.14f + drift2X * sin28 + drift2Y * cos28
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                SilkBackdropConfig.ColorTwilight.copy(alpha = 0.40f),
                SilkBackdropConfig.ColorPrimaryBlue.copy(alpha = 0.14f),
                Color.Transparent
            ),
            center = violetCenter,
            radius = shortSide * 0.82f
        ),
        radius = shortSide * 0.82f,
        center = violetCenter
    )

    // 冰川青与微量冷白绸峰柔光 (#12A8C2 + 微量 #B8F4FF)
    val drift3X = sin(phases.p3) * shortSide * 0.15f
    val drift3Y = cos(phases.p2) * shortSide * 0.13f
    val cyanCenter = Offset(
        x = cx - shortSide * 0.18f + drift3X * cos28 - drift3Y * sin28,
        y = cy + shortSide * 0.18f + drift3X * sin28 + drift3Y * cos28
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                SilkBackdropConfig.ColorCrestWhite.copy(alpha = 0.09f),
                SilkBackdropConfig.ColorGlacierCyan.copy(alpha = 0.25f),
                SilkBackdropConfig.ColorPrimaryBlue.copy(alpha = 0.12f),
                Color.Transparent
            ),
            center = cyanCenter,
            radius = shortSide * 0.72f
        ),
        radius = shortSide * 0.72f,
        center = cyanCenter
    )

    // API 31–32 轻盈薄波胶囊柔光（同步 14 槽胶囊、扩散 0.50、sigma 0.068、衰减 1.85、无白圈无黑点）
    if (drawRipples) {
        val slots = ripplePool.slots
        for (slot in slots) {
            if (!slot.active || slot.strength <= 0f) continue
            val age = slot.ageSec
            if (age < 0f || age >= SilkBackdropConfig.RIPPLE_LIFETIME_SEC) continue

            val fadeIn = (age / SilkBackdropConfig.FADE_IN_SEC).coerceIn(0f, 1f)
            val tail = ((SilkBackdropConfig.RIPPLE_LIFETIME_SEC - age) / 0.50f).coerceIn(0f, 1f)
            val frontNorm = SilkBackdropConfig.RIPPLE_SPEED * age
            val centerSoft = (frontNorm / SilkBackdropConfig.CENTER_MASK_RADIUS).coerceIn(0f, 1f)
            val att = exp(-SilkBackdropConfig.RIPPLE_DECAY_RATE * age) * fadeIn * tail * centerSoft
            if (att <= 0.004f) continue

            val frontPx = frontNorm * shortSide
            val sigmaPx = SilkBackdropConfig.RIPPLE_ENVELOPE_SIGMA * shortSide
            val segMidX = (slot.ax + slot.bx) * 0.5f
            val segMidY = (slot.ay + slot.by) * 0.5f
            val segHalfLenPx = hypot(slot.bx - slot.ax, slot.by - slot.ay) * 0.5f * shortSide

            val outerR = (frontPx + sigmaPx * 1.9f + segHalfLenPx).coerceAtLeast(sigmaPx * 1.6f)
            val peakStop = ((frontPx + segHalfLenPx * 0.4f) / outerR).coerceIn(0.14f, 0.86f)
            val innerStop = (peakStop - (sigmaPx * 1.15f / outerR)).coerceAtLeast(0f)
            val crestStop = (peakStop + (sigmaPx * 0.45f / outerR)).coerceAtMost(0.95f)

            val center = Offset(
                x = cx + (segMidX + slot.shearX * SilkBackdropConfig.SHEAR_STRENGTH * age.coerceAtMost(1.0f)) * shortSide,
                y = cy + (segMidY + slot.shearY * SilkBackdropConfig.SHEAR_STRENGTH * age.coerceAtMost(1.0f)) * shortSide
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        innerStop to Color.Transparent,
                        peakStop to SilkBackdropConfig.ColorGlacierCyan.copy(alpha = 0.14f * att),
                        crestStop to SilkBackdropConfig.ColorCrestWhite.copy(alpha = 0.055f * att),
                        1.0f to Color.Transparent
                    ),
                    center = center,
                    radius = outerR
                ),
                radius = outerR,
                center = center
            )
        }
    }

    // 柔和暗角收敛，保障液态玻璃卡片文字高对比度
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Transparent,
                SilkBackdropConfig.ColorBase.copy(alpha = 0.45f)
            ),
            center = Offset(cx, cy),
            radius = hypot(w, h) * 0.58f
        )
    )
}
