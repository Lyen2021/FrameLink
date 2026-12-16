package com.framelink.app

import com.framelink.app.model.StreamConfig
import com.framelink.app.model.TargetReceiverType
import com.framelink.app.model.VideoCodecPreference
import com.framelink.app.model.WebShareLinkHelper
import com.framelink.app.signaling.MqttSignalingClient
import com.framelink.app.signaling.MqttWireCodec
import com.framelink.app.signaling.ReceiverCheckResult
import com.framelink.app.signaling.ReceiverNegotiator
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.signaling.SignalingListener
import com.framelink.app.signaling.SignalingMessage
import com.framelink.app.webrtc.IceCandidateAnalyzer
import com.framelink.app.webrtc.IceServersConfig
import com.framelink.app.webrtc.RawStatsSnapshot
import com.framelink.app.webrtc.SdpUtils
import com.framelink.app.webrtc.StatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class Stage2SignalingAndIceTest {

    @Test
    fun saltedRoomTopicMatchesSpecFormatAndResistsEnumeration() {
        val code = RoomTopicBuilder.generateRoomCode()
        assertTrue(RoomTopicBuilder.isValidRoomCode(code))

        val topicA = RoomTopicBuilder.saltedTopicForRoom("123456")
        val topicB = RoomTopicBuilder.saltedTopicForRoom("123457")
        assertTrue(topicA.startsWith("framelink/v1/"))
        assertEquals("framelink/v1/".length + 64, topicA.length)
        assertEquals(topicA, RoomTopicBuilder.saltedTopicForRoom("123 456"))
        assertNotEquals(topicA, topicB)
        assertFalse(topicA.contains("123456"))
    }

    @Test
    fun stunConfigEnforcesPureP2pWithZeroTurnServers() {
        val urls = IceServersConfig.PUBLIC_STUN_URLS
        assertEquals(5, urls.size)
        assertTrue(urls.contains("stun:stun.miwifi.com:3478"))
        assertTrue(urls.contains("stun:stun.chat.bilibili.com:3478"))
        assertTrue(urls.contains("stun:stun.qq.com:3478"))
        assertTrue(urls.contains("stun:stun.cloudflare.com:3478"))
        assertTrue(urls.contains("stun:stun.l.google.com:19302"))
        assertTrue(urls.none { it.startsWith("turn:", ignoreCase = true) || it.startsWith("turns:", ignoreCase = true) })
    }

    @Test
    fun bitrateOptionsCodecDefaultsAndBrokerHostMatchStage3Spec() {
        // Guards against accidentally switching back to DNS-poisoned broker-cn.emqx.io
        assertEquals("broker.emqx.io", MqttSignalingClient.DEFAULT_BROKER_HOST)
        assertEquals(8883, MqttSignalingClient.DEFAULT_BROKER_PORT)

        assertEquals(listOf(6, 8, 10, 12), StreamConfig.BITRATE_OPTIONS_MBPS)
        assertEquals(listOf(VideoCodecPreference.H264, VideoCodecPreference.H265), VideoCodecPreference.entries)
        assertEquals(8, VideoCodecPreference.H264.defaultBitrateMbps)
        assertEquals(6, VideoCodecPreference.H265.defaultBitrateMbps)

        val webConfig = StreamConfig(targetReceiver = TargetReceiverType.WEB, codec = VideoCodecPreference.H265)
        assertEquals(VideoCodecPreference.H264, webConfig.effectiveCodec)
        assertTrue(webConfig.disableBFramesLowLatency)
        assertTrue(webConfig.forceStartBitrate8000Kbps)

        val androidConfig = StreamConfig(targetReceiver = TargetReceiverType.ANDROID, codec = VideoCodecPreference.H265)
        assertEquals(VideoCodecPreference.H265, androidConfig.effectiveCodec)
        assertFalse(androidConfig.disableBFramesLowLatency)
        assertFalse(androidConfig.forceStartBitrate8000Kbps)

        assertEquals(
            "https://lyen2021.github.io/FrameLink",
            WebShareLinkHelper.DEFAULT_BASE_URL
        )
        assertEquals(
            "https://lyen2021.github.io/FrameLink/?room=482917",
            WebShareLinkHelper.buildShareLink(WebShareLinkHelper.DEFAULT_BASE_URL, "482 917")
        )
        assertEquals(
            "https://lyen2021.github.io/FrameLink/?room=482917",
            WebShareLinkHelper.buildShareLink("lyen2021.github.io/FrameLink/", "482 917")
        )
        assertNull(WebShareLinkHelper.buildShareLink("https://lyen2021.github.io", "12345"))
    }

    @Test
    fun receiverNegotiatorEnforcesTargetReceiverMatchAndAndroidH265Negotiation() {
        // Android sender with H.265 + Android viewer supporting H.265 -> negotiates H.265
        val androidH265Cfg = StreamConfig(targetReceiver = TargetReceiverType.ANDROID, codec = VideoCodecPreference.H265)
        val okH265 = ReceiverNegotiator.evaluateJoin(
            config = androidH265Cfg,
            viewerClientTypeRaw = SignalingMessage.CLIENT_ANDROID,
            viewerSupportsH265 = true,
            senderSupportsH265 = true
        )
        assertTrue(okH265 is ReceiverCheckResult.Matched)
        assertEquals(VideoCodecPreference.H265, (okH265 as ReceiverCheckResult.Matched).negotiatedCodec)
        assertNull(okH265.fallbackNotice)

        // Android sender with H.265 + Android viewer without H.265 decode -> falls back to H.264
        val fallback = ReceiverNegotiator.evaluateJoin(
            config = androidH265Cfg,
            viewerClientTypeRaw = SignalingMessage.CLIENT_ANDROID,
            viewerSupportsH265 = false,
            senderSupportsH265 = true
        ) as ReceiverCheckResult.Matched
        assertEquals(VideoCodecPreference.H264, fallback.negotiatedCodec)
        assertNotNull(fallback.fallbackNotice)

        // Android sender + Web viewer -> explicit mismatch prompt
        val mismatchWeb = ReceiverNegotiator.evaluateJoin(
            config = androidH265Cfg,
            viewerClientTypeRaw = SignalingMessage.CLIENT_WEB,
            viewerSupportsH265 = false,
            senderSupportsH265 = true
        )
        assertTrue(mismatchWeb is ReceiverCheckResult.Mismatched)
        assertTrue((mismatchWeb as ReceiverCheckResult.Mismatched).viewerErrorMessage.contains("网页接收端"))

        // Web sender + Android viewer -> explicit mismatch prompt
        val webCfg = StreamConfig(targetReceiver = TargetReceiverType.WEB)
        val mismatchAndroid = ReceiverNegotiator.evaluateJoin(
            config = webCfg,
            viewerClientTypeRaw = SignalingMessage.CLIENT_ANDROID,
            viewerSupportsH265 = true,
            senderSupportsH265 = true
        )
        assertTrue(mismatchAndroid is ReceiverCheckResult.Mismatched)
        assertTrue((mismatchAndroid as ReceiverCheckResult.Mismatched).viewerErrorMessage.contains("安卓接收端"))

        // Web sender + Web viewer -> forced H.264
        val okWeb = ReceiverNegotiator.evaluateJoin(
            config = webCfg,
            viewerClientTypeRaw = SignalingMessage.CLIENT_WEB,
            viewerSupportsH265 = false,
            senderSupportsH265 = true
        ) as ReceiverCheckResult.Matched
        assertEquals(VideoCodecPreference.H264, okWeb.negotiatedCodec)
    }

    @Test
    fun sdpUtilsTunesH265ForAndroidAnd8000KbpsForWebH264() {
        val sdp = listOf(
            "v=0",
            "m=video 9 UDP/TLS/RTP/SAVPF 98 96",
            "a=rtpmap:98 H265/90000",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 profile-level-id=42e01f"
        ).joinToString("\r\n") + "\r\n"

        val tunedAndroidH265 = SdpUtils.tuneSdpForGaming(sdp, targetBitrateMbps = 6, stereoAudio = false)
        assertTrue(tunedAndroidH265.contains("a=fmtp:98 x-google-start-bitrate=5100;x-google-min-bitrate=3000;x-google-max-bitrate=15000"))

        val tunedWebH264 = SdpUtils.tuneSdpForGaming(
            sdp,
            targetBitrateMbps = 8,
            stereoAudio = false,
            forceStartBitrate8000 = true
        )
        assertTrue(tunedWebH264.contains("a=fmtp:96 profile-level-id=42e01f;x-google-start-bitrate=8000;x-google-min-bitrate=4000;x-google-max-bitrate=15000"))
    }

    @Test
    fun mqttWireCodecHandlesLargeSdpPayloads() {
        for (len in listOf(0, 127, 128, 16383, 16384, 50000)) {
            val encoded = MqttWireCodec.encodeRemainingLength(len)
            val decoded = MqttWireCodec.readRemainingLength(ByteArrayInputStream(encoded))
            assertEquals(len, decoded)
        }

        val topic = RoomTopicBuilder.saltedTopicForRoom("888666")
        val largeSdpPayload = ("v=0\r\n" + "a=candidate:1 1 udp 2122260223 192.168.1.5 54321 typ host\r\n".repeat(90))
            .toByteArray(Charsets.UTF_8)
        val packet = MqttWireCodec.encodePublish(topic, largeSdpPayload, qos = 1, packetId = 42)

        val stream = ByteArrayInputStream(packet)
        val first = stream.read()
        assertEquals(MqttWireCodec.TYPE_PUBLISH, (first ushr 4) and 0x0F)
        val flags = first and 0x0F
        val remaining = MqttWireCodec.readRemainingLength(stream)
        val body = ByteArray(remaining)
        assertEquals(remaining, stream.read(body))

        val decoded = MqttWireCodec.decodePublishPayload(flags, body)
        assertNotNull(decoded)
        assertEquals(topic, decoded!!.topic)
        assertEquals(1, decoded.qos)
        assertEquals(42, decoded.packetId)
        assertEquals(String(largeSdpPayload, Charsets.UTF_8), String(decoded.payload, Charsets.UTF_8))
    }

    @Test
    fun iceAnalyzerDiagnosesUdpBlockedAndSymmetricNatAccurately() {
        // Case 1: Only host candidates -> UDP / STUN blocked
        val blocked = IceCandidateAnalyzer()
        blocked.recordLocal("candidate:1 1 udp 2122260223 192.168.1.10 50000 typ host")
        blocked.recordLocal("candidate:2 1 udp 2122260222 fe80::1 50001 typ host")
        val diagBlocked = blocked.diagnoseFailure(isPublicMode = true)
        assertTrue(diagBlocked.title.contains("UDP"))

        // Case 2: Multiple external ports for the same local raddr:rport -> Symmetric NAT
        val sym = IceCandidateAnalyzer()
        sym.recordLocal("candidate:1 1 udp 1686052607 112.96.10.1 40123 typ srflx raddr 192.168.1.10 rport 55555")
        sym.recordLocal("candidate:2 1 udp 1686052606 112.96.10.1 48999 typ srflx raddr 192.168.1.10 rport 55555")
        sym.recordRemote("candidate:3 1 udp 1686052607 113.88.20.2 33210 typ srflx raddr 10.0.0.2 rport 51111")
        assertTrue(sym.isLocalSymmetricNat())
        assertFalse(sym.isRemoteSymmetricNat())
        val diagSym = sym.diagnoseFailure(isPublicMode = true)
        assertTrue(diagSym.title.contains("对称型 NAT"))
        assertTrue(diagSym.detail.contains("IPv6"))
    }

    @Test
    fun statsCalculatorFlagsPacketLossAbove4PercentWithoutLoweringQuality() {
        val calc = StatsCalculator()
        val s1 = RawStatsSnapshot(
            timestampUs = 1_000_000.0,
            frameWidth = 1920,
            frameHeight = 1080,
            reportedFps = 60.0,
            framesDecoded = 60L,
            bytesReceived = 1_000_000L,
            packetsReceived = 1000L,
            packetsLost = 0L,
            codecMimeType = "video/H265",
            currentRoundTripTimeSec = 0.022,
            localCandidateIp = "2409:8a55::10",
            remoteCandidateIp = "2409:8a55::20",
            localCandidateType = "host",
            remoteCandidateType = "host"
        )
        calc.update(s1)

        // 1 second later: 950 received, 50 lost => 5.0% loss (> 4%)
        val s2 = s1.copy(
            timestampUs = 2_000_000.0,
            framesDecoded = 120L,
            bytesReceived = 1_800_000L,
            packetsReceived = 1950L,
            packetsLost = 50L
        )
        val out = calc.update(s2)
        assertEquals(5.0, out.packetLossPercent, 0.05)
        assertEquals("H.265", out.codecName)
        assertEquals("P2P IPv6 直连 (host)", out.iceConnectionType)
        assertNotNull(out.networkWarning)
        assertTrue(out.networkWarning!!.contains("5.0%"))

        // Next second: 0% loss -> warning clears
        val s3 = s2.copy(
            timestampUs = 3_000_000.0,
            framesDecoded = 180L,
            bytesReceived = 2_600_000L,
            packetsReceived = 2950L,
            packetsLost = 50L
        )
        val clean = calc.update(s3)
        assertEquals(0.0, clean.packetLossPercent, 0.01)
        assertNull(clean.networkWarning)
    }

    @Test
    fun liveMqttSignalingExchangesLargeOfferOverEmqxCnTls() {
        val roomCode = RoomTopicBuilder.generateRoomCode()
        val hostReady = CountDownLatch(1)
        val viewerReady = CountDownLatch(1)
        val hostGotJoin = CountDownLatch(1)
        val viewerGotOffer = CountDownLatch(1)
        val selfEchoCount = AtomicInteger(0)
        val receivedOffer = AtomicReference<String>()

        val largeOfferSdp = "v=0\r\n" + "a=candidate:1 1 udp 2122260223 2409:8a55::1 54321 typ host\r\n".repeat(60)

        val host = MqttSignalingClient(roomCode = roomCode, autoReconnect = false)
        val viewer = MqttSignalingClient(roomCode = roomCode, autoReconnect = false)

        try {
            host.start(object : SignalingListener {
                override fun onReady() = hostReady.countDown()
                override fun onMessage(message: SignalingMessage) {
                    if (message.from == host.localSessionId) selfEchoCount.incrementAndGet()
                    if (message.type == SignalingMessage.TYPE_JOIN) {
                        hostGotJoin.countDown()
                        host.send(SignalingMessage.roomAck("HostPhone", roomCode))
                        host.send(SignalingMessage.offer(largeOfferSdp))
                    }
                }
                override fun onError(reason: String) = Unit
            })

            viewer.start(object : SignalingListener {
                override fun onReady() = viewerReady.countDown()
                override fun onMessage(message: SignalingMessage) {
                    if (message.from == viewer.localSessionId) selfEchoCount.incrementAndGet()
                    if (message.type == SignalingMessage.TYPE_OFFER) {
                        receivedOffer.set(message.sdp)
                        viewerGotOffer.countDown()
                    }
                }
                override fun onError(reason: String) = Unit
            })

            assertTrue("Host MQTT TLS connect & subscribe failed", hostReady.await(10, TimeUnit.SECONDS))
            assertTrue("Viewer MQTT TLS connect & subscribe failed", viewerReady.await(10, TimeUnit.SECONDS))

            assertTrue(viewer.send(SignalingMessage.join("ViewerTablet", roomCode, supportsH265 = true)))
            assertTrue("Host should receive viewer join via EMQX CN", hostGotJoin.await(8, TimeUnit.SECONDS))
            assertTrue("Viewer should receive 4KB SDP offer via EMQX CN", viewerGotOffer.await(8, TimeUnit.SECONDS))

            assertEquals(0, selfEchoCount.get())
            assertEquals(largeOfferSdp, receivedOffer.get())
        } finally {
            viewer.close()
            host.close()
        }
    }
}
