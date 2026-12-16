package com.framelink.app

import com.framelink.app.model.DisplayScaleMode
import com.framelink.app.model.ViewerState
import com.framelink.app.model.ViewerStats
import com.framelink.app.signaling.LanWebSocketClient
import com.framelink.app.signaling.LanWebSocketServer
import com.framelink.app.signaling.NetworkUtils
import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.ui.scalingTypeFor
import com.framelink.app.webrtc.CaptureSize
import com.framelink.app.webrtc.CaptureSizeCalculator
import com.framelink.app.webrtc.ControlChannelMessage
import com.framelink.app.webrtc.PcmAudioMixer
import com.framelink.app.webrtc.RawStatsSnapshot
import com.framelink.app.webrtc.SdpUtils
import com.framelink.app.webrtc.StatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RendererCommon
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class Stage1CoreTest {

    @Test
    fun pcmAudioMixerBlendsStereoAndMonoWithoutOverflowAndSupports0To150Gains() {
        // 2 stereo frames = 8 bytes (little-endian PCM16)
        val buf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 10000)      // frame 0 left (game)
        buf.putShort(2, -10000)     // frame 0 right (game)
        buf.putShort(4, 30000)      // frame 1 left (loud explosion)
        buf.putShort(6, -30000)     // frame 1 right (loud explosion)

        val mic = shortArrayOf(4000, 25000)
        PcmAudioMixer.mixStereoWithMonoInPlace(
            stereoBuffer = buf,
            monoMicSamples = mic,
            monoSampleCount = 2,
            startGameGain = 0.5f,
            endGameGain = 0.5f,
            startMicGain = 1.5f,
            endMicGain = 1.5f
        )

        // Frame 0: game 50% (5000/-5000) + mic 150% (6000) => 11000 / 1000
        assertEquals(11000, buf.getShort(0).toInt())
        assertEquals(1000, buf.getShort(2).toInt())

        // Frame 1 left: 15000 + 37500 = 52500 -> soft-limited cleanly below 32767 (zero wrap-around)
        val loudLeft = buf.getShort(4).toInt()
        assertTrue("Expected soft-limited positive peak, got $loudLeft", loudLeft in 29000..32767)
        // Frame 1 right: -15000 + 37500 = 22500 (still below threshold -> linear)
        assertEquals(22500, buf.getShort(6).toInt())

        // Game muted (0%) while mic boosted (150%)
        val muteGameBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        muteGameBuf.putShort(0, 20000)
        muteGameBuf.putShort(2, -20000)
        muteGameBuf.putShort(4, 20000)
        muteGameBuf.putShort(6, -20000)
        PcmAudioMixer.mixStereoWithMonoInPlace(
            stereoBuffer = muteGameBuf,
            monoMicSamples = shortArrayOf(1000, 2000),
            monoSampleCount = 2,
            startGameGain = 0f,
            endGameGain = 0f,
            startMicGain = 1.5f,
            endMicGain = 1.5f
        )
        assertEquals(1500, muteGameBuf.getShort(0).toInt())
        assertEquals(1500, muteGameBuf.getShort(2).toInt())
        assertEquals(3000, muteGameBuf.getShort(4).toInt())
        assertEquals(3000, muteGameBuf.getShort(6).toInt())

        // Game-only stereo scaling with smooth ramp 0% -> 100%
        val rampBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        rampBuf.putShort(0, 10000)
        rampBuf.putShort(2, 10000)
        rampBuf.putShort(4, 10000)
        rampBuf.putShort(6, 10000)
        PcmAudioMixer.scaleStereoInPlace(rampBuf, startGameGain = 0f, endGameGain = 1f)
        assertEquals(0, rampBuf.getShort(0).toInt())
        assertEquals(10000, rampBuf.getShort(4).toInt())

        // ControlChannelMessage encoding & 0..150 clamping
        val encoded = ControlChannelMessage.encode(ControlChannelMessage.audioGain(-10, 220))
        val decoded = ControlChannelMessage.decode(encoded)
        assertNotNull(decoded)
        assertEquals(ControlChannelMessage.TYPE_AUDIO_GAIN, decoded?.type)
        assertEquals(0, decoded?.gameVolumePercent)
        assertEquals(150, decoded?.micVolumePercent)
    }

    @Test
    fun viewerSessionIdStaysStableAcrossStatsUpdatesAndScaleModeMapsCorrectly() {
        // Guards against the 1-second SurfaceViewRenderer flicker bug where recomposing on
        // stats updates recreated the renderer when keyed on non-stable EglBase.Context wrappers.
        val initial = ViewerState(sessionId = 42L, isConnected = true)
        val afterStats = initial.copy(
            stats = ViewerStats(width = 1080, height = 2400, fps = 60.0, bitrateMbps = 8.0),
            hasFirstFrame = true
        )
        assertEquals(42L, afterStats.sessionId)
        assertEquals(RendererCommon.ScalingType.SCALE_ASPECT_FIT, scalingTypeFor(DisplayScaleMode.FIT))
        assertEquals(RendererCommon.ScalingType.SCALE_ASPECT_FILL, scalingTypeFor(DisplayScaleMode.FILL))
    }

    @Test
    fun captureSizeCalculatorPreservesOrientationAndAspect() {
        // 16:9 portrait <-> landscape
        assertEquals(CaptureSize(1080, 1920), CaptureSizeCalculator.calculate(1080, 1920, 1080))
        assertEquals(CaptureSize(1920, 1080), CaptureSizeCalculator.calculate(1920, 1080, 1080))

        // 20:9 modern gaming phone (1220x2712 -> 1080x2400)
        assertEquals(CaptureSize(1080, 2400), CaptureSizeCalculator.calculate(1220, 2712, 1080))
        assertEquals(CaptureSize(2400, 1080), CaptureSizeCalculator.calculate(2712, 1220, 1080))

        // 16:10 gaming tablet (2560x1600 -> 1728x1080)
        assertEquals(CaptureSize(1728, 1080), CaptureSizeCalculator.calculate(2560, 1600, 1080))

        // 720p downscale
        assertEquals(CaptureSize(1280, 720), CaptureSizeCalculator.calculate(1920, 1080, 720))

        // Never upscale smaller displays
        assertEquals(CaptureSize(720, 1280), CaptureSizeCalculator.calculate(720, 1280, 1080))
    }

    @Test
    fun sdpUtilsTunesBitrateAndOpusStereo() {
        val sampleSdp = listOf(
            "v=0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
            "a=rtpmap:111 opus/48000/2",
            "a=fmtp:111 minptime=10;useinbandfec=1",
            "m=video 9 UDP/TLS/RTP/SAVPF 96 97",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=640c1f",
            "a=rtpmap:97 VP8/90000"
        ).joinToString("\r\n") + "\r\n"

        val tunedAndroid = SdpUtils.tuneSdpForGaming(sampleSdp, targetBitrateMbps = 8, stereoAudio = true)
        assertTrue(tunedAndroid.contains("x-google-start-bitrate=6800"))
        assertTrue(tunedAndroid.contains("x-google-min-bitrate=4000"))
        assertTrue(tunedAndroid.contains("x-google-max-bitrate=15000"))

        val tunedWeb = SdpUtils.tuneSdpForGaming(
            sampleSdp,
            targetBitrateMbps = 8,
            stereoAudio = true,
            forceStartBitrate8000 = true
        )
        assertTrue(tunedWeb.contains("x-google-start-bitrate=8000"))
        assertTrue(tunedWeb.contains("stereo=1"))
        assertTrue(tunedWeb.contains("sprop-stereo=1"))
        assertTrue(tunedWeb.contains("maxaveragebitrate=128000"))
        assertTrue(tunedWeb.contains("usedtx=0"))
        assertTrue(tunedWeb.endsWith("\r\n"))
    }

    @Test
    fun statsCalculatorComputesBitrateFpsRttAndIceType() {
        val calc = StatsCalculator()

        val first = RawStatsSnapshot(
            timestampUs = 1_000_000.0,
            frameWidth = 1920,
            frameHeight = 1080,
            reportedFps = 60.0,
            framesDecoded = 60L,
            bytesReceived = 1_000_000L,
            codecMimeType = "video/H264",
            currentRoundTripTimeSec = 0.006,
            localCandidateIp = "192.168.1.10",
            remoteCandidateIp = "192.168.1.20",
            localCandidateType = "host",
            remoteCandidateType = "host",
            jitterBufferDelaySec = 0.30,
            jitterBufferEmittedCount = 60L,
            totalDecodeTimeSec = 0.24
        )
        calc.update(first)

        // 1 second later: +1,000,000 bytes = 8.0 Mbps
        val second = first.copy(
            timestampUs = 2_000_000.0,
            framesDecoded = 120L,
            bytesReceived = 2_000_000L,
            jitterBufferDelaySec = 0.60,
            jitterBufferEmittedCount = 120L,
            totalDecodeTimeSec = 0.48
        )
        val stats = calc.update(second)

        assertEquals(1920, stats.width)
        assertEquals(1080, stats.height)
        assertEquals(60.0, stats.fps, 0.01)
        assertEquals(8.0, stats.bitrateMbps, 0.01)
        assertEquals(6.0, stats.rttMs, 0.01)
        assertEquals("H.264", stats.codecName)
        assertEquals("P2P IPv4 直连 (host)", stats.iceConnectionType)
        assertEquals(5.0, stats.jitterBufferMs, 0.01)
        assertEquals(4.0, stats.decodeTimeMs, 0.01)

        // IPv6 direct classification
        assertEquals(
            "P2P IPv6 直连 (host)",
            StatsCalculator.classifyIceType("2409:8a00::1", "2409:8a00::2", "host", "host", false)
        )
        assertEquals(
            "P2P IPv4 直连 (srflx)",
            StatsCalculator.classifyIceType("192.168.1.10", "112.96.1.2", "srflx", "srflx", false)
        )
        assertEquals(
            "连接失败",
            StatsCalculator.classifyIceType("", "", "", "", true)
        )
    }

    @Test
    fun networkUrlNormalizationHandlesCommonUserInputs() {
        assertEquals("ws://192.168.1.25:9876", NetworkUtils.normalizeWebSocketUrl("192.168.1.25"))
        assertEquals("ws://192.168.1.25:9900", NetworkUtils.normalizeWebSocketUrl("192.168.1.25：9900"))
        assertEquals("ws://192.168.1.25:9876", NetworkUtils.normalizeWebSocketUrl(" ws://192.168.1.25:9876/ "))
        assertEquals("ws://[2409::1]:9876", NetworkUtils.normalizeWebSocketUrl("2409::1"))
        assertNull(NetworkUtils.normalizeWebSocketUrl(""))
        assertNull(NetworkUtils.normalizeWebSocketUrl("192.168.1.25:99999"))
    }

    @Test
    fun lanWebSocketServerAndClientExchangeLargeSdpOverLoopback() {
        val serverReceived = AtomicReference<String>()
        val clientReceived = AtomicReference<String>()
        val serverGotLatch = CountDownLatch(1)
        val clientGotLatch = CountDownLatch(1)
        val clientConnectedLatch = CountDownLatch(1)

        val largeOfferSdp = "v=0\r\n" + "a=candidate:1 1 udp 2122260223 192.168.1.5 54321 typ host\r\n".repeat(90)
        val largeAnswerSdp = "v=0\r\n" + "a=rtpmap:96 H264/90000\r\n".repeat(120)

        var server: LanWebSocketServer? = null
        server = LanWebSocketServer(
            preferredPort = 19876,
            onClientConnected = {},
            onMessage = { raw ->
                serverReceived.set(raw)
                serverGotLatch.countDown()
                // Reply with a >3KB offer message to verify 16-bit extended server framing
                server?.sendText(SignalingMessage.encode(SignalingMessage.offer(largeOfferSdp)))
            },
            onClientDisconnected = {}
        )

        val port = server.start()
        val client = LanWebSocketClient(
            onConnected = {
                clientConnectedLatch.countDown()
            },
            onMessage = { raw ->
                clientReceived.set(raw)
                clientGotLatch.countDown()
            },
            onDisconnected = {},
            onError = {}
        )

        try {
            client.connect("ws://127.0.0.1:$port")
            assertTrue("WebSocket should connect on loopback", clientConnectedLatch.await(5, TimeUnit.SECONDS))

            val sent = client.sendText(SignalingMessage.encode(SignalingMessage.answer(largeAnswerSdp)))
            assertTrue("Client sendText should succeed", sent)
            assertTrue("Server should receive large masked frame", serverGotLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Client should receive large unmasked frame", clientGotLatch.await(5, TimeUnit.SECONDS))

            val decodedAtServer = SignalingMessage.decode(serverReceived.get())
            val decodedAtClient = SignalingMessage.decode(clientReceived.get())
            assertNotNull(decodedAtServer)
            assertNotNull(decodedAtClient)
            assertEquals(largeAnswerSdp, decodedAtServer?.sdp)
            assertEquals(largeOfferSdp, decodedAtClient?.sdp)
        } finally {
            client.disconnect()
            server.stop()
        }
    }
}
