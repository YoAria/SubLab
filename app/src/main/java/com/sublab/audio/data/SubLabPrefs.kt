package com.sublab.audio.data

import android.content.Context
import com.sublab.audio.engine.HapticEngineMode
import com.sublab.audio.model.SubViewMode
import com.sublab.audio.ui.theme.SubThemeMode

class SubLabPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("sublab_v2_prefs", Context.MODE_PRIVATE)

    var themeMode: SubThemeMode
        get() = runCatching {
            SubThemeMode.valueOf(prefs.getString(KEY_THEME, SubThemeMode.MATERIAL_YOU_AUTO.name)!!)
        }.getOrDefault(SubThemeMode.MATERIAL_YOU_AUTO)
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    var selectedModelId: String
        get() = prefs.getString(KEY_MODEL_ID, "svi_1230") ?: "svi_1230"
        set(value) = prefs.edit().putString(KEY_MODEL_ID, value).apply()

    var viewMode: SubViewMode
        get() = runCatching {
            SubViewMode.valueOf(prefs.getString(KEY_VIEW_MODE, SubViewMode.REAL.name)!!)
        }.getOrDefault(SubViewMode.REAL)
        set(value) = prefs.edit().putString(KEY_VIEW_MODE, value.name).apply()

    var hapticSyncEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, value).apply()

    var hapticMode: HapticEngineMode
        get() = runCatching {
            HapticEngineMode.valueOf(prefs.getString(KEY_HAPTIC_MODE, HapticEngineMode.HYBRID.name)!!)
        }.getOrDefault(HapticEngineMode.HYBRID)
        set(value) = prefs.edit().putString(KEY_HAPTIC_MODE, value.name).apply()

    var hapticStrength: Float
        get() = prefs.getFloat(KEY_HAPTIC_STRENGTH, 0.90f).coerceIn(0.2f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_HAPTIC_STRENGTH, value).apply()

    var volume: Float
        get() = prefs.getFloat(KEY_VOLUME, 0.88f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_VOLUME, value).apply()

    var playbackSpeed: Float
        get() = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.5f, 1.5f)
        set(value) = prefs.edit().putFloat(KEY_SPEED, value).apply()

    var bassBoostLevel: Float
        get() = prefs.getFloat(KEY_BASS_BOOST, 0.72f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_BASS_BOOST, value).apply()

    var manualFreqHz: Float
        get() = prefs.getFloat(KEY_MANUAL_HZ, 26f).coerceIn(10f, 120f)
        set(value) = prefs.edit().putFloat(KEY_MANUAL_HZ, value).apply()

    var selectedDemoIndex: Int
        get() = prefs.getInt(KEY_DEMO_INDEX, 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_DEMO_INDEX, value).apply()

    var shutterBlurEnabled: Boolean
        get() = prefs.getBoolean(KEY_SHUTTER_BLUR, true)
        set(value) = prefs.edit().putBoolean(KEY_SHUTTER_BLUR, value).apply()

    companion object {
        private const val KEY_THEME = "theme_mode"
        private const val KEY_MODEL_ID = "selected_model_id"
        private const val KEY_VIEW_MODE = "view_mode"
        private const val KEY_HAPTIC_ENABLED = "haptic_enabled"
        private const val KEY_HAPTIC_MODE = "haptic_mode"
        private const val KEY_HAPTIC_STRENGTH = "haptic_strength"
        private const val KEY_VOLUME = "volume"
        private const val KEY_SPEED = "playback_speed"
        private const val KEY_BASS_BOOST = "bass_boost"
        private const val KEY_MANUAL_HZ = "manual_hz"
        private const val KEY_DEMO_INDEX = "demo_index"
        private const val KEY_SHUTTER_BLUR = "shutter_blur"
    }
}
