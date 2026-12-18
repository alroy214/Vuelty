package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TransportComparisonCalendarUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun compareOpensFromCalendarAndCancellingDoesNotChangeTheTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val dao = db.travelDao()
        val day = LocalDate.of(2026, 10, 25)
        val trip = Trip(title = "Transport test trip", destinations = "Paris", start = day, end = day.plusDays(1))
        val booking = EventRow(trip.id, "protected", "Fixture booking", day.toString(), "11:00", "12:00",
            Category.TRANSIT.name, "private station", "", true, null)
        try {
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(booking), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                fun awaitTag(tag: String) = compose.waitUntil(12_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                awaitTag("trip-day-clock-settings")
                compose.onNodeWithTag("trip-day-clock-settings").performClick()
                compose.onNodeWithTag("transport-compare-open").performClick()
                awaitTag("transport-compare-form")
                compose.onNodeWithTag("transport-compare-origin").performTextReplacement("Paris")
                compose.onNodeWithTag("transport-compare-origin-zone").performScrollTo().performClick()
                awaitTag("transport-compare-zone-search")
                compose.onNodeWithTag("transport-compare-zone-search").performTextReplacement("Paris")
                compose.onNodeWithTag("transport-compare-zone-Europe/Paris").performScrollTo().performClick()
                compose.onNodeWithTag("transport-compare-result").assertDoesNotExist()
                compose.onNodeWithTag("transport-compare-close").performClick()
                compose.onNodeWithTag("transport-compare-form").assertDoesNotExist()
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertEquals(booking, dao.event(trip.id, booking.id))
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }
}
