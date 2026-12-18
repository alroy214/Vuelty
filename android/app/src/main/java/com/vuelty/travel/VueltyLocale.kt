package com.vuelty.travel

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import com.alroy.foundation.preferences.PreferencePolicy

private val supportedLocales = setOf("en", "he", "es")

internal fun localizedVueltyContext(base: Context): Context {
    if (Build.VERSION.SDK_INT >= 33) return base
    val language = currentVueltyLanguage(base)
    if (language.isEmpty()) return base
    val override = Configuration(base.resources.configuration).apply {
        setLocales(LocaleList.forLanguageTags(language))
    }
    return base.createConfigurationContext(override)
}

internal fun currentVueltyLanguage(context: Context): String {
    val stored = if (Build.VERSION.SDK_INT >= 33) {
        VueltyApi33Locale.read(context)
    } else {
        AppearancePreferences(context).languageTag
    }
    return PreferencePolicy.normalizeLocaleTag(stored, supportedLocales)
}

internal fun setVueltyLanguage(activity: Activity, requested: String) {
    if (!PreferencePolicy.isSupportedLocaleSelection(requested, supportedLocales)) return
    val tag = PreferencePolicy.normalizeLocaleTag(requested, supportedLocales)
    if (tag == currentVueltyLanguage(activity)) return
    if (Build.VERSION.SDK_INT >= 33) {
        VueltyApi33Locale.write(activity, tag)
    } else {
        AppearancePreferences(activity).languageTag = tag
        activity.recreate()
    }
}

@RequiresApi(33)
private object VueltyApi33Locale {
    fun read(context: Context): String =
        checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales
            .let { if (it.isEmpty) "" else it[0].toLanguageTag() }

    fun write(context: Context, tag: String) {
        checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales = LocaleList.forLanguageTags(tag)
    }
}
