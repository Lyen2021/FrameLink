package com.framelink.app.logging

import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class LogDiskUsage(
    val fileCount: Int = 0,
    val totalBytes: Long = 0L
)

/**
 * Asynchronous rolling file writer with strict disk bounds:
 * default 2 MB per file, max 3 files (framelink.log, .1, .2) => 6 MB hard cap.
 */
class RollingLogFileWriter(
    private val logDir: File,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val baseFileName: String = DEFAULT_BASE_NAME,
    private val async: Boolean = true,
    private val onDiskUsageChanged: ((LogDiskUsage) -> Unit)? = null
) {
    companion object {
        const val DEFAULT_MAX_FILE_BYTES = 2L * 1024L * 1024L // 2 MB
        const val DEFAULT_MAX_FILES = 3 // 6 MB total cap
        const val DEFAULT_BASE_NAME = "framelink.log"
    }

    private val ioLock = Any()
    private val executor: ExecutorService? = if (async) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "FrameLinkLogWriter").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    } else {
        null
    }

    private fun fileForIndex(index: Int): File {
        return if (index == 0) File(logDir, baseFileName)
        else File(logDir, "$baseFileName.$index")
    }

    fun enqueue(line: String) {
        val exec = executor
        if (exec != null) {
            runCatching {
                exec.execute {
                    runCatching { writeLocked(line) }
                }
            }
        } else {
            runCatching { writeLocked(line) }
        }
    }

    fun writeImmediate(line: String) {
        runCatching { writeLocked(line) }
    }

    private fun writeLocked(line: String) {
        synchronized(ioLock) {
            if (!logDir.exists()) {
                logDir.mkdirs()
            }
            var bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            if (bytes.size.toLong() > maxFileBytes) {
                val allowed = maxFileBytes.toInt().coerceAtLeast(1)
                bytes = bytes.copyOf(allowed)
                bytes[bytes.lastIndex] = '\n'.code.toByte()
            }

            val active = fileForIndex(0)
            if (active.exists() && active.length() + bytes.size.toLong() > maxFileBytes) {
                rotateLocked()
            }

            FileOutputStream(active, true).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            onDiskUsageChanged?.invoke(computeDiskUsageLocked())
        }
    }

    private fun rotateLocked() {
        val safeMax = maxFiles.coerceAtLeast(1)
        if (safeMax == 1) {
            val active = fileForIndex(0)
            if (active.exists()) active.delete()
            return
        }
        // Delete oldest file and shift .1 -> .2, active -> .1
        for (idx in (safeMax - 1) downTo 1) {
            val dst = fileForIndex(idx)
            val src = fileForIndex(idx - 1)
            if (dst.exists()) {
                dst.delete()
            }
            if (src.exists()) {
                if (!src.renameTo(dst)) {
                    // Fallback copy+delete if rename fails on some filesystems
                    runCatching {
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    }
                }
            }
        }
        // Clean up any stale files above maxFiles - 1
        logDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("$baseFileName.")) {
                val suffix = file.name.removePrefix("$baseFileName.").toIntOrNull()
                if (suffix != null && suffix >= safeMax) {
                    file.delete()
                }
            }
        }
    }

    fun flushSync(timeoutMs: Long = 2_000L) {
        val exec = executor ?: return
        val latch = CountDownLatch(1)
        val submitted = runCatching {
            exec.execute { latch.countDown() }
        }.isSuccess
        if (submitted) {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        }
    }

    fun listOrderedFilesOldestFirst(): List<File> {
        synchronized(ioLock) {
            val result = ArrayList<File>(maxFiles)
            for (idx in (maxFiles - 1) downTo 0) {
                val f = fileForIndex(idx)
                if (f.exists() && f.isFile && f.length() > 0L) {
                    result.add(f)
                }
            }
            return result
        }
    }

    fun diskUsage(): LogDiskUsage {
        synchronized(ioLock) {
            return computeDiskUsageLocked()
        }
    }

    private fun computeDiskUsageLocked(): LogDiskUsage {
        var count = 0
        var total = 0L
        for (idx in 0 until maxFiles) {
            val f = fileForIndex(idx)
            if (f.exists() && f.isFile) {
                count++
                total += f.length()
            }
        }
        return LogDiskUsage(fileCount = count, totalBytes = total)
    }

    fun readRecentLines(maxLines: Int): List<String> {
        if (maxLines <= 0) return emptyList()
        flushSync(1_000L)
        synchronized(ioLock) {
            val deque = ArrayDeque<String>(maxLines + 1)
            val files = listOrderedFilesOldestFirst()
            for (file in files) {
                runCatching {
                    file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                        seq.forEach { line ->
                            if (line.isNotEmpty()) {
                                if (deque.size >= maxLines) {
                                    deque.removeFirst()
                                }
                                deque.addLast(line)
                            }
                        }
                    }
                }
            }
            return deque.toList()
        }
    }

    fun exportCombined(destFile: File, header: String, fallbackLines: List<String> = emptyList()): File {
        flushSync(2_000L)
        synchronized(ioLock) {
            destFile.parentFile?.mkdirs()
            val files = listOrderedFilesOldestFirst()
            FileOutputStream(destFile, false).use { out ->
                if (header.isNotEmpty()) {
                    out.write(header.toByteArray(Charsets.UTF_8))
                }
                if (files.isNotEmpty()) {
                    val buf = ByteArray(8192)
                    for (file in files) {
                        file.inputStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                            }
                        }
                    }
                } else if (fallbackLines.isNotEmpty()) {
                    for (line in fallbackLines) {
                        out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    }
                } else {
                    out.write("(暂无日志记录)\n".toByteArray(Charsets.UTF_8))
                }
                out.flush()
            }
            return destFile
        }
    }

    fun clearAll() {
        flushSync(1_500L)
        synchronized(ioLock) {
            for (idx in 0 until maxFiles) {
                val f = fileForIndex(idx)
                if (f.exists()) f.delete()
            }
            logDir.listFiles()?.forEach { f ->
                if (f.name == baseFileName || f.name.startsWith("$baseFileName.")) {
                    f.delete()
                }
            }
        }
    }

    fun shutdown() {
        flushSync(1_000L)
        executor?.shutdown()
    }
}
