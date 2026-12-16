package com.framelink.app

import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogSanitizer
import com.framelink.app.logging.RollingLogFileWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class Stage3LoggingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun disabledLoggerHasZeroLambdaInvocationOverhead() {
        val logDir = tempFolder.newFolder("logs_off")
        FrameLinkLog.initForTest(logDir = logDir, initialEnabled = false, async = false)

        val evaluated = AtomicInteger(0)
        FrameLinkLog.d(FrameLinkLog.TAG_SIG) {
            evaluated.incrementAndGet()
            "debug should not evaluate"
        }
        FrameLinkLog.i(FrameLinkLog.TAG_STATS) {
            evaluated.incrementAndGet()
            "info should not evaluate"
        }
        FrameLinkLog.w(FrameLinkLog.TAG_THERMAL) {
            evaluated.incrementAndGet()
            "warn should not evaluate"
        }
        FrameLinkLog.e(FrameLinkLog.TAG_CONN) {
            evaluated.incrementAndGet()
            "error should not evaluate"
        }
        FrameLinkLog.recordCrashSync("main", IllegalStateException("ignored when off"))

        assertFalse(FrameLinkLog.enabled)
        assertEquals(0, evaluated.get())
        assertTrue(FrameLinkLog.snapshotEntries().isEmpty())
        assertEquals(0, FrameLinkLog.diskUsageFlow.value.fileCount)
        assertEquals(0L, FrameLinkLog.diskUsageFlow.value.totalBytes)
    }

    @Test
    fun ringBufferCapsAt300EntriesAndEvictsOldestFirst() {
        val logDir = tempFolder.newFolder("logs_ring")
        FrameLinkLog.initForTest(logDir = logDir, initialEnabled = true, async = false)

        for (i in 1..450) {
            FrameLinkLog.i(FrameLinkLog.TAG_STATS) { "tick #$i" }
        }

        val entries = FrameLinkLog.snapshotEntries()
        assertEquals(300, entries.size)
        assertEquals("tick #151", entries.first().message)
        assertEquals("tick #450", entries.last().message)

        FrameLinkLog.clear()
        assertTrue(FrameLinkLog.snapshotEntries().isEmpty())
        assertEquals(0, FrameLinkLog.diskUsageFlow.value.fileCount)
    }

    @Test
    fun rollingFileWriterRespectsPerFileAndMaxThreeFileCaps() {
        val logDir = tempFolder.newFolder("logs_roll")
        // Small cap (1 KB x 3 = 3 KB) to exercise full multi-rotation deterministically
        val maxPerFile = 1024L
        val writer = RollingLogFileWriter(
            logDir = logDir,
            maxFileBytes = maxPerFile,
            maxFiles = 3,
            async = true
        )

        try {
            val payload = "A".repeat(120)
            for (i in 1..60) {
                writer.enqueue("line-$i-$payload")
            }
            writer.flushSync(3_000L)

            val usage = writer.diskUsage()
            assertTrue("Expected at most 3 files, got ${usage.fileCount}", usage.fileCount in 1..3)
            assertTrue(
                "Total bytes ${usage.totalBytes} exceeded 3x cap ${maxPerFile * 3}",
                usage.totalBytes <= maxPerFile * 3
            )
            val files = writer.listOrderedFilesOldestFirst()
            files.forEach { file ->
                assertTrue("Single file ${file.name} size ${file.length()} exceeded $maxPerFile", file.length() <= maxPerFile)
            }

            // Export combines oldest -> newest in chronological order
            val exported = File(tempFolder.root, "combined.txt")
            writer.exportCombined(exported, header = "HEADER\n")
            val text = exported.readText(Charsets.UTF_8)
            assertTrue(text.startsWith("HEADER\n"))
            assertTrue(text.contains("line-60-"))
            assertFalse("Oldest rotated lines should have been evicted", text.contains("line-1-"))

            // Clear deletes every rolling file
            writer.clearAll()
            assertEquals(0, writer.diskUsage().fileCount)
            assertEquals(0L, writer.diskUsage().totalBytes)
        } finally {
            writer.shutdown()
        }
    }

    @Test
    fun sanitizerMasksIpv4Ipv6MdnsAndIceCandidatesWithoutCorruptingTimestamps() {
        assertEquals("192.168.*.*", LogSanitizer.maskIp("192.168.1.25"))
        assertEquals("112.96.*.*", LogSanitizer.maskIp("112.96.10.23"))
        assertEquals("2409:8a55:*:*", LogSanitizer.maskIp("2409:8a55:1234:5678::abcd"))
        assertEquals("fe80:*:*", LogSanitizer.maskIp("fe80::1234:abcd"))
        assertEquals("*.local", LogSanitizer.maskIp("a1b2c3d4-e5f6.local"))
        assertEquals("127.0.0.1", LogSanitizer.maskIp("127.0.0.1"))
        assertEquals("::1", LogSanitizer.maskIp("::1"))

        val cand = "candidate:1 1 udp 1686052607 112.96.10.23 40123 typ srflx raddr 192.168.1.10 rport 55555"
        val summary = LogSanitizer.summarizeIceCandidate(cand)
        assertTrue(summary.contains("typ=srflx"))
        assertTrue(summary.contains("112.96.*.*:40123"))
        assertTrue(summary.contains("raddr=192.168.*.*:55555"))
        assertFalse(summary.contains("10.23"))
        assertFalse(summary.contains("1.10"))

        val freeText = "01:48:48 connected ws://192.168.31.88:9876 and [2409:8a55:9988::42]"
        val masked = LogSanitizer.maskIpsInText(freeText)
        assertTrue(masked.contains("01:48:48"))
        assertTrue(masked.contains("192.168.*.*:9876"))
        assertTrue(masked.contains("2409:8a55:*:*"))
        assertFalse(masked.contains("31.88"))
        assertFalse(masked.contains("9988"))
    }

    @Test
    fun crashSyncRecordFlushesImmediatelyWhenEnabled() {
        val logDir = tempFolder.newFolder("logs_crash")
        FrameLinkLog.initForTest(logDir = logDir, initialEnabled = true, async = true)

        FrameLinkLog.recordCrashSync("RenderThread", RuntimeException("boom from 10.20.30.40"))
        val lines = FrameLinkLog.snapshotEntries()
        assertEquals(1, lines.size)
        assertEquals(FrameLinkLog.TAG_CRASH, lines.first().tag)
        assertTrue(lines.first().message.contains("10.20.*.*"))
        assertFalse(lines.first().message.contains("30.40"))

        val exported = File(tempFolder.root, "crash_export.txt")
        val logFile = File(logDir, RollingLogFileWriter.DEFAULT_BASE_NAME)
        assertTrue("Crash must be flushed to disk synchronously", logFile.exists() && logFile.length() > 0L)
        assertTrue(logFile.readText(Charsets.UTF_8).contains("RuntimeException"))
        exported.delete()
    }
}
