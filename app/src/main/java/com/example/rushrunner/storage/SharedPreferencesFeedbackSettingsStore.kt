package com.example.rushrunner.storage

import android.content.Context
import com.example.rushrunner.gameplay.FeedbackSettings
import com.example.rushrunner.gameplay.FeedbackSettingsStore

internal class SharedPreferencesFeedbackSettingsStore(context: Context) : FeedbackSettingsStore {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readSettings(): FeedbackSettings = FeedbackSettings(
        soundEnabled = preferences.getBoolean(KEY_SOUND_ENABLED, true),
        vibrationEnabled = preferences.getBoolean(KEY_VIBRATION_ENABLED, true),
    )

    override fun writeSettings(settings: FeedbackSettings) {
        preferences.edit()
            .putBoolean(KEY_SOUND_ENABLED, settings.soundEnabled)
            .putBoolean(KEY_VIBRATION_ENABLED, settings.vibrationEnabled)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "rush_runner_feedback_settings"
        const val KEY_SOUND_ENABLED = "sound_enabled"
        const val KEY_VIBRATION_ENABLED = "vibration_enabled"
    }
}
