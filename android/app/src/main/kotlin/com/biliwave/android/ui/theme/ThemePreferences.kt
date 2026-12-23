package com.biliwave.android.ui.theme

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-selectable appearance mode (A-12).
 */
enum class AppThemeMode(val wireValue: String, val labelZh: String) {
    SYSTEM("system", "跟随系统"),
    DARK("dark", "深色"),
    LIGHT("light", "浅色");

    companion object {
        fun fromWire(value: String?): AppThemeMode = when (value?.lowercase()) {
            "dark" -> DARK
            "light" -> LIGHT
            else -> SYSTEM
        }
    }
}

data class ThemePreferenceState(
    val mode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val listSwipeGesturesEnabled: Boolean = true,
)

/**
 * Lightweight persisted theme preferences shared across [com.biliwave.android.MainActivity]
 * and [com.biliwave.android.ui.BiliWaveViewModel].
 */
class ThemePreferencesStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readPersisted())
    val state: StateFlow<ThemePreferenceState> = _state.asStateFlow()

    private fun readPersisted(): ThemePreferenceState = ThemePreferenceState(
        mode = AppThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.wireValue)),
        dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
        listSwipeGesturesEnabled = prefs.getBoolean(KEY_LIST_SWIPE, true),
    )

    fun setThemeMode(mode: AppThemeMode) {
        if (_state.value.mode == mode) return
        _state.value = _state.value.copy(mode = mode)
        prefs.edit().putString(KEY_THEME_MODE, mode.wireValue).apply()
    }

    fun setListSwipeGesturesEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(listSwipeGesturesEnabled = enabled)
        prefs.edit { putBoolean(KEY_LIST_SWIPE, enabled) }
    }

    fun setDynamicColor(enabled: Boolean) {
        if (_state.value.dynamicColor == enabled) return
        _state.value = _state.value.copy(dynamicColor = enabled)
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "biliwave_theme_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_LIST_SWIPE = "list_swipe_gestures_enabled"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    }
}
