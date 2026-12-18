package com.vuelty.travel

import android.content.Context
import com.alroy.foundation.preferences.PreferencePolicy.ColorMode
import com.alroy.foundation.preferences.PreferencePolicy.ThemeMode

internal class AppearancePreferences(context: Context, fileName: String = "vuelty_appearance") {
    private val preferences = context.getSharedPreferences(fileName, Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() {
            val legacy = when (preferences.all["dark_mode"]) {
                true -> ThemeMode.DARK
                false -> ThemeMode.LIGHT
                else -> ThemeMode.SYSTEM
            }
            return ThemeMode.fromWire(preferences.all["theme_mode"] as? String, legacy)
        }
        set(mode) { preferences.edit().putString("theme_mode", mode.wireValue()).apply() }

    var colorMode: ColorMode
        get() = ColorMode.fromWire(preferences.all["color_mode"] as? String, ColorMode.APP)
        set(mode) { preferences.edit().putString("color_mode", mode.wireValue()).apply() }

    var languageTag: String
        get() = (preferences.all["application_language"] as? String).orEmpty()
        set(tag) { preferences.edit().putString("application_language", tag).apply() }
}
