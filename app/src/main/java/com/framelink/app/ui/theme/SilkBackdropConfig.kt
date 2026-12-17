package com.framelink.app.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * 静态页冷调丝绸背景三档模式（仅用于非直播静态页面，直播全屏始终 0 模糊纯黑）。
 */
enum class SilkBackdropMode(val storageKey: String, val label: String) {
    FULL("FULL", "丝绸灵动"),
    STATIC("STATIC", "柔和静态"),
    OFF("OFF", "深色省电");

    companion object {
        fun fromStorageKey(raw: String?): SilkBackdropMode? {
            return entries.firstOrNull { it.storageKey.equals(raw, ignoreCase = true) }
        }
    }
}

/**
 * 按系统 API 等级划分的背景渲染档位。
 */
enum class SilkRenderTier {
    /** API 33+：AGSL 单 Pass 丝绸极光 + 胶囊线段薄波纹（0.5x GPU 离屏降采样放大 2.0x） */
    AGSL_SHADER,
    /** API 31–32：Canvas 宽羽化渐变丝绸与轻盈胶囊柔光波纹 */
    CANVAS_FEATHERED,
    /** API 29–30：低频/静态冷调极光渐变 */
    LEGACY_STATIC_LOW_FPS
}

/**
 * 冷调丝绸背景集中可调参数表（配色、周期、域扭曲、薄波纹胶囊与性能上限）。
 */
object SilkBackdropConfig {
    // ---- 1. 冷调极光丝绸色板（大面积亮度压暗，保障液态玻璃卡片文字高对比） ----
    val ColorBase = Color(0xFF050914)        // 基底 #050914
    val ColorShadowFold = Color(0xFF0B1A38)  // 暗褶 #0B1A38
    val ColorPrimaryBlue = Color(0xFF14427A) // 主绸钴蓝 #14427A
    val ColorTwilight = Color(0xFF3B2D8A)    // 暮紫 #3B2D8A
    val ColorGlacierCyan = Color(0xFF12A8C2) // 冰川青 #12A8C2
    val ColorCrestWhite = Color(0xFFB8F4FF)  // 绸峰冷白 #B8F4FF（仅高光微量）

    // ---- 2. 丝绸几何与无公倍三周期 ----
    const val SILK_ROTATION_DEG = 28.0
    const val SILK_SCALE_X = 1.15f
    const val SILK_SCALE_Y = 2.65f
    const val PERIOD_1_SEC = 18.0
    const val PERIOD_2_SEC = 29.12
    const val PERIOD_3_SEC = 11.3
    const val DOMAIN_WARP_A1 = 0.30f
    const val DOMAIN_WARP_A2 = 0.14f
    const val NORMAL_SCALE = 4.2f            // 丝绸法线缩放
    const val NORMAL_PERTURB_SCALE = 0.14f   // 波纹法线微扰权重
    const val SPECULAR_POWER = 8.5f          // 轻盈锐利绸峰高光
    const val SPECULAR_WEIGHT = 0.12f        // 绸峰冷白高光权重
    const val IGN_DITHER_AMP = 1.5f / 255f   // ±1.5/255 防 8-bit 暗部色带

    // ---- 3. 轻盈薄波纹（胶囊线段 + 14 槽 FIFO，短边归一化单位） ----
    const val MAX_RIPPLES = 14
    const val RIPPLE_WAVE_NUMBER = 26.0f     // 波数 26（更细密轻盈）
    const val RIPPLE_ENVELOPE_SIGMA = 0.068f // 高斯包络宽度 0.068 短边
    const val RIPPLE_SPEED = 0.50f           // 扩散速度 0.50 短边/秒
    const val RIPPLE_DECAY_RATE = 1.85f      // 衰减率 1.85（约 2.0–2.25s 消散）
    const val RIPPLE_LIFETIME_SEC = 2.25f    // 2.25s 彻底清槽
    const val REFRACT_STRENGTH = 0.018f      // 轻薄折射强度
    const val SHEAR_STRENGTH = 0.022f        // 轻薄速度剪切强度
    const val HEIGHT_DELTA_SCALE = 0.085f    // 波高叠入系数
    const val HEIGHT_DELTA_MIN = -0.025f     // 波谷下限钳位
    const val HEIGHT_DELTA_MAX = 0.11f       // 波峰上限钳位
    const val NEGATIVE_TROUGH_SCALE = 0.25f  // 负波谷压制为 0.25x，杜绝中心黑点
    const val CENTER_MASK_RADIUS = 0.045f    // 中心柔化屏蔽半径
    const val FADE_IN_SEC = 0.08f            // 起波渐入时长

    // 距离驱动连续注入 + 长步二分段（零断续）
    const val INJECT_DIST_THRESHOLD = 0.025f      // 距离 >= 0.025 立刻注入
    const val INJECT_TIME_MIN_MS = 18L            // 或间隔 >= 18ms 且距离 >= 0.005
    const val INJECT_TIME_DIST_THRESHOLD = 0.005f
    const val SEGMENT_SUBDIVIDE_MAX_LEN = 0.12f   // 单步位移 > 0.12 自动二分段/细分
    const val MAX_SUBDIVIDE_PARTS = 4

    // ---- 4. 离屏降采样与帧率封顶 ----
    const val OFFSCREEN_SCALE = 0.50f        // 0.5x 离屏降采样，放大 2.0 倍绘制
    const val IDLE_MAX_FPS = 30
    const val ACTIVE_MAX_FPS = 60
    const val LEGACY_LOW_FPS = 12
    const val IDLE_FRAME_INTERVAL_NS = 1_000_000_000L / IDLE_MAX_FPS
    const val ACTIVE_FRAME_INTERVAL_NS = 1_000_000_000L / ACTIVE_MAX_FPS
    const val LEGACY_FRAME_INTERVAL_NS = 1_000_000_000L / LEGACY_LOW_FPS
    const val MAX_DT_SEC = 0.05              // 单帧最大时间步长（防切后台回前台跳变）

    // 静态展示相位（静态丝绸档位使用）
    const val STATIC_PREVIEW_TIME_SEC = 4.6
}

/**
 * 使用 Double 对无公倍三周期取模，保证长时间运行（>20s/数小时）跨周期绝对无跳变。
 */
data class SilkPhases(
    val p1: Float,
    val p2: Float,
    val p3: Float
)

object SilkPhaseClock {
    private const val TWO_PI = 2.0 * PI

    fun compute(elapsedSec: Double): SilkPhases {
        val t = if (elapsedSec.isFinite() && elapsedSec >= 0.0) elapsedSec else 0.0
        val p1 = ((t % SilkBackdropConfig.PERIOD_1_SEC) / SilkBackdropConfig.PERIOD_1_SEC) * TWO_PI
        val p2 = ((t % SilkBackdropConfig.PERIOD_2_SEC) / SilkBackdropConfig.PERIOD_2_SEC) * TWO_PI
        val p3 = ((t % SilkBackdropConfig.PERIOD_3_SEC) / SilkBackdropConfig.PERIOD_3_SEC) * TWO_PI
        return SilkPhases(p1.toFloat(), p2.toFloat(), p3.toFloat())
    }
}

/**
 * 预分配 14 槽 FIFO 胶囊线段波源池，零每帧对象分配：
 * - 点击为退化胶囊线段（A == B）；
 * - 划动为首尾相接胶囊线段（A -> B），>0.12 短边自动二分段/细分，彻底消除划动断续。
 */
class SilkRipplePool(
    val capacity: Int = SilkBackdropConfig.MAX_RIPPLES
) {
    class Slot(
        var active: Boolean = false,
        var ax: Float = 0f,
        var ay: Float = 0f,
        var bx: Float = 0f,
        var by: Float = 0f,
        var ageSec: Float = 0f,
        var strength: Float = 0f,
        var shearX: Float = 0f,
        var shearY: Float = 0f,
        var sequence: Long = 0L
    )

    val slots: Array<Slot> = Array(capacity) { Slot() }
    private var seqCounter: Long = 0L

    /**
     * 距离驱动注入判定：距离 >= 0.025 或 (间隔 >= 18ms 且 距离 >= 0.005)。
     */
    fun shouldInjectMove(distNorm: Float, elapsedMs: Long): Boolean {
        return distNorm >= SilkBackdropConfig.INJECT_DIST_THRESHOLD ||
            (elapsedMs >= SilkBackdropConfig.INJECT_TIME_MIN_MS &&
                distNorm >= SilkBackdropConfig.INJECT_TIME_DIST_THRESHOLD)
    }

    /**
     * 注入点击波源（退化胶囊线段 A == B，无速度剪切）。
     */
    fun addTap(x: Float, y: Float, strength: Float = SilkBackdropConfig.REFRACT_STRENGTH) {
        insertSegment(
            ax = x,
            ay = y,
            bx = x,
            by = y,
            strength = strength,
            shearX = 0f,
            shearY = 0f
        )
    }

    /**
     * 注入划动胶囊线段（A -> B）；单步位移 > 0.12 短边时自动二分段（极端疾划按 0.12 等分，最多 4 段）。
     */
    fun addStroke(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        strength: Float = SilkBackdropConfig.REFRACT_STRENGTH
    ): Int {
        val dx = bx - ax
        val dy = by - ay
        val dist = hypot(dx, dy)
        if (dist < 1e-5f) {
            addTap(bx, by, strength)
            return 1
        }
        val dirX = dx / dist
        val dirY = dy / dist
        // 柔和切向剪切分量，幅值控制在 [0.35, 1.0] 随步长平滑过渡
        val shearMag = (dist / 0.06f).coerceIn(0.35f, 1.0f)
        val sx = dirX * shearMag
        val sy = dirY * shearMag

        val parts = if (dist > SilkBackdropConfig.SEGMENT_SUBDIVIDE_MAX_LEN) {
            ceil((dist / SilkBackdropConfig.SEGMENT_SUBDIVIDE_MAX_LEN).toDouble())
                .toInt()
                .coerceIn(2, SilkBackdropConfig.MAX_SUBDIVIDE_PARTS)
        } else {
            1
        }

        var prevX = ax
        var prevY = ay
        for (i in 1..parts) {
            val frac = i.toFloat() / parts.toFloat()
            val curX = ax + dx * frac
            val curY = ay + dy * frac
            insertSegment(
                ax = prevX,
                ay = prevY,
                bx = curX,
                by = curY,
                strength = strength,
                shearX = sx,
                shearY = sy
            )
            prevX = curX
            prevY = curY
        }
        return parts
    }

    private fun insertSegment(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        strength: Float,
        shearX: Float,
        shearY: Float
    ) {
        // 优先找空闲槽；满槽时严格 FIFO 淘汰 sequence 最小的波源
        var target = slots[0]
        for (slot in slots) {
            if (!slot.active) {
                target = slot
                break
            }
            if (slot.sequence < target.sequence) {
                target = slot
            }
        }
        target.active = true
        target.ax = ax
        target.ay = ay
        target.bx = bx
        target.by = by
        target.ageSec = 0f
        target.strength = strength
        target.shearX = shearX
        target.shearY = shearY
        target.sequence = ++seqCounter
    }

    /**
     * 推进活跃波纹生命周期，返回推进后是否仍有未消散波纹。
     */
    fun advance(dtSec: Float): Boolean {
        var anyActive = false
        val step = dtSec.coerceAtLeast(0f)
        for (slot in slots) {
            if (!slot.active) continue
            slot.ageSec += step
            if (slot.ageSec >= SilkBackdropConfig.RIPPLE_LIFETIME_SEC) {
                slot.active = false
                slot.strength = 0f
                slot.ageSec = 0f
                slot.shearX = 0f
                slot.shearY = 0f
            } else {
                anyActive = true
            }
        }
        return anyActive
    }

    fun hasActiveRipples(): Boolean {
        for (slot in slots) {
            if (slot.active) return true
        }
        return false
    }

    fun activeCount(): Int {
        var count = 0
        for (slot in slots) {
            if (slot.active) count++
        }
        return count
    }

    fun clear() {
        for (slot in slots) {
            slot.active = false
            slot.strength = 0f
            slot.ageSec = 0f
            slot.shearX = 0f
            slot.shearY = 0f
        }
    }
}

/**
 * 纯函数设备能力、渲染分级与自动冻结判定（完整覆盖 JVM 单元测试）。
 */
object SilkBackdropCapabilities {

    fun renderTierForApi(sdkInt: Int = Build.VERSION.SDK_INT): SilkRenderTier {
        return when {
            sdkInt >= Build.VERSION_CODES.TIRAMISU -> SilkRenderTier.AGSL_SHADER
            sdkInt >= Build.VERSION_CODES.S -> SilkRenderTier.CANVAS_FEATHERED
            else -> SilkRenderTier.LEGACY_STATIC_LOW_FPS
        }
    }

    /**
     * 省电模式、系统动画关闭（scale <= 0）或系统温控 >= MODERATE 时自动冻结动画。
     */
    fun shouldAutoFreeze(
        isPowerSaveMode: Boolean,
        animatorDurationScale: Float,
        thermalStatus: Int
    ): Boolean {
        if (isPowerSaveMode) return true
        if (animatorDurationScale <= 0f) return true
        if (thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return true
        return false
    }

    fun defaultModeForDevice(
        isLowRamDevice: Boolean,
        isPowerSaveMode: Boolean,
        animatorDurationScale: Float,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): SilkBackdropMode {
        if (isLowRamDevice || isPowerSaveMode || animatorDurationScale <= 0f) {
            return SilkBackdropMode.STATIC
        }
        return if (sdkInt >= Build.VERSION_CODES.S) {
            SilkBackdropMode.FULL
        } else {
            SilkBackdropMode.STATIC
        }
    }

    fun readAnimatorDurationScale(context: Context): Float {
        return runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
    }

    fun readThermalStatus(context: Context): Int {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return PowerManager.THERMAL_STATUS_NONE
        return runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
    }

    fun isPowerSaveMode(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isPowerSaveMode
    }

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.isLowRamDevice
    }
}

/**
 * 三档背景动效开关持久化与全局响应式状态（切换即时生效、冷重启记忆）。
 */
object SilkBackdropSettings {
    private const val PREFS_NAME = "framelink_ui_prefs"
    private const val KEY_SILK_MODE = "silk_backdrop_mode"
    private const val LEGACY_KEY_WATER_RIPPLE = "water_ripple_enabled"

    private val _modeFlow = MutableStateFlow(SilkBackdropMode.FULL)
    val modeFlow: StateFlow<SilkBackdropMode> = _modeFlow.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = SilkBackdropMode.fromStorageKey(sp.getString(KEY_SILK_MODE, null))
        val resolved = when {
            saved != null -> saved
            sp.contains(LEGACY_KEY_WATER_RIPPLE) -> {
                if (sp.getBoolean(LEGACY_KEY_WATER_RIPPLE, true)) SilkBackdropMode.FULL else SilkBackdropMode.OFF
            }
            else -> SilkBackdropCapabilities.defaultModeForDevice(
                isLowRamDevice = SilkBackdropCapabilities.isLowRamDevice(appCtx),
                isPowerSaveMode = SilkBackdropCapabilities.isPowerSaveMode(appCtx),
                animatorDurationScale = SilkBackdropCapabilities.readAnimatorDurationScale(appCtx)
            )
        }
        _modeFlow.value = resolved
    }

    fun setMode(context: Context, mode: SilkBackdropMode) {
        initialized = true
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_SILK_MODE, mode.storageKey).apply()
        _modeFlow.value = mode
    }
}
