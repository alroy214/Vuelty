package com.vuelty.travel

import android.content.Context

internal class AppearancePreferences(context: Context, fileName: String = "vuelty_appearance") {
    private val preferences = context.getSharedPreferences(fileName, Context.MODE_PRIVATE)
    var darkMode: Boolean
        get() = preferences.getBoolean("dark_mode", false)
        set(enabled) { preferences.edit().putBoolean("dark_mode", enabled).apply() }
}
