package com.framelink.app.logging

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Installs a lightweight uncaught exception wrapper that synchronously flushes crash
 * stack traces into FrameLinkLog (only when the user has enabled diagnostic logging),
 * then delegates to the platform's default crash handler.
 */
object FrameLinkCrashHandler {

    private val installed = AtomicBoolean(false)

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (FrameLinkLog.enabled) {
                    FrameLinkLog.recordCrashSync(thread.name, throwable)
                }
            } catch (_: Throwable) {
                // Never mask the original crash
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
