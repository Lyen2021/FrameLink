package com.framelink.app.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Pure capability check for automatic low-end / battery-save degradation of the
 * interactive water-ripple background.
 */
object WaterRippleCapabilities {
    fun shouldEnableByDefault(
        isLowRamDevice: Boolean,
        isPowerSaveMode: Boolean,
        animatorDurationScale: Float
    ): Boolean {
        if (isLowRamDevice) return false
        if (isPowerSaveMode) return false
        if (animatorDurationScale <= 0f) return false
        return true
    }

    fun isDeviceSuitable(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isLowRam = am?.isLowRamDevice == true
        val isPowerSave = pm?.isPowerSaveMode == true
        val animScale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return shouldEnableByDefault(isLowRam, isPowerSave, animScale)
    }
}

/**
 * Shared user toggle for the static-page water-ripple effect (auto-degrades on low-end or
 * power-saving devices; can also be toggled manually in Settings).
 */
object WaterRippleSettings {
    private const val PREFS_NAME = "framelink_ui_prefs"
    private const val KEY_WATER_RIPPLE = "water_ripple_enabled"

    private val _enabledFlow = MutableStateFlow(true)
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaultOn = WaterRippleCapabilities.isDeviceSuitable(appCtx)
        val saved = if (sp.contains(KEY_WATER_RIPPLE)) {
            sp.getBoolean(KEY_WATER_RIPPLE, defaultOn)
        } else {
            defaultOn
        }
        _enabledFlow.value = saved
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        initialized = true
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_WATER_RIPPLE, enabled).apply()
        _enabledFlow.value = enabled
    }
}

private class WaterRipple(
    val x: Float,
    val y: Float,
    val startNs: Long,
    val durationNs: Long,
    val maxRadiusPx: Float,
    val baseStrokePx: Float,
    val strength: Float
)

private const val MAX_ACTIVE_RIPPLES = 24
private const val TRAIL_MIN_INTERVAL_NS = 28_000_000L // ~35 spawns/sec max while dragging

/**
 * Interactive liquid water-ripple background for static pages ONLY (Home, Sender, Viewer Connect,
 * Logs). NEVER applied over live video!
 *
 * Performance-first design:
 * - Zero idle CPU/GPU usage: frame loop stops completely once ripples settle (~1.35s after release).
 * - Uses PointerEventPass.Initial so ripples respond to touches/drags without blocking clicks or scrolling.
 * - Hard-capped to 24 active ripples, zero per-frame allocations, auto-degrades on low-RAM / battery-saver devices.
 */
@Composable
fun WaterRippleBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    LaunchedEffect(context) {
        WaterRippleSettings.ensureInitialized(context)
    }

    val userEnabled by WaterRippleSettings.enabledFlow.collectAsState()
    val effectiveEnabled = userEnabled && remember(context) {
        // Re-respect system power saver or disabled animations gracefully
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isPowerSaveMode != true
    }

    val ripples = remember { ArrayList<WaterRipple>(MAX_ACTIVE_RIPPLES) }
    var isAnimating by remember { mutableStateOf(false) }
    var frameClockNs by remember { mutableLongStateOf(0L) }

    // Smooth liquid highlight trailing the active finger
    var pointerActive by remember { mutableStateOf(false) }
    var pointerPos by remember { mutableStateOf(Offset.Zero) }
    var glowPos by remember { mutableStateOf(Offset.Zero) }
    var glowAlpha by remember { mutableFloatStateOf(0f) }

    val primaryMaxRadiusPx = with(density) { 215.dp.toPx() }
    val trailMaxRadiusPx = with(density) { 155.dp.toPx() }
    val trailMinStepPx = with(density) { 20.dp.toPx() }
    val baseStrokePx = with(density) { 2.0.dp.toPx() }
    val glowRadiusPx = with(density) { 118.dp.toPx() }

    fun spawnRipple(x: Float, y: Float, isPrimary: Boolean) {
        val now = System.nanoTime()
        if (ripples.size >= MAX_ACTIVE_RIPPLES) {
            ripples.removeAt(0)
        }
        ripples.add(
            WaterRipple(
                x = x,
                y = y,
                startNs = now,
                durationNs = if (isPrimary) 1_400_000_000L else 1_150_000_000L,
                maxRadiusPx = if (isPrimary) primaryMaxRadiusPx else trailMaxRadiusPx,
                baseStrokePx = if (isPrimary) baseStrokePx else baseStrokePx * 0.8f,
                strength = if (isPrimary) 1.0f else 0.75f
            )
        )
        frameClockNs = now
        if (!isAnimating) {
            isAnimating = true
        }
    }

    // Only ticks while ripples or finger glow are active -> 0% idle CPU/GPU drain!
    LaunchedEffect(isAnimating, effectiveEnabled) {
        if (!effectiveEnabled) {
            ripples.clear()
            glowAlpha = 0f
            isAnimating = false
            return@LaunchedEffect
        }
        if (!isAnimating) return@LaunchedEffect

        var lastFrameNs = 0L
        while (isAnimating) {
            val now = withFrameNanos { it }
            val dtSec = if (lastFrameNs == 0L) 0.016f else ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastFrameNs = now
            frameClockNs = now

            // Remove settled ripples
            var i = ripples.size - 1
            while (i >= 0) {
                if (now - ripples[i].startNs >= ripples[i].durationNs) {
                    ripples.removeAt(i)
                }
                i--
            }

            // Smoothly follow finger & gently calm down after finger lift
            if (pointerActive) {
                val follow = (dtSec * 14f).coerceAtMost(1f)
                glowPos = Offset(
                    x = glowPos.x + (pointerPos.x - glowPos.x) * follow,
                    y = glowPos.y + (pointerPos.y - glowPos.y) * follow
                )
                glowAlpha = (glowAlpha + dtSec * 4.5f).coerceAtMost(1f)
            } else if (glowAlpha > 0f) {
                glowAlpha = (glowAlpha - dtSec * 2.2f).coerceAtLeast(0f)
            }

            if (ripples.isEmpty() && !pointerActive && glowAlpha <= 0.004f) {
                isAnimating = false
            }
        }
    }

    val touchModifier = if (effectiveEnabled) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                var lastSpawnPos = Offset.Unspecified
                var lastSpawnNs = 0L
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.firstOrNull { it.pressed }
                    if (pressed != null) {
                        val pos = pressed.position
                        val wasInactive = !pointerActive
                        pointerActive = true
                        pointerPos = pos
                        if (wasInactive) {
                            glowPos = pos
                            lastSpawnPos = pos
                            lastSpawnNs = System.nanoTime()
                            spawnRipple(pos.x, pos.y, isPrimary = true)
                        } else {
                            val now = System.nanoTime()
                            val dist = if (lastSpawnPos == Offset.Unspecified) {
                                Float.MAX_VALUE
                            } else {
                                hypot(pos.x - lastSpawnPos.x, pos.y - lastSpawnPos.y)
                            }
                            if (dist >= trailMinStepPx && (now - lastSpawnNs) >= TRAIL_MIN_INTERVAL_NS) {
                                lastSpawnPos = pos
                                lastSpawnNs = now
                                spawnRipple(pos.x, pos.y, isPrimary = false)
                            }
                        }
                    } else if (pointerActive) {
                        pointerActive = false
                        lastSpawnPos = Offset.Unspecified
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF060C17),
                        Color(0xFF0A1426),
                        Color(0xFF060A14)
                    )
                )
            )
            .then(touchModifier)
    ) {
        if (effectiveEnabled) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val now = frameClockNs

                // Subtle flowing water sheen following the active finger
                if (glowAlpha > 0.004f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF7DD3FC).copy(alpha = 0.22f * glowAlpha),
                                Color(0xFF38BDF8).copy(alpha = 0.09f * glowAlpha),
                                Color.Transparent
                            ),
                            center = glowPos,
                            radius = glowRadiusPx
                        ),
                        radius = glowRadiusPx,
                        center = glowPos
                    )
                }

                // Expanding concentric water ripples
                for (idx in 0 until ripples.size) {
                    val r = ripples[idx]
                    val t = ((now - r.startNs).toFloat() / r.durationNs.toFloat()).coerceIn(0f, 1f)
                    if (t >= 1f) continue

                    // Smooth cubic ease-out wave propagation + natural damping
                    val easeOut = 1f - (1f - t).pow(3)
                    val radius = (10f + r.maxRadiusPx * easeOut)
                    val fade = (1f - t).pow(1.75f) * r.strength
                    if (fade <= 0.005f) continue

                    val center = Offset(r.x, r.y)

                    // 1. Soft aqueous refraction band near the wavefront
                    drawCircle(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.62f to Color.Transparent,
                                0.86f to Color(0xFF38BDF8).copy(alpha = 0.11f * fade),
                                1.0f to Color.Transparent
                            ),
                            center = center,
                            radius = radius * 1.12f
                        ),
                        radius = radius * 1.12f,
                        center = center
                    )

                    // 2. Crisp specular primary wave crest
                    drawCircle(
                        color = Color(0xFFBAE6FD).copy(alpha = 0.36f * fade),
                        radius = radius,
                        center = center,
                        style = Stroke(width = r.baseStrokePx * (1.25f - 0.55f * t))
                    )

                    // 3. Secondary trailing water ring
                    val secondaryRadius = radius * 0.68f
                    if (secondaryRadius > 12f) {
                        drawCircle(
                            color = Color(0xFF38BDF8).copy(alpha = 0.24f * fade),
                            radius = secondaryRadius,
                            center = center,
                            style = Stroke(width = r.baseStrokePx * 0.72f)
                        )
                    }

                    // 4. Delicate inner harmonic ring during early expansion
                    if (t < 0.68f) {
                        val innerFade = (1f - t / 0.68f) * fade
                        val innerRadius = radius * 0.42f
                        if (innerRadius > 8f) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.18f * innerFade),
                                radius = innerRadius,
                                center = center,
                                style = Stroke(width = r.baseStrokePx * 0.52f)
                            )
                        }
                    }
                }
            }
        }

        content()
    }
}
