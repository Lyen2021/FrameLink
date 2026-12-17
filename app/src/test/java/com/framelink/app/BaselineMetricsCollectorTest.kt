package com.framelink.app

import android.os.PowerManager
import com.framelink.app.logging.BaselineMetricsCollector
import com.framelink.app.logging.BaselineRole
import com.framelink.app.logging.BaselineRtcRawReport
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.PercentileStats
import com.framelink.app.logging.ResourceSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class BaselineMetricsCollectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun percentileStatsComputesP50P95MaxAccurately() {
        assertNull(PercentileStats.compute(emptyList()))
        assertNull(PercentileStats.compute(listOf(Double.NaN, Double.POSITIVE_INFINITY)))

        val single = PercentileStats.compute(listOf(42.5))
        assertNotNull(single)
        assertEquals(42.5, single!!.p50, 1e-6)
        assertEquals(42.5, single.p95, 1e-6)
        assertEquals(42.5, single.max, 1e-6)

        // 1..100 => index 0..99: p50 = 50.5, p95 = 95.05, max = 100.0
        val hundred = (1..100).map { it.toDouble() }
        val stats = PercentileStats.compute(hundred)!!
        assertEquals(100, stats.count)
        assertEquals(50.5, stats.p50, 1e-6)
        assertEquals(95.05, stats.p95, 1e-6)
        assertEquals(100.0, stats.max, 1e-6)
    }

    @Test
    fun viewerWaterfallRtcResourceAndSummaryAreMaskedAndExportable() {
        val logDir = tempFolder.newFolder("baseline_viewer")
        FrameLinkLog.initForTest(logDir = logDir, initialEnabled = true, async = false)

        val fakeClock = AtomicLong(10_000L)
        val collector = BaselineMetricsCollector(
            role = BaselineRole.VIEWER,
            modeLabel = "PUBLIC_ROOM",
            targetLabel = "房间 482917 (192.168.1.99)",
            clockMs = { fakeClock.get() },
            asyncWorker = false
        )

        // Waterfall T0 -> T1 -> T2 -> T3 -> T4 -> T5
        collector.markT0Start()
        fakeClock.set(10_310L)
        collector.markMqttReady()
        fakeClock.set(10_490L)
        collector.markSdpOfferEvent()
        fakeClock.set(10_540L)
        collector.markSdpAnswerEvent()
        fakeClock.set(10_580L)
        collector.markFirstLocalIce()
        fakeClock.set(10_615L)
        collector.markFirstRemoteIce()
        fakeClock.set(10_920L)
        collector.markIceConnected()
        fakeClock.set(11_180L)
        collector.markFirstFrameRendered()

        // 1s RTCStats samples (with raw IPv6 addresses that MUST be masked)
        val raw1 = BaselineRtcRawReport(
            timestampUs = 1_000_000.0,
            localCandidateType = "srflx",
            remoteCandidateType = "srflx",
            pairProtocol = "udp",
            localCandidateIp = "2409:8a55:1111:2222::abcd",
            remoteCandidateIp = "2409:8a56:3333:4444::9999",
            currentRttSec = 0.024,
            hasVideoInbound = true,
            videoInTimestampUs = 1_000_000.0,
            videoInWidth = 1080,
            videoInHeight = 2400,
            videoInFps = 59.8,
            videoInBytesReceived = 1_000_000L,
            videoInCodecMime = "video/H265",
            videoInDecoderImpl = "c2.qti.hevc.decoder",
            videoInFramesDecoded = 60L,
            videoInFramesDropped = 1L,
            videoInTotalDecodeTimeSec = 0.18,
            videoInJitterBufferDelaySec = 1.20,
            videoInJitterBufferEmittedCount = 60L,
            videoInJitterSec = 0.002,
            videoInPacketsReceived = 1000L,
            videoInPacketsLost = 2L,
            videoInFreezeCount = 0L,
            videoInTotalFreezesDurationSec = 0.0,
            hasAudioInbound = true,
            audioInTimestampUs = 1_000_000.0,
            audioInBytesReceived = 16_000L,
            audioInPacketsReceived = 50L,
            audioInPacketsLost = 0L,
            audioInJitterBufferDelaySec = 1.0,
            audioInJitterBufferEmittedCount = 50L,
            audioInJitterSec = 0.0015
        )
        fakeClock.set(12_000L)
        collector.onRawRtcStats(raw1)

        val raw2 = raw1.copy(
            timestampUs = 2_000_000.0,
            currentRttSec = 0.036,
            videoInTimestampUs = 2_000_000.0,
            videoInFps = 60.0,
            videoInBytesReceived = 1_750_000L, // +750KB => 6.00 Mbps
            videoInFramesDecoded = 120L,       // +60 frames
            videoInFramesDropped = 2L,
            videoInTotalDecodeTimeSec = 0.42,  // +0.24s / 60 = 4.0ms/frame
            videoInJitterBufferDelaySec = 2.70, // +1.50s / 60 = 25.0ms
            videoInJitterBufferEmittedCount = 120L,
            videoInJitterSec = 0.004,
            videoInPacketsReceived = 1990L,    // +990 recv
            videoInPacketsLost = 12L,          // +10 lost => 1.00%
            videoInFreezeCount = 1L,
            videoInTotalFreezesDurationSec = 0.185,
            audioInTimestampUs = 2_000_000.0,
            audioInBytesReceived = 32_000L,    // +16KB => 128.0 kbps
            audioInPacketsReceived = 100L,
            audioInPacketsLost = 1L,
            audioInJitterBufferDelaySec = 2.1, // +1.1s / 50 = 22.0ms
            audioInJitterBufferEmittedCount = 100L,
            audioInJitterSec = 0.0025
        )
        fakeClock.set(13_000L)
        collector.onRawRtcStats(raw2)

        // 2s Resource samples spanning 600s (10 min): 88% -> 86% (-2% => 12.0%/h), 5000 -> 4900mAh (600mAh/h)
        collector.onResourceSample(
            ResourceSample(
                elapsedMs = 12_000L,
                totalPssMb = 160.0,
                nativePssMb = 70.0,
                dalvikPssMb = 25.0,
                otherPssMb = 65.0,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
                batteryTempC = 34.0,
                batteryPercent = 88.0,
                isCharging = false,
                currentMa = -520.0,
                chargeCounterMah = 5000.0
            )
        )
        collector.onResourceSample(
            ResourceSample(
                elapsedMs = 612_000L,
                totalPssMb = 185.0,
                nativePssMb = 82.0,
                dalvikPssMb = 28.0,
                otherPssMb = 75.0,
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
                batteryTempC = 37.5,
                batteryPercent = 86.0,
                isCharging = false,
                currentMa = -680.0,
                chargeCounterMah = 4900.0
            )
        )

        fakeClock.set(612_400L)
        collector.finishSession("viewer_disconnect")

        val entries = FrameLinkLog.snapshotEntries().filter { it.tag == FrameLinkLog.TAG_BASELINE }
        assertTrue("Expected baseline log entries", entries.isNotEmpty())
        val combined = entries.joinToString("\n") { it.message }

        // Verify IP masking everywhere (never leak raw IPv4 or IPv6)
        assertFalse("Raw IPv4 leaked!", combined.contains("192.168.1.99"))
        assertFalse("Raw local IPv6 leaked!", combined.contains("1111:2222"))
        assertFalse("Raw remote IPv6 leaked!", combined.contains("3333:4444"))
        assertTrue(combined.contains("192.168.*.*"))
        assertTrue(combined.contains("2409:8a55:*:*"))
        assertTrue(combined.contains("2409:8a56:*:*"))

        // Verify Baseline Summary contents
        val summaryEntry = entries.last().message
        assertTrue(summaryEntry.contains("========== BASELINE SUMMARY [VIEWER]"))
        assertTrue(summaryEntry.contains("T0-T1=310ms"))
        assertTrue(summaryEntry.contains("T1-T2=230ms"))
        assertTrue(summaryEntry.contains("T2-T3=40ms"))
        assertTrue(summaryEntry.contains("T3-T4=340ms"))
        assertTrue(summaryEntry.contains("T4-T5=260ms"))
        assertTrue(summaryEntry.contains("total(T0-T5)=1180ms"))
        assertTrue(summaryEntry.contains("srflx->srflx/IPv6/udp"))
        assertTrue(summaryEntry.contains("dec=H265/c2.qti.hevc.decoder"))
        assertTrue(summaryEntry.contains("decodeMs(P50/P95/Max)=4.0/4.0/4.0"))
        assertTrue(summaryEntry.contains("jbMs(P50/P95/Max)=25.0/25.0/25.0"))
        assertTrue(summaryEntry.contains("totals: lost=12 dropped=2 freeze=1(185ms)"))
        assertTrue(summaryEntry.contains("audioIn: bitrateKbps(P50/P95/Max)=128.0/128.0/128.0"))
        assertTrue(summaryEntry.contains("thermalPeak=LIGHT(1)"))
        assertTrue(summaryEntry.contains("drainRate=12.0%/h(600mAh/h)"))

        // Verify summary persisted to rolling log file for export
        val logFile = File(logDir, "framelink.log")
        assertTrue(logFile.exists())
        val diskContent = logFile.readText(Charsets.UTF_8)
        assertTrue(diskContent.contains("BASELINE SUMMARY [VIEWER]"))
        assertFalse(diskContent.contains("1111:2222"))
    }

    @Test
    fun senderMultiRunEmitsSeparateSummariesAndRespectsLogSwitchOff() {
        val logDir = tempFolder.newFolder("baseline_sender")
        // 1. Verify log switch OFF produces zero logs
        FrameLinkLog.initForTest(logDir = logDir, initialEnabled = false, async = false)
        val clock = AtomicLong(1_000L)
        val offCollector = BaselineMetricsCollector(
            role = BaselineRole.SENDER,
            modeLabel = "PUBLIC_ROOM",
            targetLabel = "房间 111222",
            clockMs = { clock.get() },
            asyncWorker = false
        )
        offCollector.markT0Start()
        offCollector.markMqttReady()
        offCollector.beginSenderPeerRun()
        offCollector.onRawRtcStats(
            BaselineRtcRawReport(
                timestampUs = 1_000_000.0,
                hasVideoOutbound = true,
                videoOutTimestampUs = 1_000_000.0,
                videoOutFramesEncoded = 60L,
                videoOutBytesSent = 500_000L
            )
        )
        offCollector.finishSession("sender_stopped")
        assertTrue("Expected zero logs when FrameLinkLog is disabled", FrameLinkLog.snapshotEntries().isEmpty())

        // 2. Enable log and exercise 2 consecutive sender peer runs
        FrameLinkLog.setEnabled(true)
        val sender = BaselineMetricsCollector(
            role = BaselineRole.SENDER,
            modeLabel = "PUBLIC_ROOM",
            targetLabel = "房间 333444",
            clockMs = { clock.get() },
            asyncWorker = false
        )
        clock.set(5_000L)
        sender.markT0Start()
        clock.set(5_280L)
        sender.markMqttReady()

        // Peer run #1
        clock.set(9_000L)
        sender.beginSenderPeerRun()
        clock.set(9_050L)
        sender.markSdpOfferEvent()
        clock.set(9_080L)
        sender.markFirstLocalIce()
        clock.set(9_220L)
        sender.markSdpAnswerEvent()
        clock.set(9_540L)
        sender.markIceConnected()

        val tx1 = BaselineRtcRawReport(
            timestampUs = 1_000_000.0,
            localCandidateType = "host",
            remoteCandidateType = "srflx",
            pairProtocol = "udp",
            localCandidateIp = "192.168.31.10",
            remoteCandidateIp = "112.96.10.23",
            currentRttSec = 0.020,
            availableOutgoingBitrateBps = 12_000_000.0,
            hasVideoOutbound = true,
            videoOutTimestampUs = 1_000_000.0,
            videoOutWidth = 1080,
            videoOutHeight = 2400,
            videoOutFps = 60.0,
            videoOutBytesSent = 1_000_000L,
            videoOutCodecMime = "video/H265",
            videoOutEncoderImpl = "c2.qti.hevc.encoder",
            videoOutFramesEncoded = 60L,
            videoOutTotalEncodeTimeSec = 0.24,
            videoOutQualityLimitationReason = "none",
            videoOutNackCount = 1L,
            videoOutPliCount = 1L,
            videoOutRetransmittedPacketsSent = 3L,
            videoOutRetransmittedBytesSent = 3600L,
            hasAudioOutbound = true,
            audioOutTimestampUs = 1_000_000.0,
            audioOutBytesSent = 16_000L,
            hasAudioRemoteInbound = true,
            audioRemotePacketsLost = 0L,
            audioRemoteFractionLost = 0.0,
            audioRemoteJitterSec = 0.002
        )
        clock.set(10_000L)
        sender.onRawRtcStats(tx1)
        clock.set(11_000L)
        sender.onRawRtcStats(
            tx1.copy(
                timestampUs = 2_000_000.0,
                videoOutTimestampUs = 2_000_000.0,
                videoOutBytesSent = 1_750_000L,
                videoOutFramesEncoded = 120L,
                videoOutTotalEncodeTimeSec = 0.54, // +0.30s / 60 = 5.0ms
                videoOutQualityLimitationReason = "bandwidth",
                videoOutNackCount = 4L,
                videoOutPliCount = 2L,
                videoOutRetransmittedPacketsSent = 8L,
                videoOutRetransmittedBytesSent = 9600L,
                audioOutTimestampUs = 2_000_000.0,
                audioOutBytesSent = 32_000L
            )
        )
        sender.finishSenderPeerRun("viewer_bye")

        // Peer run #2
        clock.set(15_000L)
        sender.beginSenderPeerRun()
        clock.set(15_060L)
        sender.markSdpOfferEvent()
        clock.set(15_200L)
        sender.markSdpAnswerEvent()
        clock.set(15_450L)
        sender.markIceConnected()
        clock.set(16_000L)
        sender.dispose("sender_stopped")

        val summaries = FrameLinkLog.snapshotEntries()
            .filter { it.tag == FrameLinkLog.TAG_BASELINE && it.message.contains("BASELINE SUMMARY [SENDER]") }
        assertEquals("Expected 2 separate sender peer summaries", 2, summaries.size)

        val firstSummary = summaries[0].message
        assertTrue(firstSummary.contains("T0(start)->T1(mqtt)=280ms"))
        assertTrue(firstSummary.contains("enc=H265/c2.qti.hevc.encoder"))
        assertTrue(firstSummary.contains("encodeMs(P50/P95/Max)=5.0/5.0/5.0"))
        assertTrue(firstSummary.contains("lim={none:1,bandwidth:1}"))
        assertTrue(firstSummary.contains("totals: nack=4 pli=2 rtxPkts=8 rtxBytes=9600"))
        assertTrue(firstSummary.contains("availOutMbps(P50/P95/Max)=12.00/12.00/12.00"))
        assertTrue(firstSummary.contains("192.168.*.*->112.96.*.*"))
        assertFalse(firstSummary.contains("192.168.31.10"))
        assertFalse(firstSummary.contains("112.96.10.23"))
    }
}
