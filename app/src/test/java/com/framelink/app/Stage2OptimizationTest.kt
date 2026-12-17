package com.framelink.app

import com.framelink.app.signaling.MqttWireCodec
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.webrtc.AudioPacingGuard
import com.framelink.app.webrtc.WebRtcRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.LowLatencyFormatTier
import org.webrtc.LowLatencyFormatTuner
import java.io.ByteArrayInputStream

class Stage2OptimizationTest {

    @Test
    fun audioPacingGuardAddsZeroDelayOnLiveClockAndDetectsStaleBacklogBurst() {
        val guard = AudioPacingGuard()
        var nowNs = 1_000_000_000L

        // Normal live AudioRecord blocking ~10ms per read => zero wait, no stale drain
        for (i in 0 until 20) {
            nowNs += 10_000_000L
            val d = guard.onFrameRead(readDurationNs = 9_800_000L, nowNs = nowNs)
            assertFalse("Live 10ms read should not trigger stale drain at tick $i", d.shouldDrainStale)
            assertEquals("Live 10ms read should add 0 ns delay at tick $i", 0L, d.waitNs)
        }

        // Simulate 3 consecutive instant (<2ms) reads from stale AudioRecord backlog => triggers drain!
        nowNs += 400_000L
        assertFalse(guard.onFrameRead(readDurationNs = 300_000L, nowNs = nowNs).shouldDrainStale)
        nowNs += 400_000L
        assertFalse(guard.onFrameRead(readDurationNs = 300_000L, nowNs = nowNs).shouldDrainStale)
        nowNs += 400_000L
        val burstDecision = guard.onFrameRead(readDurationNs = 300_000L, nowNs = nowNs)
        assertTrue("3 consecutive instant reads must trigger stale buffer drain", burstDecision.shouldDrainStale)
        assertEquals(0L, burstDecision.waitNs)

        // Simulate sustained 2x-speed reads (5ms each, above 2ms instant threshold):
        // after absorbing 20ms lead tolerance, guard must return positive waitNs to cap at 1.0x realtime
        guard.reset()
        nowNs = 2_000_000_000L
        var sawThrottle = false
        for (i in 0 until 12) {
            nowNs += 5_000_000L
            val d = guard.onFrameRead(readDurationNs = 5_000_000L, nowNs = nowNs)
            assertFalse(d.shouldDrainStale)
            if (d.waitNs > 0L) sawThrottle = true
        }
        assertTrue("Sustained 2x-rate reads must be paced to protect NetEq", sawThrottle)
    }

    @Test
    fun lowLatencyCodecTiersAndPlayoutFieldTrialsMatchM150Spec() {
        val encApi35 = LowLatencyFormatTuner.encoderTiersForApi(35)
        assertEquals(
            listOf(
                LowLatencyFormatTier.FULL,
                LowLatencyFormatTier.LOW_LATENCY_NO_BFRAME,
                LowLatencyFormatTier.NO_BFRAME_PRIORITY,
                LowLatencyFormatTier.ORIGINAL
            ),
            encApi35
        )
        assertEquals(
            listOf(LowLatencyFormatTier.NO_BFRAME_PRIORITY, LowLatencyFormatTier.ORIGINAL),
            LowLatencyFormatTuner.encoderTiersForApi(29)
        )

        val decApi35 = LowLatencyFormatTuner.decoderTiersForApi(35)
        assertEquals(
            listOf(
                LowLatencyFormatTier.DECODER_LOW_LATENCY,
                LowLatencyFormatTier.DECODER_PRIORITY_ONLY,
                LowLatencyFormatTier.ORIGINAL
            ),
            decApi35
        )

        val trials = WebRtcRuntime.LOW_LATENCY_FIELD_TRIALS
        assertTrue(trials.contains("WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:60/"))
        assertTrue(trials.contains("WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:60/"))
    }

    @Test
    fun mqttWireCodecHandlesQos0PublishAndSubscribeCleanly() {
        val topic = RoomTopicBuilder.saltedTopicForRoom("489071")
        val payload = "{\"type\":\"ice\",\"candidate\":\"candidate:1 1 udp 1 192.168.1.2 5000 typ host\"}"
            .toByteArray(Charsets.UTF_8)

        val pubPacket = MqttWireCodec.encodePublish(topic, payload, qos = 0, packetId = 0)
        val input = ByteArrayInputStream(pubPacket)
        val first = input.read()
        assertEquals(MqttWireCodec.TYPE_PUBLISH, (first ushr 4) and 0x0F)
        val flags = first and 0x0F
        assertEquals(0, (flags shr 1) and 0x03)
        val rem = MqttWireCodec.readRemainingLength(input)
        val body = ByteArray(rem)
        assertEquals(rem, input.read(body))

        val decoded = MqttWireCodec.decodePublishPayload(flags, body)
        assertNotNull(decoded)
        assertEquals(topic, decoded!!.topic)
        assertEquals(0, decoded.qos)
        assertEquals(0, decoded.packetId)
        assertEquals(String(payload, Charsets.UTF_8), String(decoded.payload, Charsets.UTF_8))

        val subPacket = MqttWireCodec.encodeSubscribe(packetId = 7, topic = topic, qos = 0)
        assertEquals((MqttWireCodec.TYPE_SUBSCRIBE shl 4) or 0x02, subPacket[0].toInt() and 0xFF)
        assertEquals(0, subPacket.last().toInt() and 0xFF)
    }
}
