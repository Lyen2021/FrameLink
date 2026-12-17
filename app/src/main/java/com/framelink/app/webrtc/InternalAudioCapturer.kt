package com.framelink.app.webrtc

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Process
import com.framelink.app.logging.FrameLinkLog
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Pure real-time audio cadence & stale-buffer detector guarding against AudioRecord bursts
 * (e.g., REMOTE_SUBMIX / AudioPlaybackCapture backlog accumulated between peer sessions).
 * - Adds 0 ns delay when AudioRecord blocks naturally on the 10ms hardware clock.
 * - Flags stale kernel buffer drain when consecutive reads complete in < 2ms.
 * - Caps sustained delivery rate to 1.0x real-time so WebRTC NetEq jitter buffer never bloats.
 */
internal class AudioPacingGuard(
    private val frameDurationNs: Long = InternalAudioCapturer.FRAME_DURATION_NS,
    private val instantReadThresholdNs: Long = 2_000_000L,
    private val burstDrainThresholdFrames: Int = 3,
    private val maxLeadToleranceNs: Long = 20_000_000L
) {
    data class Decision(
        val shouldDrainStale: Boolean,
        val waitNs: Long
    )

    private var nextDeadlineNs: Long = 0L
    private var fastReadStreak: Int = 0

    fun reset() {
        nextDeadlineNs = 0L
        fastReadStreak = 0
    }

    fun onFrameRead(readDurationNs: Long, nowNs: Long): Decision {
        if (readDurationNs in 0 until instantReadThresholdNs) {
            fastReadStreak++
        } else {
            fastReadStreak = 0
        }

        val shouldDrain = fastReadStreak >= burstDrainThresholdFrames
        if (shouldDrain) {
            fastReadStreak = 0
            nextDeadlineNs = nowNs + frameDurationNs
            return Decision(shouldDrainStale = true, waitNs = 0L)
        }

        if (nextDeadlineNs == 0L || nowNs - nextDeadlineNs > frameDurationNs * 5) {
            // Fresh start or resumed after pause -> anchor cleanly without adding delay
            nextDeadlineNs = nowNs + frameDurationNs
            return Decision(shouldDrainStale = false, waitNs = 0L)
        }

        val waitNs = (nextDeadlineNs - nowNs - maxLeadToleranceNs).coerceAtLeast(0L)
        nextDeadlineNs += frameDurationNs
        return Decision(shouldDrainStale = false, waitNs = waitNs)
    }
}

/**
 * Captures Android internal app audio (48kHz stereo 16-bit PCM via AudioPlaybackCapture)
 * and optionally mixes live microphone audio (48kHz mono PCM on an independent thread + ring
 * buffer so hardware clock drift between REMOTE_SUBMIX and ADC mic never causes stutters).
 *
 * When microphone mixing is OFF, the hardware microphone is NEVER opened (zero conflict with
 * QQ/WeChat voice chat). Microphone mixing can also be toggled live while sharing.
 */
class InternalAudioCapturer(
    private val onAudioWarning: (String?) -> Unit
) : JavaAudioDeviceModule.AudioBufferCallback {

    companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val BYTES_PER_SAMPLE = 2
        const val FRAME_DURATION_NS = 10_000_000L // 10ms WebRTC cadence
        const val TEN_MS_MONO_SAMPLES = SAMPLE_RATE / 100 // 480 samples
        const val TEN_MS_STEREO_BYTES = TEN_MS_MONO_SAMPLES * CHANNELS * BYTES_PER_SAMPLE // 1920 bytes
        private const val MIC_RING_CAPACITY_SAMPLES = TEN_MS_MONO_SAMPLES * 6 // 60ms ring buffer
    }

    private val playbackLock = Any()
    private val micLock = Any()
    private val running = AtomicBoolean(false)
    private val pendingSessionFlush = AtomicBoolean(false)
    private val pacingGuard = AudioPacingGuard()
    private var drainScratch: ByteArray? = null

    @Volatile
    private var playbackRecord: AudioRecord? = null
    @Volatile
    private var nextSilenceDeadlineNs: Long = 0L

    // Independent microphone reader + tiny low-latency ring buffer
    @Volatile
    private var micEnabled = false
    @Volatile
    private var micRecord: AudioRecord? = null
    private var micNoiseSuppressor: NoiseSuppressor? = null
    private var micThread: Thread? = null

    private val micRingLock = Any()
    private val micRing = ShortArray(MIC_RING_CAPACITY_SAMPLES)
    private var micReadPos = 0
    private var micWritePos = 0
    private var micBufferedSamples = 0
    private val tempMicMixFrame = ShortArray(TEN_MS_MONO_SAMPLES)

    @Volatile
    private var targetGameGain: Float = 1.0f
    @Volatile
    private var targetMicGain: Float = 1.0f
    private var currentGameGain: Float = 1.0f
    private var currentMicGain: Float = 1.0f

    fun setMixVolumes(gameVolumePercent: Int, micVolumePercent: Int) {
        targetGameGain = PcmAudioMixer.percentToGain(gameVolumePercent)
        targetMicGain = PcmAudioMixer.percentToGain(micVolumePercent)
    }

    fun resetMixVolumes() {
        targetGameGain = 1.0f
        targetMicGain = 1.0f
    }

    /**
     * Requests a thread-safe non-blocking drain of stale buffered PCM on the next WebRTC
     * audio callback so reconnecting viewers never receive a 2x-speed backlog burst.
     */
    fun flushForNewSession() {
        pendingSessionFlush.set(true)
        clearMicRing()
        nextSilenceDeadlineNs = 0L
    }

    @SuppressLint("MissingPermission")
    fun start(
        mediaProjection: MediaProjection,
        enableInternalCapture: Boolean,
        enableMicrophone: Boolean
    ) {
        stop()
        running.set(true)
        pendingSessionFlush.set(true)
        pacingGuard.reset()
        nextSilenceDeadlineNs = 0L

        if (enableInternalCapture) {
            startPlaybackCaptureLocked(mediaProjection)
        } else {
            onAudioWarning(null)
        }

        if (enableMicrophone) {
            setMicrophoneEnabled(true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startPlaybackCaptureLocked(mediaProjection: MediaProjection) {
        try {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // Keep OS capture buffer tight (minBuf or 40ms floor) to prevent multi-second stale backlog
            val bufferSize = maxOf(
                if (minBuf > 0) minBuf else TEN_MS_STEREO_BYTES * 4,
                TEN_MS_STEREO_BYTES * 4
            )

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                onAudioWarning("系统音频内录初始化失败，当前以静音方式传输画面")
                return
            }

            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.stop() }
                runCatching { record.release() }
                onAudioWarning("系统音频内录未能启动（可能与当前应用或系统策略冲突），画面正常传输")
                return
            }

            synchronized(playbackLock) {
                if (running.get()) {
                    playbackRecord = record
                } else {
                    runCatching { record.stop() }
                    runCatching { record.release() }
                }
            }
            onAudioWarning(null)
        } catch (_: SecurityException) {
            onAudioWarning("缺少录音权限，暂无法内录应用声音（画面仍正常共享）")
        } catch (_: Throwable) {
            onAudioWarning("当前应用或系统限制内录音频，画面仍正常共享")
        }
    }

    @SuppressLint("MissingPermission")
    fun setMicrophoneEnabled(enabled: Boolean) {
        if (!running.get()) {
            micEnabled = false
            return
        }
        if (enabled) {
            startMicrophone()
        } else {
            stopMicrophone()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicrophone() {
        synchronized(micLock) {
            if (micEnabled && micRecord != null) return
            clearMicRing()
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferSize = maxOf(
                    if (minBuf > 0) minBuf * 2 else TEN_MS_MONO_SAMPLES * 2 * 6,
                    TEN_MS_MONO_SAMPLES * 2 * 6
                )
                // Use AudioSource.MIC to keep game audio in crisp 48kHz stereo A2DP/media mode
                val record = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    onAudioWarning("麦克风初始化失败（可能被其他语音软件占用），继续传输游戏内声音")
                    return
                }

                if (NoiseSuppressor.isAvailable()) {
                    micNoiseSuppressor = runCatching {
                        NoiseSuppressor.create(record.audioSessionId)?.apply { setEnabled(true) }
                    }.getOrNull()
                }

                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    runCatching { micNoiseSuppressor?.release() }
                    micNoiseSuppressor = null
                    runCatching { record.stop() }
                    runCatching { record.release() }
                    onAudioWarning("无法启动麦克风（可能正被 QQ/微信等占用），继续传输游戏内声音")
                    return
                }

                micRecord = record
                micEnabled = true

                val reader = Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    val chunk = ShortArray(TEN_MS_MONO_SAMPLES)
                    while (running.get() && micEnabled) {
                        val activeRec = micRecord ?: break
                        val read = try {
                            activeRec.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                        } catch (_: Throwable) {
                            -1
                        }
                        if (read > 0) {
                            pushMicSamples(chunk, read)
                        } else if (read < 0) {
                            break
                        }
                    }
                }, "FrameLinkMicCapture")
                micThread = reader
                reader.start()
            } catch (_: SecurityException) {
                onAudioWarning("缺少录音权限，暂无法混入麦克风声音")
            } catch (_: Throwable) {
                onAudioWarning("麦克风打开失败，继续仅传输应用内声音")
            }
        }
    }

    private fun stopMicrophone() {
        val recToStop: AudioRecord?
        val threadToJoin: Thread?
        val nsToRelease: NoiseSuppressor?
        synchronized(micLock) {
            micEnabled = false
            recToStop = micRecord
            micRecord = null
            threadToJoin = micThread
            micThread = null
            nsToRelease = micNoiseSuppressor
            micNoiseSuppressor = null
        }
        if (recToStop != null) {
            runCatching { recToStop.stop() }
        }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            runCatching { threadToJoin.join(300) }
        }
        runCatching { nsToRelease?.release() }
        runCatching { recToStop?.release() }
        clearMicRing()
    }

    private fun pushMicSamples(samples: ShortArray, count: Int) {
        synchronized(micRingLock) {
            for (i in 0 until count) {
                micRing[micWritePos] = samples[i]
                micWritePos = (micWritePos + 1) % MIC_RING_CAPACITY_SAMPLES
                if (micBufferedSamples < MIC_RING_CAPACITY_SAMPLES) {
                    micBufferedSamples++
                } else {
                    // Drop oldest sample to keep mic latency bounded (<60ms)
                    micReadPos = (micReadPos + 1) % MIC_RING_CAPACITY_SAMPLES
                }
            }
        }
    }

    private fun popMicSamples(dest: ShortArray, count: Int): Int {
        synchronized(micRingLock) {
            val available = minOf(micBufferedSamples, count)
            for (i in 0 until available) {
                dest[i] = micRing[micReadPos]
                micReadPos = (micReadPos + 1) % MIC_RING_CAPACITY_SAMPLES
            }
            micBufferedSamples -= available
            for (i in available until count) {
                dest[i] = 0
            }
            return available
        }
    }

    private fun clearMicRing() {
        synchronized(micRingLock) {
            micReadPos = 0
            micWritePos = 0
            micBufferedSamples = 0
        }
    }

    override fun onBuffer(
        buffer: ByteBuffer,
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bytesRead: Int,
        captureTimeNs: Long
    ): Long {
        val needed = buffer.capacity()
        val pRecord = playbackRecord
        val mixMic = micEnabled

        if (!running.get() || sampleRate != SAMPLE_RATE || channelCount != CHANNELS) {
            fillSilenceAndPace(buffer, needed)
            return System.nanoTime()
        }

        val endGameGain = targetGameGain
        val endMicGain = targetMicGain

        if (pRecord != null) {
            if (pendingSessionFlush.compareAndSet(true, false)) {
                val drainedChunks = drainStalePlaybackBuffer(pRecord, needed, keepLatestInto = null)
                pacingGuard.reset()
                if (drainedChunks > 0) {
                    FrameLinkLog.i(FrameLinkLog.TAG_AUDIO) {
                        "新会话已清空音频积压缓存: drained=${drainedChunks * 10}ms"
                    }
                }
            }

            buffer.clear()
            val readStartNs = System.nanoTime()
            val readResult = try {
                readExact(pRecord, buffer, needed)
            } catch (_: Throwable) {
                -1
            }
            val afterReadNs = System.nanoTime()

            if (readResult < needed) {
                pacingGuard.reset()
                fillSilenceAndPace(buffer, needed)
                if (readResult < 0 && running.get()) {
                    onAudioWarning("部分应用禁止音频内录（DRM 或隐私保护），画面继续正常传输")
                }
            } else {
                nextSilenceDeadlineNs = 0L
                val decision = pacingGuard.onFrameRead(afterReadNs - readStartNs, afterReadNs)
                if (decision.shouldDrainStale) {
                    val skipped = drainStalePlaybackBuffer(pRecord, needed, keepLatestInto = buffer)
                    if (skipped > 0) {
                        FrameLinkLog.i(FrameLinkLog.TAG_AUDIO) {
                            "检测到音频快读积压，已快进丢弃 ${skipped * 10}ms 旧帧以贴近实时"
                        }
                    }
                } else if (decision.waitNs > 0L) {
                    LockSupport.parkNanos(decision.waitNs)
                }
            }

            if (mixMic) {
                val frameSamples = minOf(needed / 4, tempMicMixFrame.size)
                popMicSamples(tempMicMixFrame, frameSamples)
                PcmAudioMixer.mixStereoWithMonoInPlace(
                    stereoBuffer = buffer,
                    monoMicSamples = tempMicMixFrame,
                    monoSampleCount = frameSamples,
                    startGameGain = currentGameGain,
                    endGameGain = endGameGain,
                    startMicGain = currentMicGain,
                    endMicGain = endMicGain
                )
            } else {
                PcmAudioMixer.scaleStereoInPlace(
                    stereoBuffer = buffer,
                    startGameGain = currentGameGain,
                    endGameGain = endGameGain
                )
            }
            currentGameGain = endGameGain
            currentMicGain = endMicGain
            buffer.position(0)
            return System.nanoTime()
        }

        // Internal capture is OFF: pace at exact 10ms cadence; if mic is ON, output mic audio
        paceTenMs()
        if (mixMic) {
            val frameSamples = minOf(needed / 4, tempMicMixFrame.size)
            popMicSamples(tempMicMixFrame, frameSamples)
            PcmAudioMixer.writeMonoAsStereo(
                stereoBuffer = buffer,
                monoMicSamples = tempMicMixFrame,
                monoSampleCount = frameSamples,
                startMicGain = currentMicGain,
                endMicGain = endMicGain
            )
            buffer.position(0)
        } else {
            zeroBuffer(buffer, needed)
        }
        currentGameGain = endGameGain
        currentMicGain = endMicGain
        return System.nanoTime()
    }

    private fun drainStalePlaybackBuffer(
        record: AudioRecord,
        chunkBytes: Int,
        keepLatestInto: ByteBuffer?
    ): Int {
        if (chunkBytes <= 0) return 0
        var scratch = drainScratch
        if (scratch == null || scratch.size < chunkBytes) {
            scratch = ByteArray(chunkBytes)
            drainScratch = scratch
        }
        var drainedChunks = 0
        var lastFullValid = false
        // Cap drain iterations at 300 (~3 seconds) so callback never spins unbounded
        while (drainedChunks < 300 && running.get()) {
            val n = try {
                record.read(scratch, 0, chunkBytes, AudioRecord.READ_NON_BLOCKING)
            } catch (_: Throwable) {
                -1
            }
            if (n <= 0) break
            if (n == chunkBytes) {
                drainedChunks++
                lastFullValid = true
            } else {
                // Partial non-blocking read means OS buffer is now empty
                break
            }
        }
        if (keepLatestInto != null && lastFullValid) {
            keepLatestInto.clear()
            keepLatestInto.put(scratch, 0, chunkBytes)
            keepLatestInto.position(0)
            keepLatestInto.limit(chunkBytes)
        }
        return drainedChunks
    }

    private fun readExact(record: AudioRecord, buffer: ByteBuffer, needed: Int): Int {
        buffer.position(0)
        buffer.limit(needed)
        val first = record.read(buffer, needed, AudioRecord.READ_BLOCKING)
        if (first == needed || first < 0 || !running.get()) {
            buffer.position(0)
            return first
        }
        if (first == 0) return 0

        var total = first
        val scratch = ByteArray(needed - total)
        while (total < needed && running.get()) {
            val r = record.read(scratch, 0, needed - total, AudioRecord.READ_BLOCKING)
            if (r <= 0) break
            buffer.position(total)
            buffer.put(scratch, 0, r)
            total += r
        }
        buffer.position(0)
        buffer.limit(needed)
        return total
    }

    private fun zeroBuffer(buffer: ByteBuffer, needed: Int) {
        buffer.clear()
        for (i in 0 until needed) {
            buffer.put(0)
        }
        buffer.rewind()
    }

    private fun fillSilenceAndPace(buffer: ByteBuffer, needed: Int) {
        zeroBuffer(buffer, needed)
        paceTenMs()
    }

    private fun paceTenMs() {
        val now = System.nanoTime()
        if (nextSilenceDeadlineNs == 0L || now - nextSilenceDeadlineNs > FRAME_DURATION_NS * 5) {
            nextSilenceDeadlineNs = now + FRAME_DURATION_NS
        } else {
            nextSilenceDeadlineNs += FRAME_DURATION_NS
        }
        val waitNs = nextSilenceDeadlineNs - System.nanoTime()
        if (waitNs > 0L) {
            LockSupport.parkNanos(waitNs)
        }
    }

    fun stop() {
        running.set(false)
        stopMicrophone()
        val recordToRelease: AudioRecord?
        synchronized(playbackLock) {
            recordToRelease = playbackRecord
            playbackRecord = null
        }
        if (recordToRelease != null) {
            runCatching { recordToRelease.stop() }
            runCatching { recordToRelease.release() }
        }
    }
}
