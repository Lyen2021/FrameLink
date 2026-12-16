package com.framelink.app

import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.ui.theme.LiquidGlassCapabilities
import com.framelink.app.ui.theme.WaterRippleCapabilities
import com.framelink.app.webrtc.IceRestartPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage3LiquidGlassAndReconnectTest {

    @Test
    fun liquidGlassAndWaterRippleCapabilitiesDegradeGracefully() {
        assertFalse(LiquidGlassCapabilities.supportsRuntimeBlur(29))
        assertFalse(LiquidGlassCapabilities.supportsRuntimeBlur(30))
        assertTrue(LiquidGlassCapabilities.supportsRuntimeBlur(31))
        assertTrue(LiquidGlassCapabilities.supportsRuntimeBlur(35))

        assertTrue(WaterRippleCapabilities.shouldEnableByDefault(isLowRamDevice = false, isPowerSaveMode = false, animatorDurationScale = 1f))
        assertFalse(WaterRippleCapabilities.shouldEnableByDefault(isLowRamDevice = true, isPowerSaveMode = false, animatorDurationScale = 1f))
        assertFalse(WaterRippleCapabilities.shouldEnableByDefault(isLowRamDevice = false, isPowerSaveMode = true, animatorDurationScale = 1f))
        assertFalse(WaterRippleCapabilities.shouldEnableByDefault(isLowRamDevice = false, isPowerSaveMode = false, animatorDurationScale = 0f))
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
