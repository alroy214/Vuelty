package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AppearancePreferencesTest {
    @Test fun keepsBrightDefaultAndRemembersBothChoices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "appearance-test-${UUID.randomUUID()}"
        try {
            val appearance = AppearancePreferences(context, name)
            assertFalse(appearance.darkMode)
            appearance.darkMode = true
            assertTrue(AppearancePreferences(context, name).darkMode)
            appearance.darkMode = false
            assertFalse(AppearancePreferences(context, name).darkMode)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
