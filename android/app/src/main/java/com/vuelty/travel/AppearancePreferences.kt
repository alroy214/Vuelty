package com.vuelty.travel

import android.content.Context
import com.alroy.foundation.appearance.AppearanceColors
import com.alroy.foundation.appearance.AppearanceSettings
import com.alroy.foundation.preferences.PreferencePolicy.ColorMode
import com.alroy.foundation.preferences.PreferencePolicy.ThemeMode

private const val MAX_PERSONAL_COLORS = 24

internal class AppearancePreferences(context: Context, fileName: String = "vuelty_appearance") {
    private val preferences = context.getSharedPreferences(fileName, Context.MODE_PRIVATE)

    var settings: AppearanceSettings
        get() {
            val values = preferences.all
            val legacy = when (values["dark_mode"]) {
                true -> ThemeMode.DARK
                false -> ThemeMode.LIGHT
                else -> ThemeMode.SYSTEM
            }
            return AppearanceSettings(
                theme = ThemeMode.fromWire(values["theme_mode"] as? String, legacy),
                dynamic = ColorMode.fromWire(values["color_mode"] as? String, ColorMode.APP) == ColorMode.DYNAMIC,
                appearance = AppearanceColors(
                    accent = values["appearance_accent"] as? Int,
                    surface = values["appearance_surface"] as? Int,
                    foreground = values["appearance_foreground"] as? Int,
                ),
            )
        }
        set(state) {
            preferences.edit().apply {
                putString("theme_mode", state.theme.wireValue())
                putString("color_mode", if (state.dynamic) ColorMode.DYNAMIC.wireValue() else ColorMode.APP.wireValue())
                listOf(
                    "appearance_accent" to state.appearance.accent,
                    "appearance_surface" to state.appearance.surface,
                    "appearance_foreground" to state.appearance.foreground,
                ).forEach { (key, value) -> if (value == null) remove(key) else putInt(key, value) }
            }.apply()
        }

    var customColors: List<Int>
        get() = (preferences.all["appearance_swatches"] as? String).orEmpty()
            .split(',').mapNotNull(String::toIntOrNull).distinct().take(MAX_PERSONAL_COLORS)
        set(colors) {
            preferences.edit().putString(
                "appearance_swatches", colors.distinct().take(MAX_PERSONAL_COLORS).joinToString(",")
            ).apply()
        }

    var languageTag: String
        get() = (preferences.all["application_language"] as? String).orEmpty()
        set(tag) { preferences.edit().putString("application_language", tag).apply() }
}
