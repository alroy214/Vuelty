package com.vuelty.travel

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceSettingsUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun legacyAppearanceAndChangesSurviveActivityRelaunch() {
        val state = context.getSharedPreferences("vuelty_appearance", 0)
        val original = state.all
        val keys = listOf("dark_mode", "color_mode", "theme_mode", "appearance_accent",
            "appearance_surface", "appearance_foreground")
        state.edit().apply { keys.forEach { remove(it) } }.putBoolean("dark_mode", false).commit()
        lateinit var lightLabel: String
        lateinit var darkLabel: String
        lateinit var systemLabel: String
        lateinit var cancelLabel: String
        lateinit var applyLabel: String
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    lightLabel = activity.getString(R.string.shared_appearance_theme_light)
                    darkLabel = activity.getString(R.string.shared_appearance_theme_dark)
                    systemLabel = activity.getString(R.string.shared_appearance_theme_system)
                    cancelLabel = activity.getString(R.string.shared_appearance_ui_cancel)
                    applyLabel = activity.getString(R.string.shared_appearance_ui_apply_theme)
                    assertTrue(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithText(lightLabel).performScrollTo().assertIsSelected()
                compose.onNodeWithText(darkLabel).performScrollTo().performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("dark", AppearancePreferences(context).settings.theme.wireValue()) }
                if (Build.VERSION.SDK_INT >= 31) {
                    clickVisibleThemeTile("Wallpaper")
                    compose.onNodeWithTag("theme-Wallpaper").assertIsSelected()
                    compose.runOnIdle { assertTrue(AppearancePreferences(context).settings.dynamic) }
                }
                clickVisibleThemeTile("Glacier")
                compose.onNodeWithText(cancelLabel).performClick()
                compose.runOnIdle { assertNull(AppearancePreferences(context).settings.appearance.accent) }
                clickVisibleThemeTile("Glacier")
                compose.onNodeWithText(applyLabel).performClick()
                compose.runOnIdle {
                    val saved = AppearancePreferences(context).settings
                    assertEquals(0xff245da4.toInt(), saved.appearance.accent)
                    assertFalse(saved.dynamic)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertFalse(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithText(darkLabel).performScrollTo().assertIsSelected()
                compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("theme-Glacier").performScrollTo().assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText(systemLabel).performScrollTo().performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("system", AppearancePreferences(context).settings.theme.wireValue()) }
            }
        } finally {
            val editor = state.edit()
            for (key in keys) {
                when (val value = original[key]) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    else -> editor.remove(key)
                }
            }
            editor.commit()
        }
    }

    @Test fun appLanguageChangesHomeTextAndDirectionAndSurvivesReopen() {
        val originalTag = currentVueltyLanguage(context)
        val nativeLocales = if (Build.VERSION.SDK_INT >= 33) {
            checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales
        } else null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                chooseLanguage("he")
                waitForTitle("הטיולים שלך")
                scenario.onActivity { activity ->
                    assertEquals(View.LAYOUT_DIRECTION_RTL, activity.resources.configuration.layoutDirection)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForTitle("הטיולים שלך")
                chooseLanguage("es")
                waitForTitle("Tus viajes")
                scenario.onActivity { activity ->
                    assertEquals(View.LAYOUT_DIRECTION_LTR, activity.resources.configuration.layoutDirection)
                }
                chooseLanguage("en")
                waitForTitle("Your trips")
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 33) {
                checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales = nativeLocales ?: LocaleList.getEmptyLocaleList()
            } else {
                AppearancePreferences(context).languageTag = originalTag
            }
        }
    }

    private fun clickVisibleThemeTile(name: String) {
        // First scroll the dialog vertically to the strip, then scroll the strip horizontally.
        // Scrolling only to the child finds its nearest (horizontal) ancestor and leaves it clipped.
        compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("theme-$name").performScrollTo().assertIsDisplayed().performClick()
    }

    private fun chooseLanguage(tag: String) {
        compose.onNodeWithTag("appearance-open").performClick()
        compose.onNodeWithTag("appearance-language-$tag").performScrollTo().performClick()
    }

    private fun waitForTitle(title: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
