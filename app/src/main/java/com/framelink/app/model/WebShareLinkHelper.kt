package com.framelink.app.model

import android.content.Context
import com.framelink.app.signaling.RoomTopicBuilder

/**
 * Stores and builds the Web Viewer share URL (`https://<host>/?room=<6-digit>`)
 * so the Android sender can copy a direct-join link in one tap.
 */
object WebShareLinkHelper {

    const val DEFAULT_BASE_URL = "https://lyen2021.github.io/FrameLink"

    private const val PREFS_NAME = "framelink_web_share_prefs"
    private const val KEY_BASE_URL = "web_viewer_base_url"

    fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim().substringBefore('?').substringBefore('#')
        if (trimmed.isBlank()) return null
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
        val hostPart = withScheme.substringAfter("://").substringBefore('/')
        if (hostPart.isBlank() || !hostPart.contains('.')) return null
        return withScheme.trimEnd('/')
    }

    fun buildShareLink(baseUrl: String, roomCode: String): String? {
        val normalized = normalizeBaseUrl(baseUrl) ?: return null
        val cleanRoom = RoomTopicBuilder.normalizeRoomCode(roomCode)
        if (!RoomTopicBuilder.isValidRoomCode(cleanRoom)) return null
        return "$normalized/?room=$cleanRoom"
    }

    fun loadBaseUrl(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = sp.getString(KEY_BASE_URL, "")?.trim().orEmpty()
        return saved.ifBlank { DEFAULT_BASE_URL }
    }

    fun saveBaseUrl(context: Context, rawUrl: String): String? {
        val normalized = normalizeBaseUrl(rawUrl) ?: return null
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_BASE_URL, normalized).apply()
        return normalized
    }
}
