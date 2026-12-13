package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class GoogleCalendarPreviewConnectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun defaultPreviewShowsUnconfiguredDialogWithoutAccountPicker() {
        assumeFalse(BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme { GoogleCalendarConnectEntry() } }
        compose.onNodeWithTag("google-calendar-setup").performClick()
        compose.onNodeWithText(context.getString(R.string.google_calendar_setup_missing)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_choose_account)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
        compose.onNodeWithTag("google-calendar-setup").assertIsDisplayed()
    }

    @Test
    fun privateBindingReopensAfterNewStoreAndKeepsRawAccountOutOfDisk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val key = GoogleCalendarConnectionCoordinator.accountKey("fixture@example.invalid")
        val expected = GoogleCalendarBinding(key, "preview-owned@group.calendar.google.com")
        try {
            DeviceGoogleCalendarBindingStore(directory).save(expected)
            assertEquals(expected, DeviceGoogleCalendarBindingStore(directory).load())
            val raw = File(directory, "google-calendar-binding-v1.json").readText()
            assertFalse(raw.contains("fixture@example.invalid"))
            assertFalse(raw.contains("accessToken"))
            assertTrue(raw.contains(expected.calendarId!!))
        } finally {
            directory.deleteRecursively()
        }
    }
}
