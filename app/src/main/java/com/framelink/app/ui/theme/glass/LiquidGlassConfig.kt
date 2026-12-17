package com.framelink.app.ui.theme.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.os.Build
import android.os.PowerManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.framelink.app.ui.theme.SilkBackdropMode

/**
 * 首页冷调透明磨砂玻璃四档降级档位。
 */
enum class LiquidGlassTier {
    /** Tier 1（API 33+）：共享 0.5x 模糊丝绸源 + 轻量 AGSL 边缘微折射 + 冷调底膜 + 噪点 + 双层高光描边 */
    TIER_1_FULL_LIQUID,
    /** Tier 2（API 31–32）：共享 0.4x 模糊丝绸源 + 冷调底膜 + 噪点 + 双层高光描边（关闭 AGSL 折射） */
    TIER_2_STANDARD_FROSTED,
    /** Tier 3（API 29–30 / 省电模式 / 动画缩放 0 / 温控 >= MODERATE）：冻结单帧丝绸底图 + 纯绘制模拟磨砂 */
    TIER_3_SIMULATED_FROZEN,
    /** Tier 4（温控 >= SEVERE / 深色省电模式）：纯深海幽蓝底色 #050914 + 高对比微透纯色卡片 #13203A + 1dp 细边框 */
    TIER_4_DARK_POWER_SAVE
}

/**
 * 磨砂玻璃表面类型：主入口大卡片 vs 小按钮/顶部状态胶囊。
 */
enum class LiquidGlassStyle {
    CARD,
    PILL
}

/**
 * 首页冷调透明磨砂玻璃（iOS 新版液态玻璃质感）集中可调参数表。
 */
object LiquidGlassConfig {

    // ---- 共享离屏源降采样倍率 ----
    const val TIER1_OFFSCREEN_SCALE = 0.50f // API 33+：0.5x 共享模糊源
    const val TIER2_OFFSCREEN_SCALE = 0.40f // API 31–32：0.4x 共享模糊源

    // ---- Tier 4（温控 >= SEVERE / 深色省电）极简高对比参数 ----
    val Tier4BackgroundColor = Color(0xFF050914)
    val Tier4SurfaceColor = Color(0xFF13203A)
    val Tier4BorderColor = Color(0x475AA6E8)
    val Tier4BorderWidth = 1.dp

    /**
     * 主入口大卡片精确视觉参数（对应「我要共享 / 我要观看 / 后台共享状态」主卡片）。
     */
    object Card {
        val cornerRadius: Dp = 26.dp
        val equivalentBlurRadius: Dp = 20.dp      // 在 0.5x 源上对应 10.dp 核半径
        const val saturationBoost: Float = 1.18f  // 透出饱和度 +18%

        // 内部冷调底膜：#0C1A36 @ 42%（防发灰，保文字对比度 >= 4.5:1）
        val tintColor: Color = Color(0xFF0C1A36)
        const val tintAlpha: Float = 0.42f

        // Tier 3 纯绘制模拟底膜（无模糊背景时适当增强不透明度保文字对比）
        const val tier3TopTintAlpha: Float = 0.66f
        const val tier3BottomTintAlpha: Float = 0.78f

        // 顶部提亮渐变：#B8E9FF @ 10% -> 中部 2% -> 底部 0%
        val topHighlightColor: Color = Color(0xFFB8E9FF)
        const val topHighlightStartAlpha: Float = 0.10f
        const val topHighlightMidAlpha: Float = 0.02f
        const val topHighlightEndAlpha: Float = 0.00f

        // 外高光描边：1.2.dp 渐变（左上 #E0F6FF @ 48% -> 侧边 #8FC7F0 @ 16% -> 右下 #5AA6E8 @ 8%）
        val outerBorderWidth: Dp = 1.2.dp
        val borderTopLeftColor: Color = Color(0xFFE0F6FF)
        const val borderTopLeftAlpha: Float = 0.48f
        val borderMidColor: Color = Color(0xFF8FC7F0)
        const val borderMidAlpha: Float = 0.16f
        val borderBottomRightColor: Color = Color(0xFF5AA6E8)
        const val borderBottomRightAlpha: Float = 0.08f

        // 内高光 / 内暗边：顶部内缘 1.dp #FFFFFF @ 18%，底部内缘 #030812 @ 25%
        val innerTopStrokeWidth: Dp = 1.dp
        val innerTopHighlightColor: Color = Color.White
        const val innerTopHighlightAlpha: Float = 0.18f
        val innerBottomShadowColor: Color = Color(0xFF030812)
        const val innerBottomShadowAlpha: Float = 0.25f

        // 外阴影：#020611 @ 32%，offsetY = 8.dp，blur = 20.dp
        val shadowColor: Color = Color(0xFF020611)
        const val shadowAlpha: Float = 0.32f
        val shadowOffsetY: Dp = 8.dp
        val shadowBlurRadius: Dp = 20.dp

        // 单色 1px 灰度噪点透明度：2.8%
        const val noiseAlpha: Float = 0.028f

        // Tier 1 AGSL 边缘微折射：边缘 10.dp 内最大 3.5.dp 轻度向内折射
        val refractEdgeBand: Dp = 10.dp
        val refractMaxOffset: Dp = 3.5.dp

        // 按压态：scale = 0.985f，高光描边透明度 +18%（120ms），严禁改 blurRadius
        const val pressedScale: Float = 0.985f
        const val pressedBorderAlphaBoost: Float = 0.18f
        const val pressAnimDurationMs: Int = 120
    }

    /**
     * 小按钮 / 顶部状态胶囊精确视觉参数（对应首页「设置」「日志」胶囊）。
     */
    object Pill {
        val cornerRadius: Dp = 999.dp             // 胶囊全圆角（绘制时自动限幅为高度一半）
        val fallbackRoundedCorner: Dp = 16.dp
        val equivalentBlurRadius: Dp = 14.dp      // 在 0.5x 源上对应 7.dp 核半径
        const val saturationBoost: Float = 1.22f  // 透出饱和度 +22%

        // 内部冷调底膜：#0E2042 @ 34%
        val tintColor: Color = Color(0xFF0E2042)
        const val tintAlpha: Float = 0.34f

        // Tier 3 纯绘制模拟底膜
        const val tier3TopTintAlpha: Float = 0.58f
        const val tier3BottomTintAlpha: Float = 0.72f

        // 顶部提亮渐变：#D0F2FF @ 16% -> 底部 4%
        val topHighlightColor: Color = Color(0xFFD0F2FF)
        const val topHighlightStartAlpha: Float = 0.16f
        const val topHighlightEndAlpha: Float = 0.04f

        // 外高光描边：1.0.dp 渐变（左上 #EBF9FF @ 60% -> 侧边 22% -> 右下 #6CB6F0 @ 12%）
        val outerBorderWidth: Dp = 1.0.dp
        val borderTopLeftColor: Color = Color(0xFFEBF9FF)
        const val borderTopLeftAlpha: Float = 0.60f
        val borderMidColor: Color = Color(0xFF8FC7F0)
        const val borderMidAlpha: Float = 0.22f
        val borderBottomRightColor: Color = Color(0xFF6CB6F0)
        const val borderBottomRightAlpha: Float = 0.12f

        // 内高光：顶部内缘 0.75.dp #FFFFFF @ 24%
        val innerTopStrokeWidth: Dp = 0.75.dp
        val innerTopHighlightColor: Color = Color.White
        const val innerTopHighlightAlpha: Float = 0.24f

        // 外阴影：#020611 @ 24%，offsetY = 4.dp，blur = 10.dp
        val shadowColor: Color = Color(0xFF020611)
        const val shadowAlpha: Float = 0.24f
        val shadowOffsetY: Dp = 4.dp
        val shadowBlurRadius: Dp = 10.dp

        // 单色 1px 灰度噪点透明度：2.2%
        const val noiseAlpha: Float = 0.022f

        // Tier 1 AGSL 边缘微折射：边缘 6.dp 内最大 2.0.dp 轻度向内折射
        val refractEdgeBand: Dp = 6.dp
        val refractMaxOffset: Dp = 2.0.dp

        // 按压态：scale = 0.96f，提亮叠层透明度 +10%（90ms），严禁改 blurRadius
        const val pressedScale: Float = 0.96f
        const val pressedHighlightAlphaBoost: Float = 0.10f
        const val pressAnimDurationMs: Int = 90
    }
}

/**
 * 纯函数四档降级决策器（全覆盖 JVM 单元测试）。
 */
object LiquidGlassTierResolver {

    fun resolveTier(
        sdkInt: Int = Build.VERSION.SDK_INT,
        userMode: SilkBackdropMode,
        isPowerSaveMode: Boolean,
        animatorDurationScale: Float,
        thermalStatus: Int
    ): LiquidGlassTier {
        // Tier 4：温控 >= SEVERE 或用户选择「深色省电」
        if (userMode == SilkBackdropMode.OFF || thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return LiquidGlassTier.TIER_4_DARK_POWER_SAVE
        }
        // Tier 3：API 29–30 或省电模式或关闭系统动画或温控 >= MODERATE
        if (sdkInt < Build.VERSION_CODES.S ||
            isPowerSaveMode ||
            animatorDurationScale <= 0f ||
            thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        ) {
            return LiquidGlassTier.TIER_3_SIMULATED_FROZEN
        }
        // Tier 2：API 31–32 标准共享模糊磨砂（关闭 AGSL 折射）
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
            return LiquidGlassTier.TIER_2_STANDARD_FROSTED
        }
        // Tier 1：API 33+ 完整共享 0.5x 模糊源 + 轻量 AGSL 边缘微折射
        return LiquidGlassTier.TIER_1_FULL_LIQUID
    }

    fun offscreenScaleForTier(tier: LiquidGlassTier): Float {
        return when (tier) {
            LiquidGlassTier.TIER_1_FULL_LIQUID -> LiquidGlassConfig.TIER1_OFFSCREEN_SCALE
            LiquidGlassTier.TIER_2_STANDARD_FROSTED -> LiquidGlassConfig.TIER2_OFFSCREEN_SCALE
            LiquidGlassTier.TIER_3_SIMULATED_FROZEN,
            LiquidGlassTier.TIER_4_DARK_POWER_SAVE -> LiquidGlassConfig.TIER2_OFFSCREEN_SCALE
        }
    }
}

/**
 * 全局复用的单色 1px 静态灰度噪点纹理（128×128 平铺，零逐帧分配）。
 */
internal object GlassNoiseTexture {
    private const val TILE_SIZE = 128

    private val bitmap: Bitmap by lazy {
        val pixels = IntArray(TILE_SIZE * TILE_SIZE)
        var state = 0x5EED1234L
        for (i in pixels.indices) {
            // 确定性 LCG 生成均匀单色微颗粒灰度噪点，视觉细腻无规律条纹
            state = (state * 6364136223846793005L + 1442695040888963407L)
            val luma = ((state ushr 33) and 0xFFL).toInt()
            pixels[i] = (0xFF shl 24) or (luma shl 16) or (luma shl 8) or luma
        }
        Bitmap.createBitmap(pixels, TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
    }

    val tileShader: BitmapShader by lazy {
        BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
}
