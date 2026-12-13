package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

class GoogleLinkedConflictContentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun showsBothLinkedVersionsWithoutApplyAndHidesDetailsOnceCalendarRevisionChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.parse("2026-12-14")
        val trip = Trip(title = "Fixture", destinations = "Kyoto, Japan", start = date, end = date)
        val local = Event("one", "Local museum", date, LocalTime.of(14, 0), LocalTime.of(14, 45), Category.SIGHTSEEING)
        val id = stableVueltyGoogleEventId(trip.id, local.id)
        val remote = GoogleCalendarChange(id, false, null, "Google museum", "${date}T15:00+09:00",
            "${date}T15:45+09:00", vueltyMarker = id)
        val snapshot = GoogleCalendarReviewSnapshot.empty().merge(
            GoogleCalendarChanges(listOf(remote), true, "fixture", "fixture-only@group.calendar.google.com"))
        val initial = CalendarWorkspace(trip, CalendarSnapshot(8L, listOf(local)), emptyList())
        val workspace = mutableStateOf(initial)
        val review = reviewGoogleLinkedConflicts(snapshot, initial, mapOf(date to ZoneId.of("Asia/Tokyo")))
        compose.setContent { MaterialTheme { Column { GoogleCalendarLinkedConflictContent(review, workspace.value) } } }
        val cloudText = context.getString(R.string.google_calendar_conflicts_remote, "Google museum",
            "2026-12-14 15:00 (UTC+09:00)", "2026-12-14 15:45 (UTC+09:00)")
        compose.onNodeWithText("Local museum").assertIsDisplayed()
        compose.onNodeWithText(cloudText).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_conflicts_read_only)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.google_calendar_apply_action)).assertDoesNotExist()
        compose.runOnIdle { workspace.value = initial.copy(calendar = initial.calendar.copy(revision = 9L)) }
        compose.onNodeWithText(context.getString(R.string.google_calendar_conflicts_stale)).assertIsDisplayed()
        compose.onNodeWithText(cloudText).assertDoesNotExist()
    }
}
