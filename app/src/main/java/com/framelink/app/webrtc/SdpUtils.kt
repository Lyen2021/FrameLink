package com.framelink.app.webrtc

object SdpUtils {

    private const val MAX_HEADROOM_BITRATE_KBPS = 15_000

    /**
     * Tunes WebRTC SDP for high-motion 1080p60 gaming:
     * 1. Injects start/min/max bitrate parameters on H.264 / H.265 fmtp lines.
     *    When [forceStartBitrate8000] is true (Web receiver mode), locks initial start bitrate
     *    to at least 8000 kbps so browser decoders lock crisp immediately.
     * 2. Configures Opus for crisp 48kHz stereo game audio (128 kbps, DTX off).
     */
    fun tuneSdpForGaming(
        sdp: String,
        targetBitrateMbps: Int,
        stereoAudio: Boolean = true,
        forceStartBitrate8000: Boolean = false
    ): String {
        val lines = sdp.split("\r\n", "\n").toMutableList()
        val startKbps = if (forceStartBitrate8000) {
            maxOf(8_000, targetBitrateMbps * 1000)
        } else {
            (targetBitrateMbps * 850).coerceAtLeast(2500)
        }
        val minKbps = (targetBitrateMbps * 500).coerceAtLeast(1500)
        val maxKbps = maxOf(targetBitrateMbps * 1000, MAX_HEADROOM_BITRATE_KBPS)

        val videoPayloadTypes = findPayloadTypes(lines, setOf("H264", "H265"))
        val opusPayloadTypes = if (stereoAudio) findPayloadTypes(lines, setOf("opus")) else emptySet()

        val result = ArrayList<String>(lines.size + 4)
        val patchedFmtp = HashSet<String>()

        for (line in lines) {
            if (line.startsWith("a=fmtp:")) {
                val spaceIdx = line.indexOf(' ')
                if (spaceIdx > 7) {
                    val pt = line.substring(7, spaceIdx)
                    val params = line.substring(spaceIdx + 1)
                    when {
                        pt in videoPayloadTypes -> {
                            patchedFmtp.add(pt)
                            val updated = upsertFmtpParams(
                                params,
                                linkedMapOf(
                                    "x-google-start-bitrate" to startKbps.toString(),
                                    "x-google-min-bitrate" to minKbps.toString(),
                                    "x-google-max-bitrate" to maxKbps.toString()
                                )
                            )
                            result.add("a=fmtp:$pt $updated")
                            continue
                        }
                        pt in opusPayloadTypes -> {
                            patchedFmtp.add(pt)
                            val updated = upsertFmtpParams(
                                params,
                                linkedMapOf(
                                    "stereo" to "1",
                                    "sprop-stereo" to "1",
                                    "maxaveragebitrate" to "128000",
                                    "usedtx" to "0",
                                    "cbr" to "0"
                                )
                            )
                            result.add("a=fmtp:$pt $updated")
                            continue
                        }
                    }
                }
            }
            result.add(line)
        }

        // Insert missing a=fmtp lines right after their a=rtpmap lines if none existed
        val missingVideo = videoPayloadTypes - patchedFmtp
        val missingOpus = opusPayloadTypes - patchedFmtp
        if (missingVideo.isNotEmpty() || missingOpus.isNotEmpty()) {
            val withInserts = ArrayList<String>(result.size + missingVideo.size + missingOpus.size)
            for (line in result) {
                withInserts.add(line)
                if (line.startsWith("a=rtpmap:")) {
                    val pt = line.substring(9).substringBefore(' ')
                    if (pt in missingVideo) {
                        withInserts.add(
                            "a=fmtp:$pt x-google-start-bitrate=$startKbps;" +
                                "x-google-min-bitrate=$minKbps;x-google-max-bitrate=$maxKbps"
                        )
                    } else if (pt in missingOpus) {
                        withInserts.add(
                            "a=fmtp:$pt stereo=1;sprop-stereo=1;maxaveragebitrate=128000;usedtx=0;cbr=0"
                        )
                    }
                }
            }
            return joinSdpLines(withInserts)
        }

        return joinSdpLines(result)
    }

    private fun findPayloadTypes(lines: List<String>, codecNames: Set<String>): Set<String> {
        val found = LinkedHashSet<String>()
        for (line in lines) {
            if (!line.startsWith("a=rtpmap:")) continue
            val body = line.substring(9)
            val spaceIdx = body.indexOf(' ')
            if (spaceIdx <= 0) continue
            val pt = body.substring(0, spaceIdx)
            val codec = body.substring(spaceIdx + 1).substringBefore('/')
            if (codecNames.any { it.equals(codec, ignoreCase = true) }) {
                found.add(pt)
            }
        }
        return found
    }

    private fun upsertFmtpParams(existing: String, updates: Map<String, String>): String {
        val map = LinkedHashMap<String, String>()
        existing.split(';').forEach { token ->
            val trimmed = token.trim()
            if (trimmed.isEmpty()) return@forEach
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                map[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
            } else {
                map[trimmed] = ""
            }
        }
        updates.forEach { (k, v) -> map[k] = v }
        return map.entries.joinToString(";") { (k, v) ->
            if (v.isEmpty()) k else "$k=$v"
        }
    }

    private fun joinSdpLines(lines: List<String>): String {
        val trimmed = if (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.dropLast(1)
        } else {
            lines
        }
        return trimmed.joinToString("\r\n") + "\r\n"
    }
}
