package com.vuelty.travel

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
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
        state.edit().putBoolean("dark_mode", false).remove("color_mode").remove("theme_mode").commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertTrue(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithTag("appearance-theme-light").assertIsSelected()
                compose.onNodeWithTag("appearance-theme-dark").performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("dark", AppearancePreferences(context).themeMode.wireValue()) }
                if (Build.VERSION.SDK_INT >= 31) {
                    compose.onNodeWithTag("appearance-wallpaper").performScrollTo().performClick().assertIsOn()
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertFalse(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithTag("appearance-theme-dark").assertIsSelected()
                if (Build.VERSION.SDK_INT >= 31) {
                    compose.onNodeWithTag("appearance-wallpaper").performScrollTo().assertIsOn()
                }
                compose.onNodeWithTag("appearance-theme-system").performScrollTo().performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("system", AppearancePreferences(context).themeMode.wireValue()) }
            }
        } finally {
            val editor = state.edit()
            for (key in listOf("dark_mode", "color_mode", "theme_mode")) {
                when (val value = original[key]) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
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

    private fun chooseLanguage(tag: String) {
        compose.onNodeWithTag("appearance-open").performClick()
        compose.onNodeWithTag("appearance-language-$tag").performScrollTo().performClick()
    }

    private fun waitForTitle(title: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
