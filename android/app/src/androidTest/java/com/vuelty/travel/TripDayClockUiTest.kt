package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TripDayClockUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun tripSettingsRequiresExplicitNamedClockAndKeepsBookingsUnchangedAfterReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "trip-day-clock-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        val day = LocalDate.of(2026, 3, 8)
        val trip = Trip(title = "User-chosen example", destinations = "New York, United States", start = day, end = day.plusDays(1))
        val booking = EventRow(trip.id, "protected", "Fixture protected booking", day.toString(), "11:00", "12:00",
            Category.TRANSIT.name, "private station", "protected note", true,
            "1|${day}T11:00|America/New_York|-04:00|${day}T12:00|America/New_York|-04:00")
        val db = open()
        var originalClosed = false
        val dao = db.travelDao()
        val repository = TripRepository(dao)
        try {
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(booking), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                fun awaitText(value: String) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
                }
                fun show() {
                    compose.waitUntil(12_000) { compose.onAllNodesWithTag("trip-day-clock-settings").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("trip-day-clock-settings").performClick()
                    compose.onNodeWithText(context.getString(R.string.trip_day_clock_menu_item)).performClick()
                    compose.waitUntil(12_000) { compose.onAllNodesWithTag("trip-day-clock-query").fetchSemanticsNodes().isNotEmpty() }
                }
                fun chooseNewYork() {
                    compose.onNodeWithTag("trip-day-clock-query").performTextReplacement("New York")
                    compose.onNodeWithTag("trip-day-clock-option-America/New_York").performScrollTo().performClick()
                    val offsets = context.getString(R.string.trip_day_clock_two_offsets, "UTC-05:00", "UTC-04:00")
                    awaitText(offsets)
                    compose.onNodeWithText(offsets).assertIsDisplayed()
                }
                show()
                compose.onNodeWithTag("trip-day-clock-save").assertIsNotEnabled()
                chooseNewYork()
                assertNull(repository.confirmedDayZone(trip.id, day, 0L))
                compose.onNodeWithTag("trip-day-clock-cancel").performClick()
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertEquals(booking, dao.event(trip.id, booking.id))
                show()
                chooseNewYork()
                compose.onNodeWithTag("trip-day-clock-save").performClick()
                compose.waitUntil(12_000) { repository.confirmedDayZone(trip.id, day, 1L) == ZoneId.of("America/New_York") }
                assertEquals(booking, dao.event(trip.id, booking.id))
                assertNull(repository.confirmedDayZone(trip.id, day.plusDays(1), 1L))
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithTag("trip-day-clock-settings").fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                show()
                val chosen = context.getString(R.string.trip_day_clock_chosen, "America/New_York")
                awaitText(chosen)
                compose.onNodeWithTag("trip-day-clock-save").assertIsNotEnabled()
                compose.onNodeWithTag("trip-day-clock-cancel").performClick()
            } finally {
                scenario.close()
            }
            db.close()
            originalClosed = true
            val fresh = open()
            try {
                val reloaded = TripRepository(fresh.travelDao())
                assertEquals(ZoneId.of("America/New_York"), reloaded.confirmedDayZone(trip.id, day, 1L))
                assertEquals(booking, fresh.travelDao().event(trip.id, booking.id))
                assertNull(reloaded.confirmedDayZone(trip.id, day.plusDays(1), 1L))
            } finally {
                fresh.close()
            }
        } finally {
            if (!originalClosed) db.close()
            context.deleteDatabase(name)
        }
    }
}
