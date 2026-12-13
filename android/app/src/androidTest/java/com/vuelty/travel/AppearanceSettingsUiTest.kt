package com.vuelty.travel

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceSettingsUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun firstLaunchIsBrightAndDarkPreferenceSurvivesActivityRelaunch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = context.getSharedPreferences("vuelty_appearance", 0)
        val original = state.all["dark_mode"] as? Boolean
        val persisted = File(context.applicationInfo.dataDir, "shared_prefs/vuelty_appearance.xml")
        state.edit().remove("dark_mode").commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertTrue(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                val switch = compose.onNodeWithTag("appearance-dark-mode")
                switch.assertIsOff().performClick().assertIsOn()
                compose.runOnIdle { assertTrue(AppearancePreferences(context).darkMode) }
                compose.waitUntil(5_000) {
                    persisted.isFile && runCatching {
                        persisted.readText().contains("name=\"dark_mode\" value=\"true\"")
                    }.getOrDefault(false)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertFalse(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                val switch = compose.onNodeWithTag("appearance-dark-mode")
                switch.assertIsOn().performClick().assertIsOff()
                compose.runOnIdle { assertFalse(AppearancePreferences(context).darkMode) }
            }
        } finally {
            val editor = state.edit()
            if (original == null) editor.remove("dark_mode") else editor.putBoolean("dark_mode", original)
            editor.commit()
        }
    }
}
