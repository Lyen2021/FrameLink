package com.framelink.app.model

import android.content.Context
import com.framelink.app.webrtc.PcmAudioMixer

data class ViewerVolumeSettings(
    val gameVolumePercent: Int = PcmAudioMixer.DEFAULT_VOLUME_PERCENT,
    val micVolumePercent: Int = PcmAudioMixer.DEFAULT_VOLUME_PERCENT
)

class ViewerVolumePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ViewerVolumeSettings {
        val game = prefs.getInt(KEY_GAME_VOLUME, PcmAudioMixer.DEFAULT_VOLUME_PERCENT)
            .coerceIn(PcmAudioMixer.MIN_VOLUME_PERCENT, PcmAudioMixer.MAX_VOLUME_PERCENT)
        val mic = prefs.getInt(KEY_MIC_VOLUME, PcmAudioMixer.DEFAULT_VOLUME_PERCENT)
            .coerceIn(PcmAudioMixer.MIN_VOLUME_PERCENT, PcmAudioMixer.MAX_VOLUME_PERCENT)
        return ViewerVolumeSettings(gameVolumePercent = game, micVolumePercent = mic)
    }

    fun save(settings: ViewerVolumeSettings) {
        prefs.edit()
            .putInt(
                KEY_GAME_VOLUME,
                settings.gameVolumePercent.coerceIn(
                    PcmAudioMixer.MIN_VOLUME_PERCENT,
                    PcmAudioMixer.MAX_VOLUME_PERCENT
                )
            )
            .putInt(
                KEY_MIC_VOLUME,
                settings.micVolumePercent.coerceIn(
                    PcmAudioMixer.MIN_VOLUME_PERCENT,
                    PcmAudioMixer.MAX_VOLUME_PERCENT
                )
            )
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "framelink_viewer_prefs"
        private const val KEY_GAME_VOLUME = "game_volume_percent"
        private const val KEY_MIC_VOLUME = "mic_volume_percent"
    }
}
