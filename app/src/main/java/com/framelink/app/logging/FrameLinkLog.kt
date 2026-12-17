package com.framelink.app.logging

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.framelink.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

enum class LogLevel(val code: String) {
    DEBUG("D"),
    INFO("I"),
    WARN("W"),
    ERROR("E")
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formatShort(): String = "${FrameLinkLog.formatTimeOnly(timestampMs)} [${level.code}/$tag] $message"
    fun formatFull(): String = "${FrameLinkLog.formatDateTime(timestampMs)} [${level.code}/$tag] $message"
}

/**
 * Dual-end diagnostic logger for FrameLink (sender + viewer):
 * - Default OFF; when OFF, inline lambdas short-circuit on a single volatile boolean
 *   check with zero lambda/string allocation overhead.
 * - When ON, retains an in-memory 300-entry ring buffer AND appends asynchronously to
 *   rolling files (2 MB per file, max 3 files, 6 MB hard cap).
 * - Automatically masks raw IPv4 / IPv6 / mDNS addresses before persisting.
 */
object FrameLinkLog {

    const val MAX_RING_ENTRIES = 300
    private const val PREFS_NAME = "framelink_log_prefs"
    private const val KEY_ENABLED = "logging_enabled"

    const val TAG_SIG = "SIG"
    const val TAG_ICE = "ICE"
    const val TAG_CONN = "CONN"
    const val TAG_STATS = "STATS"
    const val TAG_BASELINE = "BASELINE"
    const val TAG_THERMAL = "THERMAL"
    const val TAG_AUDIO = "AUDIO"
    const val TAG_CRASH = "CRASH"
    const val TAG_APP = "APP"

    @Volatile
    var enabled: Boolean = false
        private set

    private val _enabledFlow = MutableStateFlow(false)
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    private val _entriesFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val entriesFlow: StateFlow<List<LogEntry>> = _entriesFlow.asStateFlow()

    private val _diskUsageFlow = MutableStateFlow(LogDiskUsage())
    val diskUsageFlow: StateFlow<LogDiskUsage> = _diskUsageFlow.asStateFlow()

    private val ringLock = Any()
    private val ring = ArrayDeque<LogEntry>(MAX_RING_ENTRIES + 1)
    private var nextEntryId = 1L

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var fileWriter: RollingLogFileWriter? = null

    private val timeOnlyFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val dateTimeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }
    private val exportNameFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp

        val logDir = File(appCtx.filesDir, "logs")
        val writer = RollingLogFileWriter(
            logDir = logDir,
            maxFileBytes = RollingLogFileWriter.DEFAULT_MAX_FILE_BYTES,
            maxFiles = RollingLogFileWriter.DEFAULT_MAX_FILES,
            async = true,
            onDiskUsageChanged = { usage -> _diskUsageFlow.value = usage }
        )
        fileWriter = writer

        val savedEnabled = sp.getBoolean(KEY_ENABLED, false)
        enabled = savedEnabled
        _enabledFlow.value = savedEnabled
        refreshDiskUsage()

        if (savedEnabled) {
            preloadRecentLinesFromDisk(writer)
            i(TAG_APP) {
                "FrameLink v${BuildConfig.VERSION_NAME} 启动 · ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})"
            }
        }
    }

    /**
     * Test-only initializer allowing pure JVM unit tests to configure custom log dirs and sync I/O.
     */
    internal fun initForTest(
        logDir: File,
        initialEnabled: Boolean = false,
        maxFileBytes: Long = RollingLogFileWriter.DEFAULT_MAX_FILE_BYTES,
        maxFiles: Int = RollingLogFileWriter.DEFAULT_MAX_FILES,
        async: Boolean = false
    ) {
        prefs = null
        fileWriter?.shutdown()
        fileWriter = RollingLogFileWriter(
            logDir = logDir,
            maxFileBytes = maxFileBytes,
            maxFiles = maxFiles,
            async = async,
            onDiskUsageChanged = { usage -> _diskUsageFlow.value = usage }
        )
        synchronized(ringLock) {
            ring.clear()
            nextEntryId = 1L
            _entriesFlow.value = emptyList()
        }
        enabled = initialEnabled
        _enabledFlow.value = initialEnabled
        refreshDiskUsage()
    }

    fun setEnabled(enable: Boolean) {
        if (enabled == enable) return
        enabled = enable
        _enabledFlow.value = enable
        prefs?.edit()?.putBoolean(KEY_ENABLED, enable)?.apply()
        if (enable) {
            record(LogLevel.INFO, TAG_APP, "诊断日志已开启（内存上限 $MAX_RING_ENTRIES 条，文件上限 2MB×3=6MB）", sanitizeIps = false)
        }
        refreshDiskUsage()
    }

    inline fun d(tag: String, msg: () -> String) {
        if (!enabled) return
        record(LogLevel.DEBUG, tag, msg())
    }

    inline fun i(tag: String, msg: () -> String) {
        if (!enabled) return
        record(LogLevel.INFO, tag, msg())
    }

    inline fun w(tag: String, msg: () -> String) {
        if (!enabled) return
        record(LogLevel.WARN, tag, msg())
    }

    inline fun e(tag: String, throwable: Throwable? = null, msg: () -> String) {
        if (!enabled) return
        val base = msg()
        val full = if (throwable != null) "$base\n${throwable.stackTraceToString()}" else base
        record(LogLevel.ERROR, tag, full)
    }

    fun record(
        level: LogLevel,
        tag: String,
        message: String,
        sanitizeIps: Boolean = true
    ) {
        if (!enabled) return
        val safeMsg = if (sanitizeIps) LogSanitizer.maskIpsInText(message) else message
        val now = System.currentTimeMillis()
        val entry: LogEntry
        val snapshot: List<LogEntry>
        synchronized(ringLock) {
            entry = LogEntry(
                id = nextEntryId++,
                timestampMs = now,
                level = level,
                tag = tag,
                message = safeMsg
            )
            if (ring.size >= MAX_RING_ENTRIES) {
                ring.removeFirst()
            }
            ring.addLast(entry)
            snapshot = ring.toList()
        }
        _entriesFlow.value = snapshot
        fileWriter?.enqueue(entry.formatFull())
    }

    /**
     * Synchronously flushes an uncaught crash report into the rolling log before process death.
     */
    fun recordCrashSync(threadName: String, throwable: Throwable) {
        if (!enabled) return
        val rawMessage = "未捕获崩溃 (thread=$threadName): ${throwable.javaClass.name}: ${throwable.message ?: ""}\n${throwable.stackTraceToString()}"
        val message = LogSanitizer.maskIpsInText(rawMessage)
        val now = System.currentTimeMillis()
        val entry: LogEntry
        synchronized(ringLock) {
            entry = LogEntry(
                id = nextEntryId++,
                timestampMs = now,
                level = LogLevel.ERROR,
                tag = TAG_CRASH,
                message = message
            )
            if (ring.size >= MAX_RING_ENTRIES) {
                ring.removeFirst()
            }
            ring.addLast(entry)
            _entriesFlow.value = ring.toList()
        }
        fileWriter?.flushSync(1_000L)
        fileWriter?.writeImmediate(entry.formatFull())
        refreshDiskUsage()
    }

    fun snapshotEntries(): List<LogEntry> {
        synchronized(ringLock) {
            return ring.toList()
        }
    }

    fun clear() {
        synchronized(ringLock) {
            ring.clear()
            _entriesFlow.value = emptyList()
        }
        fileWriter?.clearAll()
        refreshDiskUsage()
    }

    fun refreshDiskUsage() {
        _diskUsageFlow.value = fileWriter?.diskUsage() ?: LogDiskUsage()
    }

    fun flushSync(timeoutMs: Long = 2_000L) {
        fileWriter?.flushSync(timeoutMs)
        refreshDiskUsage()
    }

    fun exportLogFile(context: Context): File {
        val exportDir = File(context.cacheDir, "log_exports")
        exportDir.mkdirs()
        // Keep export cache tidy: remove previous temporary exports
        exportDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

        val stamp = exportNameFormat.get()?.format(Date()) ?: System.currentTimeMillis().toString()
        val dest = File(exportDir, "framelink-log-$stamp.txt")

        val header = buildString {
            appendLine("========== FrameLink 诊断日志 ==========")
            appendLine("导出时间: ${formatDateTime(System.currentTimeMillis())}")
            appendLine("应用版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("设备型号: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统版本: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("说明: 日志中的 IP 地址已自动脱敏")
            appendLine("========================================")
            appendLine()
        }

        val fallback = snapshotEntries().map { it.formatFull() }
        val writer = fileWriter
        return if (writer != null) {
            writer.exportCombined(dest, header, fallback)
        } else {
            dest.writeText(header + fallback.joinToString("\n") + "\n", Charsets.UTF_8)
            dest
        }
    }

    internal fun formatTimeOnly(timestampMs: Long): String {
        return timeOnlyFormat.get()?.format(Date(timestampMs)) ?: ""
    }

    internal fun formatDateTime(timestampMs: Long): String {
        return dateTimeFormat.get()?.format(Date(timestampMs)) ?: ""
    }

    private fun preloadRecentLinesFromDisk(writer: RollingLogFileWriter) {
        val lines = writer.readRecentLines(MAX_RING_ENTRIES)
        if (lines.isEmpty()) return
        val parsed = ArrayList<LogEntry>(lines.size)
        val linePattern = Regex("""^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) \[([DIWE])/([A-Z0-9_]+)] (.*)$""")
        val parser = dateTimeFormat.get()
        for (line in lines) {
            val m = linePattern.matchEntire(line)
            if (m != null) {
                val ts = runCatching { parser?.parse(m.groupValues[1])?.time }.getOrNull()
                    ?: System.currentTimeMillis()
                val lvl = when (m.groupValues[2]) {
                    "D" -> LogLevel.DEBUG
                    "W" -> LogLevel.WARN
                    "E" -> LogLevel.ERROR
                    else -> LogLevel.INFO
                }
                parsed.add(
                    LogEntry(
                        id = nextEntryId++,
                        timestampMs = ts,
                        level = lvl,
                        tag = m.groupValues[3],
                        message = m.groupValues[4]
                    )
                )
            } else if (parsed.isNotEmpty()) {
                // Multi-line stack trace continuation
                val prev = parsed.removeAt(parsed.lastIndex)
                parsed.add(prev.copy(message = prev.message + "\n" + line))
            }
        }
        synchronized(ringLock) {
            ring.clear()
            parsed.takeLast(MAX_RING_ENTRIES).forEach { ring.addLast(it) }
            _entriesFlow.value = ring.toList()
        }
    }
}
