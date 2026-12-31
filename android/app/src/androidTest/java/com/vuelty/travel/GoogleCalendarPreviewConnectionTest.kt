package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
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
        val day = LocalDate.of(2026, 12, 14)
        val workspace = CalendarWorkspace(Trip(title = "Test", destinations = "Kyoto, Japan", start = day,
            end = day), CalendarSnapshot(1L, emptyList()), emptyList())
        compose.setContent { MaterialTheme { GoogleCalendarConnectEntry(workspace) } }
        compose.onNodeWithTag("google-calendar-setup").performClick()
        compose.onNodeWithText(context.getString(R.string.google_calendar_setup_missing)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_choose_account)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
        compose.onNodeWithTag("google-calendar-setup").assertIsDisplayed()
    }

    @Test
    fun googleChangesReviewShowsSourceClockAndNoApplyAction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val shown = GoogleCalendarProposedAddition("fixture", "Museum afternoon",
            OffsetDateTime.parse("2026-12-14T14:00+09:00"), OffsetDateTime.parse("2026-12-14T14:45+09:00"))
        compose.setContent {
            MaterialTheme {
                Column { GoogleCalendarMergePreviewContent(GoogleCalendarMergePreview(listOf(shown), 1,
                    mapOf(GoogleCalendarHold.EXISTING to 1, GoogleCalendarHold.CANCELLED to 1))) }
            }
        }
        compose.onNodeWithText("Museum afternoon").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_review_slot,
            "2026-12-14", "14:00", "14:45", "UTC+09:00")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_review_no_writes)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_review_cancellations, 1)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.calendar_assistant_apply)).assertDoesNotExist()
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

    @Test
    fun localCalendarStatusShowsSeparateReviewAndOnlyExplicitOpen(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val local=mutableStateOf<TripCalendarLocalOutboxStatus?>(TripCalendarLocalOutboxStatus.ChangesToReview(1))
        var opened=0;var retried=0;var toggled=0
        compose.setContent { MaterialTheme {
            GoogleForegroundStatusCard(GoogleForegroundCard(GoogleForegroundProvider.CALENDAR,true,false,false,
                GoogleForegroundStatus.UNCHANGED, {toggled++}, {retried++}, {opened++},local.value))
        } }
        compose.onNodeWithText(context.getString(R.string.google_foreground_calendar_remote_unchanged)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_foreground_local_changes)).assertIsDisplayed()
        compose.runOnIdle{assertEquals(0,opened);assertEquals(0,retried);assertEquals(0,toggled)}
        compose.onNodeWithText(context.getString(R.string.google_foreground_review)).performClick()
        compose.runOnIdle{
            assertEquals(1,opened);assertEquals(0,retried);assertEquals(0,toggled)
            local.value=TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION)
        }
        compose.onNodeWithText(context.getString(R.string.google_foreground_local_pending)).assertIsDisplayed()
        compose.runOnIdle{local.value=null}
        compose.onNodeWithText(context.getString(R.string.google_foreground_local_pending)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.google_foreground_open)).assertIsDisplayed()
        compose.runOnIdle{assertEquals(1,opened);assertEquals(0,retried);assertEquals(0,toggled)}
    }

    @Test fun separateWriterSwitchDefaultsOffAndRequiresExplicitUserAction(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val enabled=mutableStateOf(false)
        var writerToggles=0;var readToggles=0;var opened=0;var retried=0
        compose.setContent { MaterialTheme {
            GoogleForegroundStatusCard(GoogleForegroundCard(GoogleForegroundProvider.CALENDAR,true,false,false,
                GoogleForegroundStatus.UNCHANGED,{readToggles++},{retried++},{opened++},
                writer=GoogleCalendarForegroundWriterCard(enabled.value,"fixture@example.invalid",true,false,false,
                    GoogleCalendarWriterStatus.READY,{enabled.value=it;writerToggles++})))
        } }
        compose.onNodeWithTag("google-calendar-foreground-writer").assertIsOff()
        compose.onNodeWithText(context.getString(R.string.google_foreground_writer_explanation)).assertIsDisplayed()
        compose.runOnIdle{assertEquals(0,writerToggles);assertEquals(0,readToggles)}
        compose.onNodeWithTag("google-calendar-foreground-writer").performClick().assertIsOn()
        compose.runOnIdle{assertEquals(1,writerToggles);assertEquals(0,readToggles);assertEquals(0,opened);assertEquals(0,retried)}
        compose.onNodeWithTag("google-calendar-foreground-writer").performClick().assertIsOff()
        compose.runOnIdle{assertEquals(2,writerToggles);assertEquals(0,readToggles)}
    }

}
