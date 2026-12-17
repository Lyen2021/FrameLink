package com.framelink.app

import android.os.PowerManager
import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.ui.theme.LiquidGlassCapabilities
import com.framelink.app.ui.theme.SilkAuroraShaderSource
import com.framelink.app.ui.theme.SilkBackdropCapabilities
import com.framelink.app.ui.theme.SilkBackdropConfig
import com.framelink.app.ui.theme.SilkBackdropMode
import com.framelink.app.ui.theme.SilkPhaseClock
import com.framelink.app.ui.theme.SilkRenderTier
import com.framelink.app.ui.theme.SilkRipplePool
import com.framelink.app.ui.theme.glass.LiquidGlassConfig
import com.framelink.app.ui.theme.glass.LiquidGlassRefractionShaderSource
import com.framelink.app.ui.theme.glass.LiquidGlassTier
import com.framelink.app.ui.theme.glass.LiquidGlassTierResolver
import com.framelink.app.webrtc.IceRestartPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class Stage3LiquidGlassAndReconnectTest {

    @Test
    fun silkBackdropTiersAutoFreezeAndThreeModeStorageWorkCorrectly() {
        assertFalse(LiquidGlassCapabilities.supportsRuntimeBlur(29))
        assertFalse(LiquidGlassCapabilities.supportsRuntimeBlur(30))
        assertTrue(LiquidGlassCapabilities.supportsRuntimeBlur(31))
        assertTrue(LiquidGlassCapabilities.supportsRuntimeBlur(35))

        // API 33+ AGSL, API 31-32 Canvas feathered, API 29-30 legacy low-fps/static
        assertEquals(SilkRenderTier.LEGACY_STATIC_LOW_FPS, SilkBackdropCapabilities.renderTierForApi(29))
        assertEquals(SilkRenderTier.LEGACY_STATIC_LOW_FPS, SilkBackdropCapabilities.renderTierForApi(30))
        assertEquals(SilkRenderTier.CANVAS_FEATHERED, SilkBackdropCapabilities.renderTierForApi(31))
        assertEquals(SilkRenderTier.CANVAS_FEATHERED, SilkBackdropCapabilities.renderTierForApi(32))
        assertEquals(SilkRenderTier.AGSL_SHADER, SilkBackdropCapabilities.renderTierForApi(33))
        assertEquals(SilkRenderTier.AGSL_SHADER, SilkBackdropCapabilities.renderTierForApi(35))

        // Auto-freeze on power save, animator scale 0, or thermal >= MODERATE
        assertFalse(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = false,
                animatorDurationScale = 1f,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE
            )
        )
        assertFalse(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = false,
                animatorDurationScale = 1f,
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT
            )
        )
        assertTrue(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = true,
                animatorDurationScale = 1f,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE
            )
        )
        assertTrue(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = false,
                animatorDurationScale = 0f,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE
            )
        )
        assertTrue(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = false,
                animatorDurationScale = 1f,
                thermalStatus = PowerManager.THERMAL_STATUS_MODERATE
            )
        )
        assertTrue(
            SilkBackdropCapabilities.shouldAutoFreeze(
                isPowerSaveMode = false,
                animatorDurationScale = 1f,
                thermalStatus = PowerManager.THERMAL_STATUS_SEVERE
            )
        )

        // Default mode & 3-tier persistence key round-trip
        assertEquals(
            SilkBackdropMode.FULL,
            SilkBackdropCapabilities.defaultModeForDevice(false, false, 1f, sdkInt = 34)
        )
        assertEquals(
            SilkBackdropMode.STATIC,
            SilkBackdropCapabilities.defaultModeForDevice(true, false, 1f, sdkInt = 34)
        )
        assertEquals(
            SilkBackdropMode.STATIC,
            SilkBackdropCapabilities.defaultModeForDevice(false, false, 1f, sdkInt = 30)
        )
        SilkBackdropMode.entries.forEach { mode ->
            assertEquals(mode, SilkBackdropMode.fromStorageKey(mode.storageKey))
        }
        assertNull(SilkBackdropMode.fromStorageKey("UNKNOWN"))
    }

    @Test
    fun silkPhaseClockWrapsSeamlesslyAcrossAllThreeNonCommensuratePeriods() {
        val periods = listOf(
            SilkBackdropConfig.PERIOD_1_SEC,
            SilkBackdropConfig.PERIOD_2_SEC,
            SilkBackdropConfig.PERIOD_3_SEC
        )
        val eps = 1e-4
        for (period in periods) {
            val before = SilkPhaseClock.compute(period - eps)
            val after = SilkPhaseClock.compute(period + eps)
            assertTrue(abs(sin(before.p1) - sin(after.p1)) < 1e-3)
            assertTrue(abs(cos(before.p1) - cos(after.p1)) < 1e-3)
            assertTrue(abs(sin(before.p2) - sin(after.p2)) < 1e-3)
            assertTrue(abs(cos(before.p2) - cos(after.p2)) < 1e-3)
            assertTrue(abs(sin(before.p3) - sin(after.p3)) < 1e-3)
            assertTrue(abs(cos(before.p3) - cos(after.p3)) < 1e-3)
        }

        // Long-running Double modulo remains bounded in [0, 2*PI) without precision blow-up
        val farFuture = SilkPhaseClock.compute(36_000.5)
        val twoPi = (2.0 * PI).toFloat()
        assertTrue(farFuture.p1 in 0f..twoPi)
        assertTrue(farFuture.p2 in 0f..twoPi)
        assertTrue(farFuture.p3 in 0f..twoPi)

        // Guard critical AGSL single-pass tuned parameters (capsule, no black center, thin light wave)
        val src = SilkAuroraShaderSource.AGSL
        assertTrue(src.contains("float2(1.15, 2.65)"))
        assertTrue(src.contains("0.30 * q"))
        assertTrue(src.contains("0.14 * r"))
        assertTrue(src.contains("smoothstep(0.0, 0.045, dist)"))
        assertTrue(src.contains("smoothstep(0.0, 0.08, age)"))
        assertTrue(src.contains("rawWave * 0.25"))
        assertTrue(src.contains("clamp(hDeltaRaw, -0.025, 0.11)"))
        assertTrue(src.contains("max(hSilk * 0.90, hSilk + hDelta)"))
        assertTrue(src.contains("delta * 26.0"))
        assertTrue(src.contains("0.009248")) // 2 * 0.068^2
        assertTrue(src.contains("0.50 * age"))
        assertTrue(src.contains("-1.85 * age"))
        assertTrue(src.contains("0.022 * shearWave"))
        assertTrue(src.contains("0.085"))
        assertTrue(src.contains("* 4.2"))
        assertTrue(src.contains("* 0.14"))
        assertTrue(src.contains(", 8.5)"))
        assertTrue(src.contains("spec1 * 0.12"))
        assertTrue(src.contains("3.0 / 255.0"))
        assertEquals(0.50f, SilkBackdropConfig.OFFSCREEN_SCALE, 1e-4f)
        assertEquals(0.018f, SilkBackdropConfig.REFRACT_STRENGTH, 1e-5f)
    }

    @Test
    fun silkRipplePoolEnforcesCapsuleFifo14DistanceInjectionAndSubdivision() {
        val pool = SilkRipplePool()
        assertEquals(14, pool.capacity)

        // Distance-driven injection rule: dist >= 0.025 OR (elapsedMs >= 18 && dist >= 0.005)
        assertTrue(pool.shouldInjectMove(distNorm = 0.025f, elapsedMs = 2L))
        assertFalse(pool.shouldInjectMove(distNorm = 0.024f, elapsedMs = 17L))
        assertTrue(pool.shouldInjectMove(distNorm = 0.005f, elapsedMs = 18L))
        assertFalse(pool.shouldInjectMove(distNorm = 0.004f, elapsedMs = 30L))

        // Long move > 0.12 subdivides into 2 continuous head-to-tail segments
        val parts = pool.addStroke(0.0f, 0.0f, 0.20f, 0.0f)
        assertEquals(2, parts)
        assertEquals(2, pool.activeCount())
        assertEquals(0.0f, pool.slots[0].ax, 1e-5f)
        assertEquals(0.10f, pool.slots[0].bx, 1e-5f)
        assertEquals(0.10f, pool.slots[1].ax, 1e-5f)
        assertEquals(0.20f, pool.slots[1].bx, 1e-5f)

        // Reset and test strict 14-slot FIFO eviction with 16 taps
        pool.clear()
        for (i in 1..16) {
            pool.addTap(x = i * 0.01f, y = -i * 0.01f)
            pool.advance(0.05f)
        }
        assertEquals(14, pool.activeCount())
        val activeIndices = pool.slots.filter { it.active }.map { (it.ax * 100f + 0.5f).toInt() }.sorted()
        assertEquals((3..16).toList(), activeIndices)

        // Advance past 2.25s lifetime -> all capsules dissipate cleanly
        assertFalse(pool.advance(2.3f))
        assertEquals(0, pool.activeCount())
        assertFalse(pool.hasActiveRipples())
    }

    @Test
    fun liquidGlassFourTierDegradationAndConfigGuardsHold() {
        // Tier 1: API 33+ normal conditions (both FULL & STATIC use shared blurred source)
        assertEquals(
            LiquidGlassTier.TIER_1_FULL_LIQUID,
            LiquidGlassTierResolver.resolveTier(33, SilkBackdropMode.FULL, false, 1f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(
            LiquidGlassTier.TIER_1_FULL_LIQUID,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.STATIC, false, 1f, PowerManager.THERMAL_STATUS_LIGHT)
        )
        assertEquals(0.50f, LiquidGlassTierResolver.offscreenScaleForTier(LiquidGlassTier.TIER_1_FULL_LIQUID), 1e-4f)

        // Tier 2: API 31–32 standard shared blurred frosted glass (0.4x, no AGSL refraction)
        assertEquals(
            LiquidGlassTier.TIER_2_STANDARD_FROSTED,
            LiquidGlassTierResolver.resolveTier(31, SilkBackdropMode.FULL, false, 1f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(
            LiquidGlassTier.TIER_2_STANDARD_FROSTED,
            LiquidGlassTierResolver.resolveTier(32, SilkBackdropMode.STATIC, false, 1f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(0.40f, LiquidGlassTierResolver.offscreenScaleForTier(LiquidGlassTier.TIER_2_STANDARD_FROSTED), 1e-4f)

        // Tier 3: API 29–30 / Power Save / Animator Scale 0 / Thermal MODERATE
        assertEquals(
            LiquidGlassTier.TIER_3_SIMULATED_FROZEN,
            LiquidGlassTierResolver.resolveTier(30, SilkBackdropMode.FULL, false, 1f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(
            LiquidGlassTier.TIER_3_SIMULATED_FROZEN,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.FULL, true, 1f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(
            LiquidGlassTier.TIER_3_SIMULATED_FROZEN,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.FULL, false, 0f, PowerManager.THERMAL_STATUS_NONE)
        )
        assertEquals(
            LiquidGlassTier.TIER_3_SIMULATED_FROZEN,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.FULL, false, 1f, PowerManager.THERMAL_STATUS_MODERATE)
        )

        // Tier 4: Thermal >= SEVERE OR user selected Dark Power Save (OFF)
        assertEquals(
            LiquidGlassTier.TIER_4_DARK_POWER_SAVE,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.FULL, false, 1f, PowerManager.THERMAL_STATUS_SEVERE)
        )
        assertEquals(
            LiquidGlassTier.TIER_4_DARK_POWER_SAVE,
            LiquidGlassTierResolver.resolveTier(35, SilkBackdropMode.OFF, false, 1f, PowerManager.THERMAL_STATUS_NONE)
        )

        // Visual spec parameter guard
        assertEquals(1.18f, LiquidGlassConfig.Card.saturationBoost, 1e-4f)
        assertEquals(0.42f, LiquidGlassConfig.Card.tintAlpha, 1e-4f)
        assertEquals(0.028f, LiquidGlassConfig.Card.noiseAlpha, 1e-4f)
        assertEquals(0.985f, LiquidGlassConfig.Card.pressedScale, 1e-4f)
        assertEquals(1.22f, LiquidGlassConfig.Pill.saturationBoost, 1e-4f)
        assertEquals(0.34f, LiquidGlassConfig.Pill.tintAlpha, 1e-4f)
        assertEquals(0.022f, LiquidGlassConfig.Pill.noiseAlpha, 1e-4f)
        assertEquals(0.96f, LiquidGlassConfig.Pill.pressedScale, 1e-4f)

        // Guard: refraction AGSL must NOT contain any blur loop (for/while)
        val refractAgsl = LiquidGlassRefractionShaderSource.AGSL
        assertTrue(refractAgsl.contains("uniform shader uBackdrop;"))
        assertFalse(refractAgsl.contains("for ("))
        assertFalse(refractAgsl.contains("while ("))
    }

    @Test
    fun iceRestartPolicyEnforcesTenSecondRecoveryWindowAndDebounce() {
        val policy = IceRestartPolicy()

        // Not eligible before first successful connection
        assertFalse(policy.beginRecoveryIfEligible(1_000L))
        assertFalse(policy.tryAcquireRestartSlot(1_000L))

        // Initial connection succeeds -> returns null elapsed recovery time
        assertNull(policy.onConnected(2_000L))
        assertFalse(policy.isRecovering)

        // Disconnect at t = 10_000ms -> enters 10-second recovery window
        assertTrue(policy.beginRecoveryIfEligible(10_000L))
        assertTrue(policy.isRecovering)
        assertEquals(10_000L, policy.remainingWindowMs(10_000L))

        // First restart slot granted at 11_200ms
        assertTrue(policy.tryAcquireRestartSlot(11_200L))
        assertEquals(1, policy.currentAttemptCount)

        // Duplicate request within 2.5s debounce window is rejected
        assertFalse(policy.tryAcquireRestartSlot(12_500L))

        // Retry slot granted after debounce cooldown inside 10s window
        assertTrue(policy.tryAcquireRestartSlot(15_700L))
        assertEquals(2, policy.currentAttemptCount)

        // Recovered at t = 16_800ms -> reports 6_800ms recovery time and clears state
        val recoveredMs = policy.onConnected(16_800L)
        assertEquals(6_800L, recoveredMs)
        assertFalse(policy.isRecovering)

        // Second disconnect that exceeds full 10-second window expires cleanly
        assertTrue(policy.beginRecoveryIfEligible(30_000L))
        assertFalse(policy.isWindowExpired(39_999L))
        assertTrue(policy.isWindowExpired(40_000L))
        assertFalse(policy.tryAcquireRestartSlot(40_000L))
    }

    @Test
    fun signalingProtocolEncodesAndDecodesIceRestartAndReOffer() {
        val req = SignalingMessage.iceRestart("viewer_disconnected")
        val decodedReq = SignalingMessage.decode(SignalingMessage.encode(req))
        assertNotNull(decodedReq)
        assertEquals(SignalingMessage.TYPE_ICE_RESTART, decodedReq?.type)
        assertEquals(SignalingMessage.ROLE_VIEWER, decodedReq?.role)
        assertEquals("viewer_disconnected", decodedReq?.reason)
        assertEquals(true, decodedReq?.iceRestart)

        val reOffer = SignalingMessage.offer("v=0\r\n", iceRestart = true)
        val decodedOffer = SignalingMessage.decode(SignalingMessage.encode(reOffer))
        assertNotNull(decodedOffer)
        assertEquals(SignalingMessage.TYPE_OFFER, decodedOffer?.type)
        assertEquals(true, decodedOffer?.iceRestart)
    }
}
