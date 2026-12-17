package com.framelink.app.logging

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.RTCStatsReport
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

enum class BaselineRole(val label: String) {
    SENDER("SENDER"),
    VIEWER("VIEWER")
}

data class PercentileStats(
    val count: Int,
    val p50: Double,
    val p95: Double,
    val max: Double
) {
    fun format(decimals: Int = 1): String {
        val pattern = "%.${decimals}f/%.${decimals}f/%.${decimals}f"
        return String.format(Locale.US, pattern, p50, p95, max)
    }

    companion object {
        fun compute(values: List<Double>): PercentileStats? {
            if (values.isEmpty()) return null
            val valid = values.filter { it.isFinite() }
            if (valid.isEmpty()) return null
            val sorted = valid.sorted()
            return PercentileStats(
                count = sorted.size,
                p50 = percentile(sorted, 0.50),
                p95 = percentile(sorted, 0.95),
                max = sorted.last()
            )
        }

        internal fun percentile(sortedAsc: List<Double>, p: Double): Double {
            if (sortedAsc.isEmpty()) return Double.NaN
            if (sortedAsc.size == 1) return sortedAsc[0]
            val clamped = p.coerceIn(0.0, 1.0)
            val index = clamped * (sortedAsc.size - 1)
            val lower = floor(index).toInt()
            val upper = ceil(index).toInt()
            if (lower == upper) return sortedAsc[lower]
            val fraction = index - lower
            return sortedAsc[lower] + (sortedAsc[upper] - sortedAsc[lower]) * fraction
        }
    }
}

/**
 * Pure data snapshot extracted from an RTCStatsReport on WebRTC's callback thread
 * so no native RTCStatsReport reference ever crosses thread boundaries.
 */
data class BaselineRtcRawReport(
    val timestampUs: Double,
    // Active candidate-pair
    val localCandidateType: String = "",
    val remoteCandidateType: String = "",
    val pairProtocol: String = "",
    val localCandidateIp: String = "",
    val remoteCandidateIp: String = "",
    val currentRttSec: Double = -1.0,
    val availableOutgoingBitrateBps: Double = -1.0,
    // Video outbound (sender)
    val hasVideoOutbound: Boolean = false,
    val videoOutTimestampUs: Double = 0.0,
    val videoOutWidth: Int = 0,
    val videoOutHeight: Int = 0,
    val videoOutFps: Double = -1.0,
    val videoOutBytesSent: Long = 0L,
    val videoOutCodecMime: String = "",
    val videoOutEncoderImpl: String = "",
    val videoOutFramesEncoded: Long = 0L,
    val videoOutTotalEncodeTimeSec: Double = 0.0,
    val videoOutQualityLimitationReason: String = "",
    val videoOutNackCount: Long = 0L,
    val videoOutPliCount: Long = 0L,
    val videoOutRetransmittedPacketsSent: Long = 0L,
    val videoOutRetransmittedBytesSent: Long = 0L,
    // Video inbound (viewer)
    val hasVideoInbound: Boolean = false,
    val videoInTimestampUs: Double = 0.0,
    val videoInWidth: Int = 0,
    val videoInHeight: Int = 0,
    val videoInFps: Double = -1.0,
    val videoInBytesReceived: Long = 0L,
    val videoInCodecMime: String = "",
    val videoInDecoderImpl: String = "",
    val videoInFramesDecoded: Long = 0L,
    val videoInFramesDropped: Long = 0L,
    val videoInTotalDecodeTimeSec: Double = 0.0,
    val videoInJitterBufferDelaySec: Double = 0.0,
    val videoInJitterBufferEmittedCount: Long = 0L,
    val videoInJitterSec: Double = -1.0,
    val videoInPacketsReceived: Long = 0L,
    val videoInPacketsLost: Long = 0L,
    val videoInFreezeCount: Long = 0L,
    val videoInTotalFreezesDurationSec: Double = 0.0,
    // Audio outbound (sender) + remote-inbound RTCP feedback
    val hasAudioOutbound: Boolean = false,
    val audioOutTimestampUs: Double = 0.0,
    val audioOutBytesSent: Long = 0L,
    val hasAudioRemoteInbound: Boolean = false,
    val audioRemotePacketsLost: Long = 0L,
    val audioRemoteFractionLost: Double = -1.0,
    val audioRemoteJitterSec: Double = -1.0,
    // Audio inbound (viewer)
    val hasAudioInbound: Boolean = false,
    val audioInTimestampUs: Double = 0.0,
    val audioInBytesReceived: Long = 0L,
    val audioInPacketsReceived: Long = 0L,
    val audioInPacketsLost: Long = 0L,
    val audioInJitterBufferDelaySec: Double = 0.0,
    val audioInJitterBufferEmittedCount: Long = 0L,
    val audioInJitterSec: Double = -1.0
)

data class ResourceSample(
    val elapsedMs: Long,
    val totalPssMb: Double,
    val nativePssMb: Double,
    val dalvikPssMb: Double,
    val otherPssMb: Double,
    val thermalStatus: Int,
    val batteryTempC: Double,
    val batteryPercent: Double,
    val isCharging: Boolean,
    val currentMa: Double,
    val chargeCounterMah: Double
)

fun interface SystemResourceReader {
    fun read(elapsedMs: Long): ResourceSample
}

internal class AndroidSystemResourceReader(context: Context) : SystemResourceReader {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    override fun read(elapsedMs: Long): ResourceSample {
        val memInfo = Debug.MemoryInfo()
        runCatching { Debug.getMemoryInfo(memInfo) }
        val totalPssMb = memInfo.totalPss / 1024.0
        val nativePssMb = memInfo.nativePss / 1024.0
        val dalvikPssMb = memInfo.dalvikPss / 1024.0
        val otherPssMb = memInfo.otherPss / 1024.0

        val thermal = runCatching { powerManager?.currentThermalStatus }
            .getOrNull() ?: PowerManager.THERMAL_STATUS_NONE

        val batteryIntent = runCatching { appContext.registerReceiver(null, batteryFilter) }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100.0 / scale) else Double.NaN
        val plugged = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?: Int.MIN_VALUE
        val tempC = if (rawTemp != Int.MIN_VALUE && rawTemp > -500 && rawTemp < 1500) {
            rawTemp / 10.0
        } else {
            Double.NaN
        }

        val rawCurrent = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull() ?: Int.MIN_VALUE
        val currentMa = if (rawCurrent != Int.MIN_VALUE && rawCurrent != 0) {
            // Standard Android HAL reports microamperes; some OEMs report milliamperes directly.
            val absRaw = abs(rawCurrent)
            if (absRaw >= 10_000) rawCurrent / 1000.0 else rawCurrent.toDouble()
        } else {
            Double.NaN
        }

        val rawChargeUah = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        }.getOrNull() ?: Int.MIN_VALUE
        val chargeMah = if (rawChargeUah > 0 && rawChargeUah != Int.MIN_VALUE) {
            rawChargeUah / 1000.0
        } else {
            Double.NaN
        }

        return ResourceSample(
            elapsedMs = elapsedMs,
            totalPssMb = totalPssMb,
            nativePssMb = nativePssMb,
            dalvikPssMb = dalvikPssMb,
            otherPssMb = otherPssMb,
            thermalStatus = thermal,
            batteryTempC = tempC,
            batteryPercent = batteryPct,
            isCharging = plugged,
            currentMa = currentMa,
            chargeCounterMah = chargeMah
        )
    }
}

/**
 * Phase-1 baseline observability collector (Sender & Viewer, read-only, zero streaming mutation):
 * - Connection waterfall T0 (click/start) -> T1 (MQTT/signaling ready) -> T2 (SDP) ->
 *   T3 (first ICE) -> T4 (ICE CONNECTED) -> T5 (first frame rendered/encoded), in ms.
 * - 1 Hz RTCStats sampling (reuses existing getStats callbacks, active only when FrameLinkLog.enabled).
 * - 2 Hz->0.5 Hz (every 2 s) background resource sampling (PSS memory, thermal, battery drain rate).
 * - Strict IP masking via LogSanitizer before any log output.
 * - Appends a structured Baseline Summary (with P50/P95/Max) into FrameLinkLog on session end.
 */
class BaselineMetricsCollector(
    private val role: BaselineRole,
    private val modeLabel: String,
    targetLabel: String,
    private val resourceReader: SystemResourceReader? = null,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val asyncWorker: Boolean = true
) {
    companion object {
        private const val RESOURCE_SAMPLE_INTERVAL_MS = 2_000L
        private val sessionSeq = AtomicInteger(0)

        fun createForAndroid(
            context: Context,
            role: BaselineRole,
            modeLabel: String,
            targetLabel: String
        ): BaselineMetricsCollector {
            return BaselineMetricsCollector(
                role = role,
                modeLabel = modeLabel,
                targetLabel = targetLabel,
                resourceReader = AndroidSystemResourceReader(context.applicationContext),
                clockMs = { SystemClock.elapsedRealtime() },
                asyncWorker = true
            )
        }

        fun extractRawReport(report: RTCStatsReport): BaselineRtcRawReport {
            val statsMap = report.statsMap

            val selectedPairId = statsMap.values
                .firstOrNull { it.type == "transport" }
                ?.members?.get("selectedCandidatePairId") as? String
            val activePair = selectedPairId?.let { statsMap[it] }
                ?: statsMap.values.firstOrNull {
                    it.type == "candidate-pair" && (
                        it.members["nominated"] == true ||
                            it.members["selected"] == true ||
                            it.members["state"] == "succeeded"
                        )
                }

            val localCand = (activePair?.members?.get("localCandidateId") as? String)?.let { statsMap[it] }
            val remoteCand = (activePair?.members?.get("remoteCandidateId") as? String)?.let { statsMap[it] }
            val localIp = (localCand?.members?.get("address") ?: localCand?.members?.get("ip")) as? String ?: ""
            val remoteIp = (remoteCand?.members?.get("address") ?: remoteCand?.members?.get("ip")) as? String ?: ""
            val localType = localCand?.members?.get("candidateType") as? String ?: ""
            val remoteType = remoteCand?.members?.get("candidateType") as? String ?: ""
            val pairProto = (localCand?.members?.get("protocol") ?: remoteCand?.members?.get("protocol")) as? String ?: ""

            val videoOut = statsMap.values.firstOrNull {
                it.type == "outbound-rtp" && isKind(it.members, "video")
            }
            val videoOutCodecMime = (videoOut?.members?.get("codecId") as? String)
                ?.let { statsMap[it]?.members?.get("mimeType") as? String }.orEmpty()

            val videoIn = statsMap.values.firstOrNull {
                it.type == "inbound-rtp" && isKind(it.members, "video")
            }
            val videoInCodecMime = (videoIn?.members?.get("codecId") as? String)
                ?.let { statsMap[it]?.members?.get("mimeType") as? String }.orEmpty()

            val audioOut = statsMap.values.firstOrNull {
                it.type == "outbound-rtp" && isKind(it.members, "audio")
            }
            val audioRemoteIn = statsMap.values.firstOrNull {
                it.type == "remote-inbound-rtp" && (
                    isKind(it.members, "audio") ||
                        (audioOut != null && it.members["localId"] == audioOut.id)
                    )
            }
            val audioIn = statsMap.values.firstOrNull {
                it.type == "inbound-rtp" && isKind(it.members, "audio")
            }

            // RTT fallback: activePair currentRoundTripTime -> remote-inbound-rtp roundTripTime
            val pairRtt = numberToDouble(activePair?.members?.get("currentRoundTripTime"), -1.0)
            val fallbackRtt = if (pairRtt >= 0.0) {
                pairRtt
            } else {
                val vidRemoteIn = statsMap.values.firstOrNull {
                    it.type == "remote-inbound-rtp" && isKind(it.members, "video")
                }
                numberToDouble(vidRemoteIn?.members?.get("roundTripTime"), -1.0)
            }

            return BaselineRtcRawReport(
                timestampUs = report.timestampUs,
                localCandidateType = localType,
                remoteCandidateType = remoteType,
                pairProtocol = pairProto,
                localCandidateIp = localIp,
                remoteCandidateIp = remoteIp,
                currentRttSec = fallbackRtt,
                availableOutgoingBitrateBps = numberToDouble(activePair?.members?.get("availableOutgoingBitrate"), -1.0),
                hasVideoOutbound = videoOut != null,
                videoOutTimestampUs = videoOut?.timestampUs ?: 0.0,
                videoOutWidth = numberToInt(videoOut?.members?.get("frameWidth"), 0),
                videoOutHeight = numberToInt(videoOut?.members?.get("frameHeight"), 0),
                videoOutFps = numberToDouble(videoOut?.members?.get("framesPerSecond"), -1.0),
                videoOutBytesSent = numberToLong(videoOut?.members?.get("bytesSent"), 0L),
                videoOutCodecMime = videoOutCodecMime,
                videoOutEncoderImpl = videoOut?.members?.get("encoderImplementation") as? String ?: "",
                videoOutFramesEncoded = numberToLong(videoOut?.members?.get("framesEncoded"), 0L),
                videoOutTotalEncodeTimeSec = numberToDouble(videoOut?.members?.get("totalEncodeTime"), 0.0),
                videoOutQualityLimitationReason = videoOut?.members?.get("qualityLimitationReason") as? String ?: "",
                videoOutNackCount = numberToLong(videoOut?.members?.get("nackCount"), 0L),
                videoOutPliCount = numberToLong(videoOut?.members?.get("pliCount"), 0L),
                videoOutRetransmittedPacketsSent = numberToLong(videoOut?.members?.get("retransmittedPacketsSent"), 0L),
                videoOutRetransmittedBytesSent = numberToLong(videoOut?.members?.get("retransmittedBytesSent"), 0L),
                hasVideoInbound = videoIn != null,
                videoInTimestampUs = videoIn?.timestampUs ?: 0.0,
                videoInWidth = numberToInt(videoIn?.members?.get("frameWidth"), 0),
                videoInHeight = numberToInt(videoIn?.members?.get("frameHeight"), 0),
                videoInFps = numberToDouble(videoIn?.members?.get("framesPerSecond"), -1.0),
                videoInBytesReceived = numberToLong(videoIn?.members?.get("bytesReceived"), 0L),
                videoInCodecMime = videoInCodecMime,
                videoInDecoderImpl = videoIn?.members?.get("decoderImplementation") as? String ?: "",
                videoInFramesDecoded = numberToLong(videoIn?.members?.get("framesDecoded"), 0L),
                videoInFramesDropped = numberToLong(videoIn?.members?.get("framesDropped"), 0L),
                videoInTotalDecodeTimeSec = numberToDouble(videoIn?.members?.get("totalDecodeTime"), 0.0),
                videoInJitterBufferDelaySec = numberToDouble(videoIn?.members?.get("jitterBufferDelay"), 0.0),
                videoInJitterBufferEmittedCount = numberToLong(videoIn?.members?.get("jitterBufferEmittedCount"), 0L),
                videoInJitterSec = numberToDouble(videoIn?.members?.get("jitter"), -1.0),
                videoInPacketsReceived = numberToLong(videoIn?.members?.get("packetsReceived"), 0L),
                videoInPacketsLost = numberToLong(videoIn?.members?.get("packetsLost"), 0L),
                videoInFreezeCount = numberToLong(videoIn?.members?.get("freezeCount"), 0L),
                videoInTotalFreezesDurationSec = numberToDouble(videoIn?.members?.get("totalFreezesDuration"), 0.0),
                hasAudioOutbound = audioOut != null,
                audioOutTimestampUs = audioOut?.timestampUs ?: 0.0,
                audioOutBytesSent = numberToLong(audioOut?.members?.get("bytesSent"), 0L),
                hasAudioRemoteInbound = audioRemoteIn != null,
                audioRemotePacketsLost = numberToLong(audioRemoteIn?.members?.get("packetsLost"), 0L),
                audioRemoteFractionLost = numberToDouble(audioRemoteIn?.members?.get("fractionLost"), -1.0),
                audioRemoteJitterSec = numberToDouble(audioRemoteIn?.members?.get("jitter"), -1.0),
                hasAudioInbound = audioIn != null,
                audioInTimestampUs = audioIn?.timestampUs ?: 0.0,
                audioInBytesReceived = numberToLong(audioIn?.members?.get("bytesReceived"), 0L),
                audioInPacketsReceived = numberToLong(audioIn?.members?.get("packetsReceived"), 0L),
                audioInPacketsLost = numberToLong(audioIn?.members?.get("packetsLost"), 0L),
                audioInJitterBufferDelaySec = numberToDouble(audioIn?.members?.get("jitterBufferDelay"), 0.0),
                audioInJitterBufferEmittedCount = numberToLong(audioIn?.members?.get("jitterBufferEmittedCount"), 0L),
                audioInJitterSec = numberToDouble(audioIn?.members?.get("jitter"), -1.0)
            )
        }

        private fun isKind(members: Map<String, Any>, expected: String): Boolean {
            return members["kind"] == expected || members["mediaType"] == expected
        }

        private fun numberToInt(value: Any?, default: Int): Int =
            (value as? Number)?.toInt() ?: default

        private fun numberToLong(value: Any?, default: Long): Long =
            (value as? Number)?.toLong() ?: default

        private fun numberToDouble(value: Any?, default: Double): Double =
            (value as? Number)?.toDouble() ?: default

        internal fun formatCodecShort(mimeType: String): String {
            val lower = mimeType.lowercase(Locale.US)
            return when {
                lower.contains("h265") || lower.contains("hevc") -> "H265"
                lower.contains("h264") || lower.contains("avc") -> "H264"
                lower.contains("av1") -> "AV1"
                lower.contains("vp9") -> "VP9"
                lower.contains("vp8") -> "VP8"
                lower.contains("opus") -> "OPUS"
                else -> "-"
            }
        }

        internal fun classifyIpFamily(localIp: String, remoteIp: String): String {
            val primary = remoteIp.ifBlank { localIp }
            return when {
                primary.contains(':') -> "IPv6"
                primary.contains('.') -> "IPv4"
                else -> "unknown"
            }
        }

        internal fun thermalName(status: Int): String = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNK($status)"
        }
    }

    private val sanitizedTarget: String = LogSanitizer.maskIpsInText(targetLabel.ifBlank { "-" })
    private val stateLock = Any()

    private val worker: ExecutorService? = if (asyncWorker) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "FrameLinkBaseline-${role.label}").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    } else {
        null
    }

    private val resourceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var resourceJob: Job? = null

    private var disposed = false
    private var activeRunId: Int = sessionSeq.incrementAndGet()
    private var runFinalized = false
    private var hasAnyActivity = false

    // --- Waterfall timestamps (monotonic elapsedRealtime ms, -1L = unset) ---
    // On VIEWER: t0Ms is click time; base for T1..T5 is t0Ms.
    // On SENDER: t0Ms is share start time; t1MqttReadyMs is MQTT ready; peerJoinMs is viewer join time
    //            (base for per-viewer T2..T5 so human waiting time does not distort negotiation waterfall).
    private var t0Ms: Long = -1L
    private var t1MqttReadyMs: Long = -1L
    private var peerJoinMs: Long = -1L
    private var sdpOfferMs: Long = -1L
    private var sdpAnswerMs: Long = -1L
    private var t2SdpMs: Long = -1L
    private var firstLocalIceMs: Long = -1L
    private var firstRemoteIceMs: Long = -1L
    private var t3FirstIceMs: Long = -1L
    private var t4IceConnectedMs: Long = -1L
    private var t5FirstFrameMs: Long = -1L
    private var waterfallSummaryEmitted = false

    // --- 1s RTCStats delta state & series ---
    private var prevRtc: BaselineRtcRawReport? = null
    private var rtcSampleCount = 0

    private var lastPairSummary: String = "-"
    private var lastVideoRes: String = "-"
    private var lastVideoCodecImpl: String = "-"

    private val rttMsSeries = ArrayList<Double>()
    private val availOutMbpsSeries = ArrayList<Double>()

    // Video Outbound
    private val vidOutFpsSeries = ArrayList<Double>()
    private val vidOutMbpsSeries = ArrayList<Double>()
    private val vidOutEncodeMsSeries = ArrayList<Double>()
    private val vidOutLimCounts = LinkedHashMap<String, Int>()
    private var vidOutLastNack = 0L
    private var vidOutLastPli = 0L
    private var vidOutLastRtxPkts = 0L
    private var vidOutLastRtxBytes = 0L

    // Video Inbound
    private val vidInFpsSeries = ArrayList<Double>()
    private val vidInMbpsSeries = ArrayList<Double>()
    private val vidInDecodeMsSeries = ArrayList<Double>()
    private val vidInJbMsSeries = ArrayList<Double>()
    private val vidInJitterMsSeries = ArrayList<Double>()
    private val vidInLossPctSeries = ArrayList<Double>()
    private var vidInLastLost = 0L
    private var vidInLastDropped = 0L
    private var vidInLastFreezeCount = 0L
    private var vidInLastFreezeDurSec = 0.0

    // Audio
    private val audBitrateKbpsSeries = ArrayList<Double>()
    private val audLossPctSeries = ArrayList<Double>()
    private val audJbMsSeries = ArrayList<Double>()
    private val audJitterMsSeries = ArrayList<Double>()
    private var audLastLost = 0L

    // --- 2s Resource sampling state & series ---
    private var resSampleCount = 0
    private var firstRes: ResourceSample? = null
    private var lastRes: ResourceSample? = null
    private val pssMbSeries = ArrayList<Double>()
    private val batTempSeries = ArrayList<Double>()
    private val currMaSeries = ArrayList<Double>()
    private val thermalCounts = LinkedHashMap<Int, Int>()
    private var thermalPeak = PowerManager.THERMAL_STATUS_NONE

    private fun runSerialized(block: () -> Unit) {
        val exec = worker
        if (exec != null) {
            if (!exec.isShutdown) {
                runCatching { exec.execute { runCatching(block) } }
            }
        } else {
            runCatching(block)
        }
    }

    private fun runHeader(): String = "[${role.label}][#$activeRunId]"

    private fun negotiationBaseMs(): Long {
        return if (role == BaselineRole.SENDER && peerJoinMs >= 0L) peerJoinMs else t0Ms
    }

    fun startResourceSampling() {
        val reader = resourceReader ?: return
        synchronized(stateLock) {
            if (disposed || resourceJob?.isActive == true) return
            resourceJob = resourceScope.launch {
                // Immediate initial sample when logging is ON, then strictly every 2 seconds
                var firstTick = true
                while (isActive && !disposed) {
                    if (!firstTick) {
                        delay(RESOURCE_SAMPLE_INTERVAL_MS)
                    }
                    firstTick = false
                    if (!FrameLinkLog.enabled) continue
                    val now = clockMs()
                    val sample = runCatching { reader.read(now) }.getOrNull() ?: continue
                    runSerialized { recordResourceSampleLocked(sample) }
                }
            }
        }
    }

    fun stopResourceSampling() {
        synchronized(stateLock) {
            resourceJob?.cancel()
            resourceJob = null
        }
    }

    fun markT0Start(customElapsedMs: Long? = null) {
        val ts = customElapsedMs ?: clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (t0Ms >= 0L) return@synchronized
                t0Ms = ts
                hasAnyActivity = true
                if (!FrameLinkLog.enabled) return@synchronized
                val label = if (role == BaselineRole.SENDER) "share_start" else "click"
                FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                    "[WF]${runHeader()} T0=$label mode=$modeLabel target=$sanitizedTarget"
                }
            }
        }
    }

    fun markMqttReady() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (t1MqttReadyMs >= 0L) return@synchronized
                if (t0Ms < 0L) t0Ms = ts
                t1MqttReadyMs = ts
                hasAnyActivity = true
                if (!FrameLinkLog.enabled) return@synchronized
                val dt = (ts - t0Ms).coerceAtLeast(0L)
                FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                    "[WF]${runHeader()} T1=mqtt_ready +${dt}ms (T0->T1=${dt}ms)"
                }
            }
        }
    }

    /**
     * Sender-side: starts a fresh per-viewer measurement run whenever a viewer joins
     * while keeping the shared T0->T1 MQTT bootstrap duration for the summary.
     */
    fun beginSenderPeerRun(reasonForPrevious: String = "viewer_rejoined") {
        if (role != BaselineRole.SENDER) return
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (peerJoinMs >= 0L && !runFinalized && (rtcSampleCount > 0 || t2SdpMs >= 0L)) {
                    emitSummaryLocked(reasonForPrevious, ts)
                }
                resetPeerMetricsForNextSenderRunLocked(ts)
                if (!FrameLinkLog.enabled) return@synchronized
                val waitPart = if (t1MqttReadyMs >= 0L) {
                    " waitViewer=${(ts - t1MqttReadyMs).coerceAtLeast(0L)}ms"
                } else {
                    ""
                }
                FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                    "[WF]${runHeader()} T_join=viewer_joined$waitPart"
                }
            }
        }
    }

    fun markSdpOfferEvent() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (sdpOfferMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                sdpOfferMs = ts
                hasAnyActivity = true
                val base = negotiationBaseMs()
                val rel = (ts - base).coerceAtLeast(0L)
                if (FrameLinkLog.enabled) {
                    val event = if (role == BaselineRole.SENDER) "sdp_offer_tx" else "sdp_offer_rx"
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} T2_part=$event +${rel}ms"
                    }
                }
            }
        }
    }

    fun markSdpAnswerEvent() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (sdpAnswerMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                sdpAnswerMs = ts
                if (t2SdpMs < 0L) t2SdpMs = ts
                hasAnyActivity = true
                val base = negotiationBaseMs()
                val rel = (ts - base).coerceAtLeast(0L)
                if (FrameLinkLog.enabled) {
                    val event = if (role == BaselineRole.SENDER) "sdp_answer_rx" else "sdp_answer_tx"
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} T2=$event +${rel}ms"
                    }
                }
            }
        }
    }

    fun markFirstLocalIce() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (firstLocalIceMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                firstLocalIceMs = ts
                val isFirstOverall = t3FirstIceMs < 0L
                if (isFirstOverall) t3FirstIceMs = ts
                hasAnyActivity = true
                if (FrameLinkLog.enabled) {
                    val rel = (ts - negotiationBaseMs()).coerceAtLeast(0L)
                    val tag = if (isFirstOverall) "T3=first_ice(local)" else "T3_part=local_ice"
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} $tag +${rel}ms"
                    }
                }
            }
        }
    }

    fun markFirstRemoteIce() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (firstRemoteIceMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                firstRemoteIceMs = ts
                val isFirstOverall = t3FirstIceMs < 0L
                if (isFirstOverall) t3FirstIceMs = ts
                hasAnyActivity = true
                if (FrameLinkLog.enabled) {
                    val rel = (ts - negotiationBaseMs()).coerceAtLeast(0L)
                    val tag = if (isFirstOverall) "T3=first_ice(remote)" else "T3_part=remote_ice"
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} $tag +${rel}ms"
                    }
                }
            }
        }
    }

    fun markIceConnected() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (t4IceConnectedMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                t4IceConnectedMs = ts
                hasAnyActivity = true
                if (FrameLinkLog.enabled) {
                    val rel = (ts - negotiationBaseMs()).coerceAtLeast(0L)
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} T4=ice_connected +${rel}ms"
                    }
                }
            }
        }
    }

    fun markFirstFrameRendered() {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (t5FirstFrameMs >= 0L) return@synchronized
                ensureBaseStartedLocked(ts)
                t5FirstFrameMs = ts
                hasAnyActivity = true
                if (FrameLinkLog.enabled) {
                    val rel = (ts - negotiationBaseMs()).coerceAtLeast(0L)
                    val label = if (role == BaselineRole.SENDER) "first_frame_encoded" else "first_frame_rendered"
                    FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                        "[WF]${runHeader()} T5=$label +${rel}ms"
                    }
                    emitWaterfallSummaryIfReadyLocked()
                }
            }
        }
    }

    /**
     * Ingests a 1 Hz WebRTC RTCStatsReport (called on WebRTC callback thread).
     * Short-circuits immediately when FrameLinkLog.enabled is false.
     */
    fun onRtcStatsReport(report: RTCStatsReport) {
        if (!FrameLinkLog.enabled) return
        val raw = runCatching { extractRawReport(report) }.getOrNull() ?: return
        onRawRtcStats(raw)
    }

    internal fun onRawRtcStats(raw: BaselineRtcRawReport) {
        if (!FrameLinkLog.enabled) return
        val now = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (runFinalized) return@synchronized
                processRtcStatsLocked(raw, now)
            }
        }
    }

    internal fun onResourceSample(sample: ResourceSample) {
        if (!FrameLinkLog.enabled) return
        runSerialized {
            recordResourceSampleLocked(sample)
        }
    }

    /**
     * Finalizes the current measurement session and appends Baseline Summary to FrameLinkLog.
     * Safe to call multiple times (idempotent per run).
     */
    fun finishSession(reason: String) {
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (runFinalized) return@synchronized
                if (!hasAnyActivity && rtcSampleCount == 0 && resSampleCount == 0) {
                    runFinalized = true
                    return@synchronized
                }
                emitSummaryLocked(reason, ts)
                runFinalized = true
            }
        }
    }

    /**
     * Sender-side helper when a viewer disconnects while the sharing service stays alive:
     * emits Baseline Summary for that viewer's run, ready for the next viewer to join.
     */
    fun finishSenderPeerRun(reason: String) {
        if (role != BaselineRole.SENDER) {
            finishSession(reason)
            return
        }
        val ts = clockMs()
        runSerialized {
            synchronized(stateLock) {
                if (runFinalized) return@synchronized
                if (peerJoinMs >= 0L && (rtcSampleCount > 0 || t2SdpMs >= 0L || t4IceConnectedMs >= 0L)) {
                    emitSummaryLocked(reason, ts)
                    runFinalized = true
                }
            }
        }
    }

    fun dispose(reason: String = "disposed") {
        stopResourceSampling()
        finishSession(reason)
        synchronized(stateLock) {
            disposed = true
        }
        resourceScope.cancel()
        worker?.shutdown()
    }

    internal fun awaitWorkerIdleForTest(timeoutMs: Long = 2_000L) {
        val exec = worker ?: return
        if (exec.isShutdown) {
            runCatching { exec.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS) }
            return
        }
        val future = runCatching { exec.submit {} }.getOrNull()
        runCatching { future?.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private fun ensureBaseStartedLocked(nowMs: Long) {
        if (t0Ms < 0L) t0Ms = nowMs
        if (role == BaselineRole.SENDER && peerJoinMs < 0L) {
            peerJoinMs = nowMs
        }
    }

    private fun resetPeerMetricsForNextSenderRunLocked(joinTs: Long) {
        if (peerJoinMs >= 0L) {
            activeRunId = sessionSeq.incrementAndGet()
        }
        runFinalized = false
        hasAnyActivity = true
        peerJoinMs = joinTs
        sdpOfferMs = -1L
        sdpAnswerMs = -1L
        t2SdpMs = -1L
        firstLocalIceMs = -1L
        firstRemoteIceMs = -1L
        t3FirstIceMs = -1L
        t4IceConnectedMs = -1L
        t5FirstFrameMs = -1L
        waterfallSummaryEmitted = false

        prevRtc = null
        rtcSampleCount = 0
        lastPairSummary = "-"
        lastVideoRes = "-"
        lastVideoCodecImpl = "-"
        rttMsSeries.clear()
        availOutMbpsSeries.clear()
        vidOutFpsSeries.clear()
        vidOutMbpsSeries.clear()
        vidOutEncodeMsSeries.clear()
        vidOutLimCounts.clear()
        vidOutLastNack = 0L
        vidOutLastPli = 0L
        vidOutLastRtxPkts = 0L
        vidOutLastRtxBytes = 0L
        vidInFpsSeries.clear()
        vidInMbpsSeries.clear()
        vidInDecodeMsSeries.clear()
        vidInJbMsSeries.clear()
        vidInJitterMsSeries.clear()
        vidInLossPctSeries.clear()
        vidInLastLost = 0L
        vidInLastDropped = 0L
        vidInLastFreezeCount = 0L
        vidInLastFreezeDurSec = 0.0
        audBitrateKbpsSeries.clear()
        audLossPctSeries.clear()
        audJbMsSeries.clear()
        audJitterMsSeries.clear()
        audLastLost = 0L

        // Reset per-run resource window so each peer session reports clean resource deltas
        resSampleCount = 0
        firstRes = null
        lastRes = null
        pssMbSeries.clear()
        batTempSeries.clear()
        currMaSeries.clear()
        thermalCounts.clear()
        thermalPeak = PowerManager.THERMAL_STATUS_NONE
    }

    private fun processRtcStatsLocked(curr: BaselineRtcRawReport, nowMs: Long) {
        val hasPair = curr.localCandidateType.isNotBlank() || curr.remoteCandidateType.isNotBlank()
        if (!hasPair && !curr.hasVideoOutbound && !curr.hasVideoInbound &&
            !curr.hasAudioOutbound && !curr.hasAudioInbound
        ) {
            return
        }

        val prev = prevRtc
        prevRtc = curr
        rtcSampleCount++
        hasAnyActivity = true

        // Sender T5 fallback: mark first encoded frame from 1Hz outbound-rtp when framesEncoded > 0
        if (role == BaselineRole.SENDER &&
            t5FirstFrameMs < 0L &&
            curr.hasVideoOutbound &&
            curr.videoOutFramesEncoded > 0L
        ) {
            t5FirstFrameMs = nowMs
            val rel = (nowMs - negotiationBaseMs()).coerceAtLeast(0L)
            FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) {
                "[WF]${runHeader()} T5=first_frame_encoded(1Hz) +${rel}ms"
            }
            emitWaterfallSummaryIfReadyLocked()
        }

        // 1. Candidate-pair (IP masked)
        val pairTypes = if (curr.localCandidateType.isNotBlank() || curr.remoteCandidateType.isNotBlank()) {
            "${curr.localCandidateType.ifBlank { "?" }}->${curr.remoteCandidateType.ifBlank { "?" }}"
        } else {
            "none"
        }
        val ipFamily = classifyIpFamily(curr.localCandidateIp, curr.remoteCandidateIp)
        val proto = curr.pairProtocol.lowercase(Locale.US).ifBlank { "-" }
        val maskedLocal = LogSanitizer.maskIp(curr.localCandidateIp).ifBlank { "-" }
        val maskedRemote = LogSanitizer.maskIp(curr.remoteCandidateIp).ifBlank { "-" }
        val pairSummary = "$pairTypes/$ipFamily/$proto($maskedLocal->$maskedRemote)"
        if (pairTypes != "none") {
            lastPairSummary = pairSummary
        }

        val rttMs = if (curr.currentRttSec >= 0.0) curr.currentRttSec * 1000.0 else Double.NaN
        if (rttMs.isFinite()) rttMsSeries.add(rttMs)

        val availOutMbps = if (curr.availableOutgoingBitrateBps >= 0.0) {
            curr.availableOutgoingBitrateBps / 1_000_000.0
        } else {
            Double.NaN
        }
        if (availOutMbps.isFinite()) availOutMbpsSeries.add(availOutMbps)

        val sb = StringBuilder(256)
        sb.append("[RTC]").append(runHeader())
            .append(" pair=").append(pairSummary)
            .append(" rtt=").append(fmtOpt(rttMs, 1, "ms"))
            .append(" availOut=").append(fmtOpt(availOutMbps, 2, "Mbps"))

        // 2. Video Outbound (Sender)
        if (curr.hasVideoOutbound) {
            var mbps = Double.NaN
            var fps = if (curr.videoOutFps >= 0.0) curr.videoOutFps else Double.NaN
            var encodeMs = Double.NaN
            var dNack = 0L
            var dPli = 0L
            var dRtxPkts = 0L
            var dRtxBytes = 0L

            if (prev != null && prev.hasVideoOutbound && curr.videoOutTimestampUs > prev.videoOutTimestampUs) {
                val dtSec = (curr.videoOutTimestampUs - prev.videoOutTimestampUs) / 1_000_000.0
                if (dtSec > 0.05) {
                    val dBytes = (curr.videoOutBytesSent - prev.videoOutBytesSent).coerceAtLeast(0L)
                    mbps = (dBytes * 8.0) / (dtSec * 1_000_000.0)
                    val dFrames = (curr.videoOutFramesEncoded - prev.videoOutFramesEncoded).coerceAtLeast(0L)
                    if (!fps.isFinite() && dFrames > 0L) {
                        fps = dFrames / dtSec
                    }
                    if (dFrames > 0L) {
                        val dEnc = (curr.videoOutTotalEncodeTimeSec - prev.videoOutTotalEncodeTimeSec).coerceAtLeast(0.0)
                        encodeMs = (dEnc / dFrames) * 1000.0
                    }
                    dNack = (curr.videoOutNackCount - prev.videoOutNackCount).coerceAtLeast(0L)
                    dPli = (curr.videoOutPliCount - prev.videoOutPliCount).coerceAtLeast(0L)
                    dRtxPkts = (curr.videoOutRetransmittedPacketsSent - prev.videoOutRetransmittedPacketsSent).coerceAtLeast(0L)
                    dRtxBytes = (curr.videoOutRetransmittedBytesSent - prev.videoOutRetransmittedBytesSent).coerceAtLeast(0L)
                }
            }

            if (curr.videoOutWidth > 0 && curr.videoOutHeight > 0) {
                lastVideoRes = "${curr.videoOutWidth}x${curr.videoOutHeight}"
            }
            val codecShort = formatCodecShort(curr.videoOutCodecMime)
            val implShort = curr.videoOutEncoderImpl.ifBlank { "-" }
            lastVideoCodecImpl = "$codecShort/$implShort"

            val lim = curr.videoOutQualityLimitationReason.ifBlank { "none" }
            val hasMediaOut = curr.videoOutFramesEncoded > 0L || curr.videoOutBytesSent > 0L
            if (hasMediaOut) {
                vidOutLimCounts[lim] = (vidOutLimCounts[lim] ?: 0) + 1
            }
            vidOutLastNack = curr.videoOutNackCount
            vidOutLastPli = curr.videoOutPliCount
            vidOutLastRtxPkts = curr.videoOutRetransmittedPacketsSent
            vidOutLastRtxBytes = curr.videoOutRetransmittedBytesSent

            if (hasMediaOut) {
                if (fps.isFinite()) vidOutFpsSeries.add(fps)
                if (mbps.isFinite()) vidOutMbpsSeries.add(mbps)
                if (encodeMs.isFinite()) vidOutEncodeMsSeries.add(encodeMs)
            }

            sb.append(" | vidOut=").append(curr.videoOutWidth).append('x').append(curr.videoOutHeight)
                .append('@').append(fmtOpt(fps, 1, "fps"))
                .append(' ').append(fmtOpt(mbps, 2, "Mbps"))
                .append(" enc=").append(lastVideoCodecImpl)
                .append(" encMs=").append(fmtOpt(encodeMs, 1, ""))
                .append(" lim=").append(lim)
                .append(" nack=").append(curr.videoOutNackCount).append("(+").append(dNack).append(')')
                .append(" pli=").append(curr.videoOutPliCount).append("(+").append(dPli).append(')')
                .append(" rtxPkts=").append(curr.videoOutRetransmittedPacketsSent).append("(+").append(dRtxPkts).append(')')
                .append(" rtxB=").append(curr.videoOutRetransmittedBytesSent).append("(+").append(dRtxBytes).append(')')
        }

        // 3. Video Inbound (Viewer)
        if (curr.hasVideoInbound) {
            var mbps = Double.NaN
            var fps = if (curr.videoInFps >= 0.0) curr.videoInFps else Double.NaN
            var decodeMs = Double.NaN
            var jbMs = Double.NaN
            var lossPct = Double.NaN
            var dDropped = 0L
            var dFreeze = 0L
            val jitterMs = if (curr.videoInJitterSec >= 0.0) curr.videoInJitterSec * 1000.0 else Double.NaN

            if (prev != null && prev.hasVideoInbound && curr.videoInTimestampUs > prev.videoInTimestampUs) {
                val dtSec = (curr.videoInTimestampUs - prev.videoInTimestampUs) / 1_000_000.0
                if (dtSec > 0.05) {
                    val dBytes = (curr.videoInBytesReceived - prev.videoInBytesReceived).coerceAtLeast(0L)
                    mbps = (dBytes * 8.0) / (dtSec * 1_000_000.0)

                    val dFrames = (curr.videoInFramesDecoded - prev.videoInFramesDecoded).coerceAtLeast(0L)
                    if (!fps.isFinite() && dFrames > 0L) {
                        fps = dFrames / dtSec
                    }
                    if (dFrames > 0L) {
                        val dDec = (curr.videoInTotalDecodeTimeSec - prev.videoInTotalDecodeTimeSec).coerceAtLeast(0.0)
                        decodeMs = (dDec / dFrames) * 1000.0
                    }

                    val dEmitted = (curr.videoInJitterBufferEmittedCount - prev.videoInJitterBufferEmittedCount).coerceAtLeast(0L)
                    if (dEmitted > 0L) {
                        val dJb = (curr.videoInJitterBufferDelaySec - prev.videoInJitterBufferDelaySec).coerceAtLeast(0.0)
                        jbMs = (dJb / dEmitted) * 1000.0
                    }

                    val dRecv = (curr.videoInPacketsReceived - prev.videoInPacketsReceived).coerceAtLeast(0L)
                    val dLost = (curr.videoInPacketsLost - prev.videoInPacketsLost).coerceAtLeast(0L)
                    val totalPkts = dRecv + dLost
                    if (totalPkts > 0L) {
                        lossPct = (dLost.toDouble() / totalPkts.toDouble()) * 100.0
                    }

                    dDropped = (curr.videoInFramesDropped - prev.videoInFramesDropped).coerceAtLeast(0L)
                    dFreeze = (curr.videoInFreezeCount - prev.videoInFreezeCount).coerceAtLeast(0L)
                }
            }

            if (curr.videoInWidth > 0 && curr.videoInHeight > 0) {
                lastVideoRes = "${curr.videoInWidth}x${curr.videoInHeight}"
            }
            val codecShort = formatCodecShort(curr.videoInCodecMime)
            val implShort = curr.videoInDecoderImpl.ifBlank { "-" }
            lastVideoCodecImpl = "$codecShort/$implShort"

            vidInLastLost = curr.videoInPacketsLost
            vidInLastDropped = curr.videoInFramesDropped
            vidInLastFreezeCount = curr.videoInFreezeCount
            vidInLastFreezeDurSec = curr.videoInTotalFreezesDurationSec

            val hasMediaIn = curr.videoInFramesDecoded > 0L || curr.videoInBytesReceived > 0L
            if (hasMediaIn) {
                if (fps.isFinite()) vidInFpsSeries.add(fps)
                if (mbps.isFinite()) vidInMbpsSeries.add(mbps)
                if (decodeMs.isFinite()) vidInDecodeMsSeries.add(decodeMs)
                if (jbMs.isFinite()) vidInJbMsSeries.add(jbMs)
                if (jitterMs.isFinite()) vidInJitterMsSeries.add(jitterMs)
                if (lossPct.isFinite()) vidInLossPctSeries.add(lossPct)
            }

            val freezeMsTotal = (curr.videoInTotalFreezesDurationSec * 1000.0).toLong()
            sb.append(" | vidIn=").append(curr.videoInWidth).append('x').append(curr.videoInHeight)
                .append('@').append(fmtOpt(fps, 1, "fps"))
                .append(' ').append(fmtOpt(mbps, 2, "Mbps"))
                .append(" dec=").append(lastVideoCodecImpl)
                .append(" decMs=").append(fmtOpt(decodeMs, 1, ""))
                .append(" drop=").append(curr.videoInFramesDropped).append("(+").append(dDropped).append(')')
                .append(" jb=").append(fmtOpt(jbMs, 1, "ms"))
                .append(" jit=").append(fmtOpt(jitterMs, 1, "ms"))
                .append(" loss=").append(fmtOpt(lossPct, 2, "%")).append('(').append(curr.videoInPacketsLost).append(')')
                .append(" frz=").append(curr.videoInFreezeCount).append("(+").append(dFreeze).append(")/")
                .append(freezeMsTotal).append("ms")
        }

        // 4. Audio (Outbound on Sender, Inbound on Viewer)
        if (curr.hasAudioOutbound) {
            var audKbps = Double.NaN
            if (prev != null && prev.hasAudioOutbound && curr.audioOutTimestampUs > prev.audioOutTimestampUs) {
                val dtSec = (curr.audioOutTimestampUs - prev.audioOutTimestampUs) / 1_000_000.0
                if (dtSec > 0.05) {
                    val dBytes = (curr.audioOutBytesSent - prev.audioOutBytesSent).coerceAtLeast(0L)
                    audKbps = (dBytes * 8.0) / (dtSec * 1000.0)
                }
            }
            val remoteLossPct = if (curr.hasAudioRemoteInbound && curr.audioRemoteFractionLost >= 0.0) {
                curr.audioRemoteFractionLost * 100.0
            } else {
                Double.NaN
            }
            val remoteJitMs = if (curr.hasAudioRemoteInbound && curr.audioRemoteJitterSec >= 0.0) {
                curr.audioRemoteJitterSec * 1000.0
            } else {
                Double.NaN
            }
            if (curr.hasAudioRemoteInbound) {
                audLastLost = curr.audioRemotePacketsLost
            }
            if (curr.audioOutBytesSent > 0L) {
                if (audKbps.isFinite()) audBitrateKbpsSeries.add(audKbps)
                if (remoteLossPct.isFinite()) audLossPctSeries.add(remoteLossPct)
                if (remoteJitMs.isFinite()) audJitterMsSeries.add(remoteJitMs)
            }

            sb.append(" | audOut=").append(fmtOpt(audKbps, 1, "kbps"))
                .append(" rLoss=").append(fmtOpt(remoteLossPct, 2, "%"))
                .append('(').append(if (curr.hasAudioRemoteInbound) curr.audioRemotePacketsLost.toString() else "-").append(')')
                .append(" rJit=").append(fmtOpt(remoteJitMs, 1, "ms"))
        } else if (curr.hasAudioInbound) {
            var audKbps = Double.NaN
            var audLossPct = Double.NaN
            var audJbMs = Double.NaN
            val audJitMs = if (curr.audioInJitterSec >= 0.0) curr.audioInJitterSec * 1000.0 else Double.NaN

            if (prev != null && prev.hasAudioInbound && curr.audioInTimestampUs > prev.audioInTimestampUs) {
                val dtSec = (curr.audioInTimestampUs - prev.audioInTimestampUs) / 1_000_000.0
                if (dtSec > 0.05) {
                    val dBytes = (curr.audioInBytesReceived - prev.audioInBytesReceived).coerceAtLeast(0L)
                    audKbps = (dBytes * 8.0) / (dtSec * 1000.0)

                    val dRecv = (curr.audioInPacketsReceived - prev.audioInPacketsReceived).coerceAtLeast(0L)
                    val dLost = (curr.audioInPacketsLost - prev.audioInPacketsLost).coerceAtLeast(0L)
                    val total = dRecv + dLost
                    if (total > 0L) {
                        audLossPct = (dLost.toDouble() / total.toDouble()) * 100.0
                    }

                    val dEmitted = (curr.audioInJitterBufferEmittedCount - prev.audioInJitterBufferEmittedCount).coerceAtLeast(0L)
                    if (dEmitted > 0L) {
                        val dJb = (curr.audioInJitterBufferDelaySec - prev.audioInJitterBufferDelaySec).coerceAtLeast(0.0)
                        audJbMs = (dJb / dEmitted) * 1000.0
                    }
                }
            }
            audLastLost = curr.audioInPacketsLost
            if (curr.audioInBytesReceived > 0L) {
                if (audKbps.isFinite()) audBitrateKbpsSeries.add(audKbps)
                if (audLossPct.isFinite()) audLossPctSeries.add(audLossPct)
                if (audJbMs.isFinite()) audJbMsSeries.add(audJbMs)
                if (audJitMs.isFinite()) audJitterMsSeries.add(audJitMs)
            }

            sb.append(" | audIn=").append(fmtOpt(audKbps, 1, "kbps"))
                .append(" loss=").append(fmtOpt(audLossPct, 2, "%")).append('(').append(curr.audioInPacketsLost).append(')')
                .append(" jb=").append(fmtOpt(audJbMs, 1, "ms"))
                .append(" jit=").append(fmtOpt(audJitMs, 1, "ms"))
        }

        val line = sb.toString()
        FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) { line }
    }

    private fun recordResourceSampleLocked(sample: ResourceSample) {
        synchronized(stateLock) {
            if (runFinalized) return
            resSampleCount++
            hasAnyActivity = true
            if (firstRes == null) firstRes = sample
            lastRes = sample

            if (sample.totalPssMb.isFinite()) pssMbSeries.add(sample.totalPssMb)
            if (sample.batteryTempC.isFinite()) batTempSeries.add(sample.batteryTempC)
            if (sample.currentMa.isFinite()) currMaSeries.add(abs(sample.currentMa))
            thermalCounts[sample.thermalStatus] = (thermalCounts[sample.thermalStatus] ?: 0) + 1
            if (sample.thermalStatus > thermalPeak) {
                thermalPeak = sample.thermalStatus
            }

            if (!FrameLinkLog.enabled) return
            val drainStr = formatBatteryDrainRate(firstRes, sample)
            val line = buildString(180) {
                append("[RES]").append(runHeader())
                append(" pss=").append(String.format(Locale.US, "%.1fMB", sample.totalPssMb))
                append("(nat=").append(String.format(Locale.US, "%.1f", sample.nativePssMb))
                append("/jv=").append(String.format(Locale.US, "%.1f", sample.dalvikPssMb))
                append("/oth=").append(String.format(Locale.US, "%.1f", sample.otherPssMb)).append(')')
                append(" thermal=").append(thermalName(sample.thermalStatus)).append('(').append(sample.thermalStatus).append(')')
                append(" batTemp=").append(fmtOpt(sample.batteryTempC, 1, "C"))
                append(" bat=").append(fmtOpt(sample.batteryPercent, 0, "%"))
                append("(chg=").append(if (sample.isCharging) 1 else 0).append(')')
                append(" curr=").append(fmtOpt(sample.currentMa, 0, "mA"))
                append(" chgCnt=").append(fmtOpt(sample.chargeCounterMah, 0, "mAh"))
                append(" drain=").append(drainStr)
            }
            FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) { line }
        }
    }

    private fun emitWaterfallSummaryIfReadyLocked() {
        if (waterfallSummaryEmitted || !FrameLinkLog.enabled) return
        waterfallSummaryEmitted = true
        val wf = formatWaterfallSummaryLocked()
        FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) { "[WF_SUMMARY]${runHeader()} $wf" }
    }

    private fun formatWaterfallSummaryLocked(): String {
        val base = negotiationBaseMs()
        fun rel(ts: Long): String = if (ts >= 0L && base >= 0L) "${(ts - base).coerceAtLeast(0L)}ms" else "-"
        fun diff(a: Long, b: Long): String = if (a >= 0L && b >= 0L) "${b - a}ms" else "-"

        val effectiveT2 = if (t2SdpMs >= 0L) t2SdpMs else sdpOfferMs

        return if (role == BaselineRole.VIEWER) {
            val sdpDetail = "offerRx=${rel(sdpOfferMs)}/answerTx=${rel(sdpAnswerMs)}"
            val iceDetail = "L=${rel(firstLocalIceMs)}/R=${rel(firstRemoteIceMs)}"
            "T0=0ms -> T1(mqtt)=${rel(t1MqttReadyMs)} -> T2(sdp)=${rel(effectiveT2)}($sdpDetail) " +
                "-> T3(ice)=${rel(t3FirstIceMs)}($iceDetail) -> T4(conn)=${rel(t4IceConnectedMs)} " +
                "-> T5(frame)=${rel(t5FirstFrameMs)} | steps: " +
                "T0-T1=${diff(t0Ms, t1MqttReadyMs)} T1-T2=${diff(t1MqttReadyMs, effectiveT2)} " +
                "T2-T3=${diff(effectiveT2, t3FirstIceMs)} T3-T4=${diff(t3FirstIceMs, t4IceConnectedMs)} " +
                "T4-T5=${diff(t4IceConnectedMs, t5FirstFrameMs)} total(T0-T5)=${diff(t0Ms, t5FirstFrameMs)}"
        } else {
            val mqttSetup = diff(t0Ms, t1MqttReadyMs)
            val waitViewer = diff(t1MqttReadyMs, peerJoinMs)
            val sdpDetail = "offerTx=${rel(sdpOfferMs)}/answerRx=${rel(sdpAnswerMs)}"
            val iceDetail = "L=${rel(firstLocalIceMs)}/R=${rel(firstRemoteIceMs)}"
            "T0(start)->T1(mqtt)=$mqttSetup waitViewer=$waitViewer | peer(T_join=0ms): " +
                "T2(sdp)=${rel(effectiveT2)}($sdpDetail) T3(ice)=${rel(t3FirstIceMs)}($iceDetail) " +
                "T4(conn)=${rel(t4IceConnectedMs)} T5(frame)=${rel(t5FirstFrameMs)} | steps: " +
                "join->offer=${diff(base, sdpOfferMs)} join->sdp=${diff(base, effectiveT2)} " +
                "join->ice=${diff(base, t3FirstIceMs)} join->conn=${diff(base, t4IceConnectedMs)} " +
                "conn->frame=${diff(t4IceConnectedMs, t5FirstFrameMs)} peerTotal=${diff(base, t5FirstFrameMs)}"
        }
    }

    private fun emitSummaryLocked(reason: String, endMs: Long) {
        if (!FrameLinkLog.enabled) return
        val summary = buildSummaryTextLocked(reason, endMs)
        FrameLinkLog.i(FrameLinkLog.TAG_BASELINE) { summary }
    }

    internal fun buildSummaryTextForTest(reason: String = "test_end", endMs: Long = clockMs()): String {
        synchronized(stateLock) {
            return buildSummaryTextLocked(reason, endMs)
        }
    }

    private fun buildSummaryTextLocked(reason: String, endMs: Long): String {
        val base = negotiationBaseMs().takeIf { it >= 0L } ?: t0Ms.takeIf { it >= 0L } ?: endMs
        val durationSec = ((endMs - base).coerceAtLeast(0L)) / 1000.0
        val safeReason = LogSanitizer.maskIpsInText(reason)

        fun fmtPct(series: List<Double>, decimals: Int = 1): String =
            PercentileStats.compute(series)?.format(decimals) ?: "-"

        val sb = StringBuilder(768)
        sb.appendLine("========== BASELINE SUMMARY ${runHeader()} ==========")
        sb.appendLine(
            String.format(
                Locale.US,
                "session: mode=%s target=%s reason=%s duration=%.1fs samples(rtc=%d, res=%d)",
                modeLabel,
                sanitizedTarget,
                safeReason,
                durationSec,
                rtcSampleCount,
                resSampleCount
            )
        )
        sb.appendLine("waterfall: ${formatWaterfallSummaryLocked()}")
        sb.appendLine(
            "path: last=$lastPairSummary rttMs(P50/P95/Max)=${fmtPct(rttMsSeries, 1)} " +
                "availOutMbps(P50/P95/Max)=${fmtPct(availOutMbpsSeries, 2)}"
        )

        if (role == BaselineRole.SENDER || vidOutMbpsSeries.isNotEmpty() || vidOutFpsSeries.isNotEmpty()) {
            val limStr = if (vidOutLimCounts.isEmpty()) {
                "-"
            } else {
                vidOutLimCounts.entries.joinToString(",", prefix = "{", postfix = "}") { "${it.key}:${it.value}" }
            }
            sb.appendLine(
                "videoOut: res=$lastVideoRes enc=$lastVideoCodecImpl " +
                    "fps(P50/P95/Max)=${fmtPct(vidOutFpsSeries, 1)} " +
                    "bitrateMbps(P50/P95/Max)=${fmtPct(vidOutMbpsSeries, 2)} " +
                    "encodeMs(P50/P95/Max)=${fmtPct(vidOutEncodeMsSeries, 1)} | " +
                    "lim=$limStr | totals: nack=$vidOutLastNack pli=$vidOutLastPli " +
                    "rtxPkts=$vidOutLastRtxPkts rtxBytes=$vidOutLastRtxBytes"
            )
        }

        if (role == BaselineRole.VIEWER || vidInMbpsSeries.isNotEmpty() || vidInFpsSeries.isNotEmpty()) {
            val freezeMsTotal = (vidInLastFreezeDurSec * 1000.0).toLong()
            sb.appendLine(
                "videoIn: res=$lastVideoRes dec=$lastVideoCodecImpl " +
                    "fps(P50/P95/Max)=${fmtPct(vidInFpsSeries, 1)} " +
                    "bitrateMbps(P50/P95/Max)=${fmtPct(vidInMbpsSeries, 2)} " +
                    "decodeMs(P50/P95/Max)=${fmtPct(vidInDecodeMsSeries, 1)} " +
                    "jbMs(P50/P95/Max)=${fmtPct(vidInJbMsSeries, 1)} " +
                    "jitterMs(P50/P95/Max)=${fmtPct(vidInJitterMsSeries, 1)} " +
                    "lossPct(P50/P95/Max)=${fmtPct(vidInLossPctSeries, 2)} | " +
                    "totals: lost=$vidInLastLost dropped=$vidInLastDropped freeze=$vidInLastFreezeCount(${freezeMsTotal}ms)"
            )
        }

        val audTag = if (role == BaselineRole.SENDER) "audioOut" else "audioIn"
        val audJbPart = if (role == BaselineRole.VIEWER) {
            " jbMs(P50/P95/Max)=${fmtPct(audJbMsSeries, 1)}"
        } else {
            ""
        }
        sb.appendLine(
            "$audTag: bitrateKbps(P50/P95/Max)=${fmtPct(audBitrateKbpsSeries, 1)} " +
                "lossPct(P50/P95/Max)=${fmtPct(audLossPctSeries, 2)}(total=$audLastLost)" +
                audJbPart +
                " jitterMs(P50/P95/Max)=${fmtPct(audJitterMsSeries, 1)}"
        )

        val thermalDist = if (thermalCounts.isEmpty()) {
            "-"
        } else {
            thermalCounts.entries.joinToString(",", prefix = "[", postfix = "]") { (k, v) ->
                "${thermalName(k)}:$v"
            }
        }
        val batSpan = formatBatterySpan(firstRes, lastRes)
        val drainSummary = formatBatteryDrainRate(firstRes, lastRes)
        sb.appendLine(
            "resource: pssMb(P50/P95/Max)=${fmtPct(pssMbSeries, 1)} " +
                "batTempC(P50/P95/Max)=${fmtPct(batTempSeries, 1)} " +
                "thermalPeak=${thermalName(thermalPeak)}($thermalPeak)$thermalDist " +
                "bat=$batSpan drainRate=$drainSummary " +
                "currMa(P50/P95/Max)=${fmtPct(currMaSeries, 0)}"
        )
        sb.append("===================================================")
        return LogSanitizer.maskIpsInText(sb.toString())
    }

    private fun formatBatterySpan(start: ResourceSample?, end: ResourceSample?): String {
        if (start == null || end == null || !start.batteryPercent.isFinite() || !end.batteryPercent.isFinite()) {
            return "-"
        }
        val delta = end.batteryPercent - start.batteryPercent
        val sign = if (delta > 0.0) "+" else ""
        val chgFlag = if (start.isCharging || end.isCharging) 1 else 0
        return String.format(
            Locale.US,
            "%.0f%%->%.0f%%(delta=%s%.0f%%,chg=%d)",
            start.batteryPercent,
            end.batteryPercent,
            sign,
            delta,
            chgFlag
        )
    }

    private fun formatBatteryDrainRate(start: ResourceSample?, end: ResourceSample?): String {
        if (start == null || end == null) return "-"
        val dtMs = end.elapsedMs - start.elapsedMs
        if (dtMs < 10_000L) return "-"
        val hours = dtMs / 3_600_000.0
        val pctPart = if (start.batteryPercent.isFinite() && end.batteryPercent.isFinite()) {
            val dropPct = (start.batteryPercent - end.batteryPercent).coerceAtLeast(0.0)
            String.format(Locale.US, "%.1f%%/h", dropPct / hours)
        } else {
            "-"
        }
        val mahPart = if (start.chargeCounterMah.isFinite() && end.chargeCounterMah.isFinite()) {
            val dropMah = (start.chargeCounterMah - end.chargeCounterMah).coerceAtLeast(0.0)
            String.format(Locale.US, "(%.0fmAh/h)", dropMah / hours)
        } else {
            ""
        }
        return "$pctPart$mahPart"
    }

    private fun fmtOpt(value: Double, decimals: Int, suffix: String): String {
        if (!value.isFinite()) return "-"
        return String.format(Locale.US, "%.${decimals}f%s", value, suffix)
    }
}
