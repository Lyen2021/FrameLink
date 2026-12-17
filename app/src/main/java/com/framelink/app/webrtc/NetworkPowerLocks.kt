package com.framelink.app.webrtc

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.framelink.app.logging.FrameLinkLog

/**
 * Manages low-latency Wi-Fi lock (WIFI_MODE_FULL_LOW_LATENCY on API 29+) and optional
 * CPU partial WakeLock to eliminate Wi-Fi Power-Save Mode (PSM) periodic RTT spikes and
 * background CPU throttling during active P2P streaming.
 */
class NetworkPowerLocks(
    context: Context,
    private val tagPrefix: String
) {
    companion object {
        private const val WAKE_LOCK_MAX_TIMEOUT_MS = 4L * 60L * 60L * 1000L // 4-hour safety cap
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun acquire(withCpuWakeLock: Boolean) {
        synchronized(lock) {
            acquireWifiLockLocked()
            if (withCpuWakeLock) {
                acquireWakeLockLocked()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val wLock = wifiLock
            wifiLock = null
            if (wLock != null) {
                runCatching {
                    if (wLock.isHeld) wLock.release()
                }
                FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "$tagPrefix 已释放 Wi-Fi 低延迟锁" }
            }

            val pLock = wakeLock
            wakeLock = null
            if (pLock != null) {
                runCatching {
                    if (pLock.isHeld) pLock.release()
                }
                FrameLinkLog.i(FrameLinkLog.TAG_CONN) { "$tagPrefix 已释放 CPU 唤醒锁" }
            }
        }
    }

    private fun acquireWifiLockLocked() {
        if (wifiLock?.isHeld == true) return
        val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        runCatching {
            val wl = wm.createWifiLock(mode, "FrameLink:$tagPrefix:WifiLowLatency").apply {
                setReferenceCounted(false)
                acquire()
            }
            wifiLock = wl
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                "$tagPrefix 已开启 Wi-Fi 低延迟锁 (mode=LOW_LATENCY, held=${wl.isHeld})"
            }
        }.onFailure { err ->
            FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                "$tagPrefix 申请 Wi-Fi 低延迟锁失败: ${err.message}"
            }
        }
    }

    private fun acquireWakeLockLocked() {
        if (wakeLock?.isHeld == true) return
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        runCatching {
            val wl = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "FrameLink:$tagPrefix:CpuWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MAX_TIMEOUT_MS)
            }
            wakeLock = wl
            FrameLinkLog.i(FrameLinkLog.TAG_CONN) {
                "$tagPrefix 已开启 CPU 部分唤醒锁 (held=${wl.isHeld})"
            }
        }.onFailure { err ->
            FrameLinkLog.w(FrameLinkLog.TAG_CONN) {
                "$tagPrefix 申请 CPU 唤醒锁失败: ${err.message}"
            }
        }
    }
}
