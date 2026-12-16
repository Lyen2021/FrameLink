package com.framelink.app.webrtc

/**
 * Pure state machine governing the 10-second ICE auto-recovery window:
 * - Triggered only after a peer connection has connected at least once.
 * - Debounces duplicate restartIce() calls within [MIN_RESTART_INTERVAL_MS].
 * - Grants up to [RECOVERY_WINDOW_MS] (10 seconds) for ICE to return to CONNECTED/COMPLETED
 *   before surfacing a terminal failure.
 */
class IceRestartPolicy(
    private val recoveryWindowMs: Long = RECOVERY_WINDOW_MS,
    private val minRestartIntervalMs: Long = MIN_RESTART_INTERVAL_MS
) {
    companion object {
        const val RECOVERY_WINDOW_MS = 10_000L
        const val DISCONNECTED_GRACE_MS = 1_200L
        const val RETRY_TRIGGER_DELAY_MS = 4_500L
        const val MIN_RESTART_INTERVAL_MS = 2_500L
    }

    private var hasConnectedOnce = false
    private var recoveryStartMs: Long = 0L
    private var lastRestartAttemptMs: Long = 0L
    private var attemptCount: Int = 0

    val isRecovering: Boolean
        get() = recoveryStartMs > 0L

    val currentAttemptCount: Int
        get() = attemptCount

    fun reset() {
        hasConnectedOnce = false
        recoveryStartMs = 0L
        lastRestartAttemptMs = 0L
        attemptCount = 0
    }

    /**
     * Marks ICE as CONNECTED/COMPLETED. Returns elapsed recovery duration in ms if we just
     * recovered from a disconnect, or null if this was the initial connection.
     */
    fun onConnected(nowMs: Long): Long? {
        hasConnectedOnce = true
        val elapsed = if (recoveryStartMs > 0L) (nowMs - recoveryStartMs).coerceAtLeast(0L) else null
        recoveryStartMs = 0L
        lastRestartAttemptMs = 0L
        attemptCount = 0
        return elapsed
    }

    /**
     * Enters the 10-second recovery window when ICE drops after a prior connection.
     * Returns true if we entered or are currently within the recovery window;
     * false if ICE never connected yet (initial punch failure should not loop here).
     */
    fun beginRecoveryIfEligible(nowMs: Long): Boolean {
        if (!hasConnectedOnce) return false
        if (recoveryStartMs == 0L) {
            recoveryStartMs = nowMs
            attemptCount = 0
        }
        return !isWindowExpired(nowMs)
    }

    fun remainingWindowMs(nowMs: Long): Long {
        if (recoveryStartMs == 0L) return 0L
        return (recoveryWindowMs - (nowMs - recoveryStartMs)).coerceAtLeast(0L)
    }

    fun isWindowExpired(nowMs: Long): Boolean {
        return recoveryStartMs > 0L && (nowMs - recoveryStartMs) >= recoveryWindowMs
    }

    /**
     * Checks whether a new restartIce() offer/request may be sent right now (respecting both
     * the 10-second window and debounce cooldown).
     */
    fun tryAcquireRestartSlot(nowMs: Long): Boolean {
        if (!hasConnectedOnce) return false
        if (recoveryStartMs > 0L && isWindowExpired(nowMs)) return false
        if (lastRestartAttemptMs > 0L && (nowMs - lastRestartAttemptMs) < minRestartIntervalMs) {
            return false
        }
        if (recoveryStartMs == 0L) {
            recoveryStartMs = nowMs
        }
        lastRestartAttemptMs = nowMs
        attemptCount += 1
        return true
    }
}
